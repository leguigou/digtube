package fr.digtube

import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

internal class UpdatePanel(private val activity: MainActivity) {
    private val updates = AppUpdates(activity.applicationContext)
    private val worker = Executors.newSingleThreadExecutor()
    private var parent: LinearLayout? = null
    private var progressBar: ProgressBar? = null
    private var statusText: TextView? = null
    private var available: AvailableUpdate? = null
    private var apk: File? = null
    private var downloading = false
    private var busy = false
    private var progress = 0
    private var message: String? = null
    private var restored = false

    fun consumePermissionReturn(): Boolean = updates.consumePermissionReturn()

    fun attach(container: LinearLayout) {
        parent = container
        if (!restored) {
            restored = true
            run({ updates.restoreDownloaded() }) { saved ->
                if (saved != null) {
                    available = saved.first
                    apk = saved.second
                    message = "Version ${saved.first.versionName} prête à installer."
                }
            }
        } else {
            render()
        }
    }

    fun detach() {
        parent = null
        progressBar = null
        statusText = null
    }

    private fun render() {
        val section = parent ?: return
        section.removeAllViews()
        activity.section(section, "Mises à jour", "Version installée · ${updates.versionName}")
        statusText = activity.label(message.orEmpty(), 15, activity.muted).apply {
            if (message != null) section.addView(this)
        }
        progressBar = null
        if (downloading) {
            progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = this@UpdatePanel.progress
                section.addView(this)
            }
        }
        val verified = apk
        val candidate = available
        when {
            busy -> Unit
            verified != null -> section.addView(activity.button("Installer la mise à jour", true) { install(verified) })
            candidate != null -> section.addView(activity.button("Télécharger l’APK", true) { download(candidate) })
        }
        section.addView(activity.button("Vérifier les mises à jour", candidate == null) { check() }.apply {
            isEnabled = !busy
        })
        activity.gap(section)
    }

    private fun check() {
        available = null
        apk = null
        message = "Vérification auprès du dépôt DigTube…"
        run({ updates.check() }) { result ->
            available = result
            message = if (result == null) "DigTube est à jour." else "Version ${result.versionName} disponible."
        }
    }

    private fun download(candidate: AvailableUpdate) {
        downloading = true
        progress = 0
        message = "Téléchargement… 0 %"
        run({
            updates.download(candidate) { percent ->
                activity.runOnUiThread {
                    if (!activity.isDestroyed && downloading) {
                        progress = percent
                        message = if (percent == 100) "Vérification de l’APK…" else "Téléchargement… $percent %"
                        progressBar?.progress = percent
                        statusText?.text = message
                    }
                }
            }
        }) { file ->
            apk = file
            message = "Version ${candidate.versionName} prête à installer."
        }
    }

    private fun install(file: File) {
        message = try {
            if (updates.openInstaller(activity, file)) "Confirme la mise à jour dans l’installateur Android."
            else "Autorise DigTube comme source d’installation, puis reviens toucher « Installer la mise à jour »."
        } catch (error: UpdateFailure) {
            apk = null
            error.message
        } catch (_: android.content.ActivityNotFoundException) {
            "Android n’a pas pu ouvrir l’installateur de paquets."
        } catch (_: SecurityException) {
            "Android refuse l’installation depuis DigTube sur cet appareil."
        }
        render()
    }

    private fun <T> run(work: () -> T, done: (T) -> Unit) {
        busy = true
        render()
        worker.execute {
            val result = runCatching(work)
            activity.runOnUiThread {
                if (!activity.isDestroyed) {
                    busy = false
                    downloading = false
                    result.onSuccess(done).onFailure { error ->
                        message = (error as? UpdateFailure)?.message ?: "Le dépôt APK est inaccessible. Réessaie dans un instant."
                    }
                    render()
                }
            }
        }
    }

    fun close() {
        detach()
        worker.shutdownNow()
    }
}