package fr.digtube

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.widget.LinearLayout
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONObject

internal const val EXPORT_DIAGNOSTIC = 64

/** Réglages → Performances : mode diagnostic, export et mesures de l’historique. */
internal class DiagnosticsPanel(a: MainActivity) : Ui(a) {
    val diagnosticMonitor by lazy { DiagnosticMonitor(a.window, ::diagnosticStorage, ::diagnosticLocation) }

    /**
     * Réglage « Mesurer l’affichage des écrans » : après chaque changement d’écran, une bulle donne le temps de
     * construction de la page et le temps jusqu’à son affichage (depuis le toucher de l’onglet s’il y en a un).
     */
    fun reportTiming(next: Screen, showStart: Long) {
        val tapped = a.navigationBar.tapStartedAt.also { a.navigationBar.tapStartedAt = 0L }
        if (!library.showTimings && !Diagnostics.enabled) return
        val built = SystemClock.uptimeMillis() - showStart
        val start = if (tapped > 0) tapped else showStart
        a.frame.postOnAnimation {
            a.frame.post {
                val shown = SystemClock.uptimeMillis() - start
                Diagnostics.duration("screen_${next.name}", shown.toDouble())
                if (!library.showTimings) return@post
                Log.d("DigTubeTiming", "${next.title} : construit en $built ms, affiché en $shown ms")
                notice("${next.title} : construit en $built ms, affiché en $shown ms${if (tapped > 0) " après le toucher" else ""}", short = true)
            }
        }
    }

    private fun diagnosticStorage(): JSONObject {
        val (entries, size) = library.historySize()
        return JSONObject().put("historyDb", size).put("historyRows", entries)
            .put("catalogDb", a.feedLoader.channelIndex.size()).put("postsDb", a.homePosts.channelPosts.size())
            .put("images", Space.size(File(a.cacheDir, "images")))
            .put("directMedia", Space.size(File(a.cacheDir, DirectMediaCache.DIRECTORY)))
    }

    private fun diagnosticLocation(): String {
        val page = a.screen
        val mode = when (page) {
            Screen.WATCH, Screen.SHORT_PLAYER -> when {
                a.playback.direct != null -> "_DIRECT"
                a.playback.player != null -> "_WEB"
                else -> ""
            }
            Screen.HOME -> a.playback.feedPreview.diagnosticMode
            else -> ""
        }
        return page.name + mode
    }

    fun diagnosticControls(box: LinearLayout) {
        val panel = column()
        fun refresh() {
            panel.removeAllViews()
            val snapshot = Diagnostics.snapshot()
            if (!Diagnostics.enabled && snapshot.getJSONObject("counts").length() == 0 &&
                snapshot.getJSONObject("timingsMs").length() == 0) return
            panel.addView(button("Exporter le diagnostic", true, Glyph.DOWNLOAD) {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "digtube-diagnostic-${java.time.LocalDate.now()}.json")
                }
                runCatching { a.startActivityForResult(intent, EXPORT_DIAGNOSTIC) }
                    .onFailure { notice("Impossible de choisir un dossier.") }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
            panel.addView(diagnosticSummary(snapshot))
            if (Diagnostics.enabled) panel.addView(button("Actualiser", glyph = Glyph.REFRESH) {
                a.imageLoader.images.execute {
                    Diagnostics.sample(a.applicationContext, ::diagnosticStorage)
                    a.runOnUiThread { if (panel.isAttachedToWindow) refresh() }
                }
            })
            panel.addView(button("Effacer les mesures", glyph = Glyph.TRASH) {
                confirmSheet(Glyph.TRASH, "Effacer les mesures ?", "Seul le rapport de diagnostic local sera remis à zéro.",
                    "Effacer", danger = true) {
                    Diagnostics.reset(a.applicationContext)
                    refresh()
                }
            })
        }
        box.addView(settingSwitch("Mode diagnostic", Diagnostics.enabled) { enabled ->
            if (!enabled) diagnosticMonitor.stop()
            Diagnostics.enable(a.applicationContext, enabled)
            if (enabled) diagnosticMonitor.start()
            refresh()
        })
        box.addView(label("Active le mode, utilise DigTube puis reviens ici pour exporter le rapport. Les mesures restent sur ton téléphone et repartent de zéro à chaque mise à jour. Le fichier contient des statistiques anonymes et les versions d’Android et de DigTube.", 14, muted)
            .apply { setPadding(0, dp(4), 0, dp(14)) })
        box.addView(panel)
        refresh()
    }

    fun writeDiagnostic(uri: Uri) {
        backupWriter.execute {
            val result = runCatching {
                Diagnostics.sample(a.applicationContext, ::diagnosticStorage)
                val report = Diagnostics.report(a.applicationContext).toString(2)
                a.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(report) }
            }
            a.runOnUiThread {
                if (!a.isDestroyed) notice(if (result.isSuccess) "Diagnostic enregistré." else "Échec de l’export du diagnostic.")
            }
        }
    }

    /** Résultats de la mesure du stockage : taille de l’historique puis, par opération, nombre, moyenne et maximum. */
    fun storageTimingsBox(parent: LinearLayout) {
        val box = column().apply {
            background = rounded(surface, 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.addView(label("Mesures de l’historique", 16, textColor, true))
        val status = label("Calcul…", 13, muted).apply { setPadding(0, dp(4), 0, 0) }
        box.addView(status)
        val lines = column()
        box.addView(lines)
        fun format(ms: Double) = if (ms < 10) String.format(Locale.FRENCH, "%.1f ms", ms) else "${ms.roundToInt()} ms"
        var show: (Pair<Int, Long>, List<StorageTiming>) -> Unit = { _, _ -> }
        fun fill() {
            a.worker.execute {
                val size = library.historySize()
                val stats = library.storageTimings()
                a.runOnUiThread { if (!a.isDestroyed && box.isAttachedToWindow) show(size, stats) }
            }
        }
        show = { size, stats ->
            lines.removeAllViews()
            status.text = "${size.first} vidéos dans l’historique · ${(size.second + 512) / 1024} Ko"
            if (stats.isEmpty()) {
                lines.addView(label("Aucune mesure pour l’instant : regarde quelques vidéos puis reviens ici.", 13, muted)
                    .apply { setPadding(0, dp(8), 0, 0) })
            } else {
                stats.forEach { stat ->
                    lines.addView(label(stat.name, 14, textColor, true).apply { setPadding(0, dp(10), 0, 0) })
                    val onScreen = if (stat.onMain > 0) " · ${stat.onMain} pendant l’affichage" else ""
                    lines.addView(label("${stat.count} fois · moyenne ${format(stat.averageMs)} · max ${format(stat.maxMs)}$onScreen",
                        13, muted))
                }
                lines.addView(label("« Pendant l’affichage » : opérations faites par la partie de l’appli qui dessine l’écran ; " +
                    "longues, elles peuvent le figer un instant. Chaque opération de plus de 1 ms est aussi notée dans " +
                    "adb logcat -s DigTubeTiming.", 12, muted).apply { setPadding(0, dp(10), 0, 0) })
                lines.addView(button("Remettre à zéro", glyph = Glyph.REFRESH) { library.clearStorageTimings(); fill() },
                    LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
            }
        }
        box.post { fill() }
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(6) })
    }
}
