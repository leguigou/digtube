package fr.digtube

import org.json.JSONObject

/** Une vidéo de l’historique de visionnage (une ligne de la table `watched`). */
internal data class HistoryEntry(
    val id: String,
    val channelId: String = "",
    val title: String = "",
    val channel: String = "",
    val thumbnail: String = "",
    val short: Boolean = false,
    val at: Long,
    val first: Long = at,
    val count: Int = 1,
    /** Suivi de la lecture (intérêt, passages rapides…), au format JSON. */
    val playback: String? = null,
    /** Captures d’écran enregistrées depuis cette vidéo, et date de la dernière (0 si aucune). */
    val captures: Int = 0,
    val capturedAt: Long = 0
) {
    val video: Video get() = Video(id, title = title, channel = channel, channelId = channelId, thumbnail = thumbnail,
        explicitShort = short)

    private val parsedPlayback: JSONObject? by lazy { playback?.let { runCatching { JSONObject(it) }.getOrNull() } }

    /** Forme utilisée par l’appli, calculée une seule fois par entrée. */
    val watched: Watched by lazy {
        Watched(video, short, at, first, count,
            parsedPlayback?.optDouble("engagement", 0.0) ?: 0.0, parsedPlayback?.optDouble("quickSkips", 0.0) ?: 0.0,
            captures, capturedAt)
    }

    /** Format historique (préférences, export). */
    fun toJson(): JSONObject = JSONObject().put("id", id).put("channelId", channelId).put("short", short)
        .put("title", title).put("channel", channel).put("thumbnail", thumbnail)
        .put("at", at).put("first", first).put("count", count)
        .also { json -> parsedPlayback?.let { json.put("playback", JSONObject(it.toString())) } }
        .also { json -> if (captures > 0) json.put("captures", captures).put("capturedAt", capturedAt) }

    companion object {
        fun fromJson(json: JSONObject, keepPlayback: Boolean = true): HistoryEntry? {
            val id = json.optString("id")
            if (!YouTubeLinks.isVideoId(id)) return null
            val at = json.optLong("at")
            return HistoryEntry(id, json.optString("channelId"), json.optString("title"), json.optString("channel"),
                json.optString("thumbnail"), json.optBoolean("short"), at, json.optLong("first", at),
                json.optInt("count", 1), json.optJSONObject("playback")?.takeIf { keepPlayback }?.toString(),
                json.optInt("captures", 0).coerceAtLeast(0), json.optLong("capturedAt", 0))
        }
    }
}

/** Écritures à reporter dans la base, faites en arrière-plan dans l’ordre où elles arrivent. */
internal interface HistorySink {
    fun putWatch(entry: HistoryEntry)
    fun deleteWatch(id: String)
    fun putResume(id: String, seconds: Int, at: Long)
    fun deleteResume(id: String)
    fun clear()
}

internal data class WatchSummary(val id: String, val at: Long, val short: Boolean, val count: Int, val captures: Int, val titleHash: Int = 0)

private fun HistoryEntry.summary() = WatchSummary(id, at, short, count, captures, title.hashCode())

/** Index léger pour les filtres et la déduplication. Les détails anciens restent en base. */
internal class HistoryMemory(
    private val sink: HistorySink,
    private val archive: ((List<String>) -> List<HistoryEntry>)? = null,
    private val now: () -> Long = System::currentTimeMillis
) {
    companion object {
        const val MAX_RESUME = 20
        const val WINDOW = 1000
        private val newestFirst = compareByDescending<WatchSummary> { it.at }.thenBy { it.id }
    }

    private val watched = HashMap<String, WatchSummary>()
    private val ordered = ArrayList<WatchSummary>()
    private val details = LinkedHashMap<String, HistoryEntry>()
    private var backed = false
    private val resume = HashMap<String, Pair<Int, Long>>()

    /** Change à chaque modification : sert à savoir si une liste calculée à partir de l’historique est à jour. */
    @Volatile var revision = 0L
        private set

    /** Contenu chargé depuis la base (sans écriture). */
    @Synchronized fun load(entries: List<HistoryEntry>, positions: Map<String, Pair<Int, Long>>,
                           index: List<WatchSummary>? = null) {
        backed = index != null && archive != null
        watched.clear()
        details.clear()
        (index ?: entries.map { it.summary() }).associateByTo(watched) { it.id }
        entries.associateByTo(details) { it.id }
        reorder()
        resume.clear()
        resume.putAll(positions)
        revision++
    }

    @Synchronized fun summaries() = ordered.toList()

    @Synchronized fun entries(rows: List<WatchSummary> = summaries()): List<HistoryEntry> {
        val missing = rows.mapNotNull { if (it.id in details) null else it.id }
        val cold = if (missing.isEmpty()) emptyMap() else requireNotNull(archive)(missing).associateBy { it.id }
        return rows.map { details[it.id] ?: cold.getValue(it.id) }
    }

    @Synchronized fun recent() = entries(ordered.take(WINDOW))
    @Synchronized fun ids() = watched.keys.toHashSet()
    @Synchronized fun size() = watched.size
    @Synchronized fun get(id: String): HistoryEntry? = watched[id]?.let { entries(listOf(it)).single() }

    private fun trimDetails() {
        if (backed && details.size > WINDOW + MAX_RESUME) {
            val keep = ordered.take(WINDOW).mapTo(HashSet()) { it.id }
            details.keys.retainAll(keep)
        }
    }

    /** Ajoute une lecture de [video] ; rend l’entrée précédente (null si nouvelle) et la nouvelle. */
    @Synchronized fun record(video: Video, short: Boolean): Pair<HistoryEntry?, HistoryEntry> {
        val at = now()
        val old = get(video.id)
        // On garde les métadonnées déjà connues si la vidéo arrive sans titre (lien collé, par exemple).
        val entry = HistoryEntry(
            id = video.id,
            channelId = video.channelId.ifBlank { old?.channelId.orEmpty() },
            title = video.title.ifBlank { old?.title.orEmpty() },
            channel = video.channel.ifBlank { old?.channel.orEmpty() },
            thumbnail = video.thumbnail.ifBlank { old?.thumbnail.orEmpty() },
            short = short || video.explicitShort || old?.short == true,
            at = at, first = old?.first ?: at, count = (old?.count ?: 0) + 1, playback = old?.playback,
            captures = old?.captures ?: 0, capturedAt = old?.capturedAt ?: 0)
        put(entry)
        return old to entry
    }

    /** Suivi de la lecture numéro [count] de [id]. Plusieurs sauvegardes de la même lecture remplacent sa contribution. */
    @Synchronized fun playback(id: String, count: Int, result: PlaybackResult) {
        if (result.duration <= 0) return
        val entry = get(id)?.takeIf { it.count == count } ?: return
        val old = entry.playback?.let { runCatching { JSONObject(it) }.getOrNull() }
        val prior = if (old?.optInt("count") == count) old.optJSONObject("prior")
            else old?.let { JSONObject().put("engagement", it.optDouble("engagement", 0.0))
                .put("quickSkips", it.optDouble("quickSkips", 0.0)) }
        fun blend(key: String, value: Double) = prior?.let { .6 * it.optDouble(key, 0.0) + .4 * value } ?: value
        val updated = JSONObject()
            .put("count", count)
            .put("prior", prior)
            .put("engagement", blend("engagement", result.interest))
            .put("quickSkips", blend("quickSkips", if (result.quickSkip) 1.0 else 0.0))
            .put("seconds", result.seconds)
            .put("duration", result.duration)
            .put("coverage", result.coverage)
            .put("replays", result.replays)
            .toString()
        if (updated == entry.playback) return
        put(entry.copy(playback = updated))
    }

    /**
     * Capture d’écran enregistrée depuis [video] : signe d’intérêt pour la vidéo (et, plus légèrement, pour sa chaîne).
     * Une vidéo absente de l’historique y est ajoutée comme une lecture.
     */
    @Synchronized fun capture(video: Video, short: Boolean) {
        val entry = get(video.id) ?: record(video, short).second
        put(entry.copy(captures = entry.captures + 1, capturedAt = now(),
            channelId = entry.channelId.ifBlank { video.channelId }, title = entry.title.ifBlank { video.title },
            channel = entry.channel.ifBlank { video.channel }, thumbnail = entry.thumbnail.ifBlank { video.thumbnail }))
    }

    /** Complète une entrée quand le titre et la chaîne sont connus après coup. */
    @Synchronized fun enrich(video: Video) {
        if (video.title.isBlank()) return
        val entry = get(video.id) ?: return
        val next = entry.copy(
            title = entry.title.ifBlank { video.title },
            channel = entry.channel.ifBlank { video.channel },
            channelId = entry.channelId.ifBlank { video.channelId },
            thumbnail = entry.thumbnail.ifBlank { video.thumbnail })
        if (next != entry) put(next)
    }

    @Synchronized fun remove(id: String) {
        watched.remove(id)?.let { removed ->
            ordered.remove(removed)
            details.remove(id)
            revision++
            sink.deleteWatch(id)
        }
        saveResume(id, 0)
    }

    /** Ajoute les vidéos d’un export qui manquent ; rend le nombre d’ajouts. */
    @Synchronized fun merge(incoming: List<HistoryEntry>): Int {
        val extra = incoming.filter { watched[it.id] == null }.distinctBy { it.id }
        extra.forEach { entry ->
            watched[entry.id] = entry.summary()
            details[entry.id] = entry
            sink.putWatch(entry)
        }
        if (extra.isNotEmpty()) {
            reorder()
            trimDetails()
            revision++
        }
        return extra.size
    }

    @Synchronized fun clear() {
        watched.clear()
        details.clear()
        ordered.clear()
        resume.clear()
        revision++
        sink.clear()
    }

    /** Positions de reprise, la plus récente d’abord. */
    @Synchronized fun positions(): List<Pair<String, Int>> =
        resume.entries.sortedWith(compareByDescending<Map.Entry<String, Pair<Int, Long>>> { it.value.second }.thenBy { it.key })
            .map { it.key to it.value.first }

    @Synchronized fun saveResume(id: String, seconds: Int) {
        val old = resume[id]
        if (old?.first == seconds || (old == null && seconds == 0)) return
        if (seconds == 0) {
            resume.remove(id)
            sink.deleteResume(id)
            return
        }
        val at = now()
        resume[id] = seconds to at
        sink.putResume(id, seconds, at)
        if (resume.size > MAX_RESUME) {
            resume.entries.sortedByDescending { it.value.second }.drop(MAX_RESUME).map { it.key }.forEach { stale ->
                resume.remove(stale)
                sink.deleteResume(stale)
            }
        }
    }

    /** Empreinte du contenu exporté (pour savoir si une nouvelle sauvegarde est utile). */
    @Synchronized fun signature(): Int {
        var hash = 1
        ordered.forEach { hash = 31 * hash + "${it.id}:${it.at}:${it.count}:${it.titleHash}:${it.captures}".hashCode() }
        return hash
    }

    /** Remplace ou ajoute [entry] en gardant la liste triée : une entrée dont la date ne change pas reste en place. */
    private fun put(entry: HistoryEntry) {
        val row = entry.summary()
        details[entry.id] = entry
        val old = watched.put(entry.id, row)
        val index = old?.let { ordered.indexOf(it) } ?: -1
        if (index >= 0 && old?.at == entry.at) {
            ordered[index] = row
        } else {
            if (index >= 0) ordered.removeAt(index)
            // Nouvelle lecture : presque toujours la plus récente, donc en tête (recherche depuis le début).
            var position = 0
            while (position < ordered.size && newestFirst.compare(ordered[position], row) < 0) position++
            ordered.add(position, row)
        }
        trimDetails()
        revision++
        sink.putWatch(entry)
    }

    private fun reorder() {
        ordered.clear()
        ordered.addAll(watched.values)
        ordered.sortWith(newestFirst)
    }
}
