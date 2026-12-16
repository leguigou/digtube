package fr.digtube

import android.widget.LinearLayout
import org.json.JSONObject
import java.util.Locale

internal fun MainActivity.diagnosticSummary(report: JSONObject): LinearLayout {
    val panel = column().apply {
        background = rounded(surface, 18)
        setPadding(dp(14), dp(4), dp(14), dp(14))
    }
    val counts = report.getJSONObject("counts")
    val timings = report.getJSONObject("timingsMs")
    fun heading(title: String) {
        panel.addView(label(title, 16, textColor, true).apply {
            isAccessibilityHeading = true
            setPadding(0, dp(14), 0, dp(4))
        })
    }
    fun info(text: String) {
        panel.addView(label(text, 13, muted).apply { setPadding(0, dp(2), 0, dp(2)) })
    }
    fun timing(key: String, title: String) {
        val stat = timings.optJSONObject(key) ?: return
        val mean = String.format(Locale.FRANCE, "%.1f", stat.getDouble("mean"))
        info("$title · $mean ms en moyenne · max ${stat.getDouble("max").toLong()} ms")
    }

    heading("Fluidité et mémoire")
    val frames = counts.optLong("uiFrames")
    if (frames > 0) info("${counts.optLong("slowUiFrames")} images lentes sur $frames · ${counts.optLong("frozenUiFrames")} blocages de 700 ms ou plus")
    if (counts.has("scrollFrames")) info("Défilement · ${counts.optLong("slowScrollFrames")} images lentes sur ${counts.getLong("scrollFrames")}")
    if (counts.has("peakPssKiB")) info("Pic de RAM observé · ${Space.label(counts.getLong("peakPssKiB") * 1024)}")
    counts.keys().asSequence().filter { it.startsWith("peakPssKiB_") }
        .sortedByDescending { counts.optLong(it) }.take(4).forEach { key ->
            val location = key.removePrefix("peakPssKiB_")
            val page = MainActivity.Screen.entries.firstOrNull { location == it.name || location.startsWith(it.name + "_") }
            val mode = when {
                location.endsWith("_PREVIEW_DIRECT") -> " · aperçu direct"
                location.endsWith("_PREVIEW_WEB") -> " · aperçu web"
                location.endsWith("_DIRECT") -> " · lecteur direct"
                location.endsWith("_WEB") -> " · lecteur web"
                else -> ""
            }
            info("${page?.title ?: location}$mode · ${Space.label(counts.optLong(key) * 1024)} au maximum")
        }
    if (frames == 0L) info("Navigue entre quelques écrans puis actualise les mesures.")
    timing("activityStart", "Ouverture de DigTube")
    timing("feedCards", "Premières cartes du fil")
    timing("ranking", "Classement des vidéos")
    timing("history_load", "Chargement de l’historique")
    timing("history_db", "Écriture SQLite")

    heading("Lecture")
    timing("firstFrame_WATCH", "Première image vidéo")
    timing("firstFrame_SHORT", "Première image Short")
    timing("shortFirst_ready", "Short préchargé")
    timing("shortFirst_partial", "Short partiellement chargé")
    timing("shortFirst_cold", "Short sans préchargement vidéo")
    timing("source_SHORT", "Préparation de la source du Short")
    timing("decoder_SHORT", "De la source à la première image du Short")
    timing("frameStep", "Pas image par image jusqu’à la sélection")
    timing("firstFrame_PREVIEW", "Première image d’aperçu")
    timing("source_PREVIEW", "Préparation de la source de l’aperçu")
    timing("decoder_PREVIEW", "De la source à la première image")
    if (counts.has("shortPreloadRequested")) {
        info("Shorts préchargés et ouverts · ${counts.optLong("shortPreloadReady")} prêts, " +
            "${counts.optLong("shortPreloadPartial")} partiels sur ${counts.optLong("shortPreloadRequested")} demandes")
    }
    val reasons = listOf("First" to "première ouverture", "Resume" to "reprise", "Back" to "retour",
        "InFlight" to "préparation en cours", "Failed" to "échec", "Blocked" to "limitation réseau",
        "Rapid" to "balayage rapide", "NotPrepared" to "autre")
    val misses = reasons.mapNotNull { (key, label) ->
        counts.optLong("shortMiss$key").takeIf { it > 0 }?.let { "$label : $it" }
    }
    if (misses.isNotEmpty()) info("Shorts sans source prête · " + misses.joinToString(" · "))
    if (counts.has("shortMetadataRequested") || counts.has("shortSecondRequested")) {
        info("Anticipation · deuxième vidéo : ${counts.optLong("shortSecondRequested")} · fiches seules : ${counts.optLong("shortMetadataRequested")}")
    }
    if (counts.has("previewPrepared") || counts.has("previewJoined")) {
        info("Aperçus · ${counts.optLong("previewPrepared")} préparés · ${counts.optLong("previewJoined")} en préparation")
    }
    if (counts.has("frameCacheHits") || counts.has("frameDecoderRequests")) {
        info("Image par image · ${counts.optLong("frameCacheHits")} depuis le cache, " +
            "${counts.optLong("frameDecoderRequests")} demandes au décodeur")
    }
    timing("webPlaying_WATCH", "Démarrage YouTube")
    timing("webPlaying_SHORT", "Démarrage YouTube Shorts")
    if (counts.has("videoFramesDropped")) info("Images vidéo perdues · ${counts.optLong("videoFramesDropped")}")
    val errors = counts.optLong("directErrors") + counts.optLong("webErrors")
    if (errors > 0) info("Erreurs de lecture · $errors")
    info("Le lecteur direct mesure la première image. YouTube signale le début de la lecture.")

    heading("Réseau et cache")
    info("${counts.optLong("youtubeRequests")} requêtes YouTube observées par DigTube · ${counts.optLong("http429")} erreurs 429")
    val families = mapOf("image" to "miniatures", "api" to "API", "rss" to "flux RSS",
        "player" to "lecteur", "catalog" to "catalogue", "page" to "pages")
    counts.keys().asSequence().filter { it.startsWith("http_") }
        .sortedByDescending { counts.optLong(it) }.take(6).forEach { key ->
            val code = key.substringAfter('_').substringBefore('_')
            info("HTTP $code · ${families[key.substringAfterLast('_')]} · ${counts.optLong(key)} erreurs")
        }
    if (counts.has("networkErrors")) info("Erreurs réseau · ${counts.optLong("networkErrors")}")
    if (report.has("imageHitPercent")) info(String.format(Locale.FRANCE, "%.1f %% des images servies depuis le cache", report.getDouble("imageHitPercent")))
    info("Les requêtes internes du lecteur web et les flux vidéo sont exclus du compteur réseau.")

    val days = report.getJSONObject("storageBytes")
    val dates = days.keys().asSequence().sortedDescending().toList()
    if (dates.isNotEmpty()) {
        heading("Stockage local")
        val last = days.getJSONObject(dates.first())
        info("Historique · ${Space.label(last.getLong("historyDb"))} · ${last.getLong("historyRows")} vidéos")
        info("Catalogue · ${Space.label(last.getLong("catalogDb"))} · Posts · ${Space.label(last.getLong("postsDb"))}")
        info("Images · ${Space.label(last.getLong("images"))} · Vidéo · ${Space.label(last.getLong("directMedia"))}")
        if (dates.size > 1) {
            info("Total des bases et des caches mesurés")
            dates.take(7).forEach { date ->
                val data = days.getJSONObject(date)
                val total = listOf("historyDb", "catalogDb", "postsDb", "images", "directMedia").sumOf { data.getLong(it) }
                info("${java.time.LocalDate.parse(date).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM"))} · ${Space.label(total)}")
            }
        }
    }
    return panel
}
