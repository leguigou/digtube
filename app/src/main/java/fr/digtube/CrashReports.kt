package fr.digtube

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

private class CrashRecorder(private val file: File, private val previous: Thread.UncaughtExceptionHandler?,
                            private val header: String) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        runCatching {
            val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
            file.writeText("$header\n${java.time.ZonedDateTime.now()}\nFil : ${thread.name}\n\n${trace.take(20_000)}")
        }
        previous?.uncaughtException(thread, error)
    }
}

/** Rapport de plantage : enregistré sur le téléphone, proposé au lancement suivant. */
internal class CrashReports(a: MainActivity) : Ui(a) {
    // ---------- Rapport de plantage : enregistré sur le téléphone, proposé au lancement suivant

    private val crashFile get() = File(a.filesDir, "last_crash.txt")

    /** Garde la trace de l’erreur (version, appareil, pile d’appels) avant qu’Android ferme l’appli. */
    fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashRecorder) return
        Thread.setDefaultUncaughtExceptionHandler(CrashRecorder(crashFile, previous, runCatching {
            "DigTube ${a.packageManager.getPackageInfo(a.packageName, 0).versionName} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}"
        }.getOrDefault("DigTube")))
    }

    /** Après un plantage : propose de copier le rapport (pour le transmettre), puis l’efface. */
    fun offerCrashReport() {
        val file = crashFile
        if (!file.isFile || a.isDestroyed) return
        val report = runCatching { file.readText() }.getOrDefault("")
        file.delete()
        if (report.isBlank()) return
        val first = report.lineSequence().drop(4).firstOrNull { it.isNotBlank() }.orEmpty().take(160)
        confirmSheet(Glyph.CLOSE, "DigTube s’est fermé suite à un bug",
            "Le rapport technique a été enregistré (version, modèle du téléphone, erreur ; aucune donnée personnelle).\n\n$first",
            "Copier le rapport", cancel = "Ignorer") {
            val clipboard = a.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("Rapport DigTube", report))
            notice("Rapport copié : colle-le dans la conversation.", short = true)
        }
    }
}
