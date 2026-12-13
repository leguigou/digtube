package fr.digtube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Index des dernières vidéos de chaque chaîne suivie ou aimée, gardé sur le téléphone.
 *
 * - À chaque ouverture, le flux public de TOUTES les chaînes est relu (une petite requête chacune) : les vidéos
 *   nouvelles sont ajoutées, celles déjà connues mises à jour (titre, miniature, vues).
 * - Une chaîne qui a publié du nouveau est ensuite chargée en entier (durées, vues, repérage des Shorts) ; tant
 *   que ce n’est pas fait, ses nouveautés restent « en attente » et ne s’affichent pas (un Short non repéré
 *   apparaîtrait sinon en grande carte puis disparaîtrait).
 * - Une chaîne dont tu te désabonnes (ou que tu n’aimes plus) est retirée de l’index avec ses vidéos.
 *
 * Toutes les méthodes sont synchronisées : l’index est lu et modifié depuis plusieurs fils de chargement.
 */
internal class ChannelIndex(context: Context) {
    private class Entry(val id: String, var name: String, var complete: Boolean, var checkedAt: Long,
                        val videos: LinkedHashMap<String, Video>, val pending: HashSet<String>)

    private val file = File(context.filesDir, "channel_index.json")
    private val entries = LinkedHashMap<String, Entry>()
    private var loaded = false
    private var dirty = false

    private fun ensure() {
        if (loaded) return
        loaded = true
        // Ancien instantané du fil (v0.5.53), remplacé par cet index.
        File(file.parentFile, "feed_snapshot.json").delete()
        runCatching {
            if (!file.isFile) return
            val channels = JSONObject(file.readText()).getJSONArray("channels")
            repeat(channels.length()) { index ->
                val item = channels.getJSONObject(index)
                val videos = LinkedHashMap<String, Video>()
                val list = item.getJSONArray("videos")
                repeat(list.length()) { v -> decode(list.getJSONObject(v)).let { videos[it.id] = it } }
                val pending = HashSet<String>()
                item.optJSONArray("pending")?.let { array -> repeat(array.length()) { pending += array.getString(it) } }
                entries[item.getString("id")] = Entry(item.getString("id"), item.optString("name"),
                    item.optBoolean("complete"), item.optLong("checkedAt"), videos, pending)
            }
        }
    }

    /** Garde seulement les chaînes encore suivies ou aimées : les autres sont retirées avec leurs vidéos. */
    @Synchronized fun retain(channels: Collection<String>) {
        ensure()
        val keep = channels.toHashSet()
        if (entries.keys.removeAll { it !in keep }) dirty = true
    }

    /**
     * Résultat du flux public d’une chaîne : ajoute les nouvelles vidéos (en attente), met à jour les autres.
     * Renvoie vrai si la chaîne doit être chargée en entier (jamais chargée, ou nouveautés en attente).
     */
    @Synchronized fun mergeLight(channel: String, name: String, videos: List<Video>): Boolean {
        ensure()
        val entry = entries.getOrPut(channel) { Entry(channel, name, false, 0L, LinkedHashMap(), HashSet()) }
        if (name.isNotBlank()) entry.name = name
        entry.checkedAt = System.currentTimeMillis()
        videos.forEach { video ->
            val known = entry.videos[video.id]
            if (known == null) {
                entry.videos[video.id] = video
                entry.pending += video.id
            } else {
                // Mise à jour légère : on garde durée et repérage Short de la version complète.
                entry.videos[video.id] = known.copy(title = video.title.ifBlank { known.title },
                    thumbnail = video.thumbnail.ifBlank { known.thumbnail }, views = video.views ?: known.views,
                    published = video.published.ifBlank { known.published },
                    explicitShort = known.explicitShort || video.explicitShort)
            }
        }
        trim(entry)
        dirty = true
        return !entry.complete || entry.pending.isNotEmpty()
    }

    /** Résultat complet d’une chaîne (durées, vues, Shorts repérés) : ses vidéos ne sont plus en attente. */
    @Synchronized fun mergeFull(channel: String, videos: List<Video>) {
        ensure()
        val entry = entries.getOrPut(channel) { Entry(channel, "", false, 0L, LinkedHashMap(), HashSet()) }
        videos.forEach { entry.videos[it.id] = it }
        entry.pending.clear()
        entry.complete = true
        entry.checkedAt = System.currentTimeMillis()
        trim(entry)
        dirty = true
    }

    /** Date de la publication la plus récente connue d’une chaîne (nouveautés en attente comprises). */
    @Synchronized fun latest(channel: String): String = entries[channel]?.videos?.values?.maxOfOrNull { it.published }.orEmpty()

    @Synchronized fun isComplete(channel: String) = entries[channel]?.complete == true

    /** Chaîne complète, sans nouveauté en attente, vérifiée il y a moins de [millis] : inutile de la redemander. */
    @Synchronized fun checkedWithin(channel: String, millis: Long): Boolean {
        ensure()
        val entry = entries[channel] ?: return false
        return entry.complete && entry.pending.isEmpty() && System.currentTimeMillis() - entry.checkedAt in 0 until millis
    }

    /** Vidéos prêtes à afficher : celles des chaînes chargées en entier, sans les nouveautés encore en attente. */
    @Synchronized fun ready(): List<Video> {
        ensure()
        return entries.values.filter { it.complete }.flatMap { entry -> entry.videos.values.filter { it.id !in entry.pending } }
    }

    @Synchronized fun isEmpty(): Boolean { ensure(); return entries.values.none { it.complete } }

    /** Un seul enregistrement à la fois ; distinct du verrou des lectures. */
    private val saving = Any()
    /** Augmenté par [clear] : une copie prise avant l’effacement n’est plus écrite. */
    @Volatile private var clears = 0

    /**
     * Enregistre l’index. Seule la copie des listes se fait sous le verrou ; la mise en texte et l’écriture du fichier
     * (le plus long) se font ensuite, sans bloquer l’affichage qui lit l’index pendant ce temps (ordre des chaînes,
     * Shorts des abonnements, groupes).
     */
    fun save() {
        var round = 0
        val snapshot = synchronized(this) {
            if (!dirty) return
            dirty = false
            round = clears
            entries.values.map { Entry(it.id, it.name, it.complete, it.checkedAt, LinkedHashMap(it.videos), HashSet(it.pending)) }
        }
        synchronized(saving) { if (round == clears) write(snapshot) }
    }

    private fun write(snapshot: List<Entry>) {
        runCatching {
            val channels = JSONArray()
            snapshot.forEach { entry ->
                channels.put(JSONObject().put("id", entry.id).put("name", entry.name).put("complete", entry.complete)
                    .put("checkedAt", entry.checkedAt).put("pending", JSONArray(entry.pending.toList()))
                    .put("videos", JSONArray(entry.videos.values.map(::encode))))
            }
            val temporary = File(file.path + ".tmp")
            temporary.writeText(JSONObject().put("channels", channels).toString())
            temporary.renameTo(file)
        }
    }

    @Synchronized fun clear() {
        entries.clear()
        loaded = true
        dirty = false
        clears++
        synchronized(saving) { file.delete() }
    }

    /** 30 vidéos au plus par chaîne, les plus récentes. */
    private fun trim(entry: Entry) {
        if (entry.videos.size <= 30) return
        val keep = entry.videos.values.sortedByDescending { it.published }.take(30).mapTo(HashSet(), Video::id)
        entry.videos.keys.retainAll(keep)
        entry.pending.retainAll(keep)
    }

    private fun encode(video: Video) = JSONObject().put("id", video.id).put("title", video.title).put("channel", video.channel)
        .put("channelId", video.channelId).put("thumbnail", video.thumbnail).put("published", video.published)
        .put("short", video.explicitShort).apply {
            video.seconds?.let { put("seconds", it) }
            video.views?.let { put("views", it) }
        }

    private fun decode(item: JSONObject) = Video(item.getString("id"), item.optString("title"), item.optString("channel"),
        item.optString("channelId"), item.optString("thumbnail"), item.optString("published"),
        if (item.has("seconds")) item.getLong("seconds") else null, item.optBoolean("short"),
        if (item.has("views")) item.getLong("views") else null)
}
