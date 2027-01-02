package fr.digtube

import android.content.ActivityNotFoundException
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

internal class UpdatePanel(a: MainActivity) : Ui(a) {
    private val updates = AppUpdates(a.applicationContext)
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
    private var banner: LinearLayout? = null
    private var bannerProgress: ProgressBar? = null
    private var bannerStatus: TextView? = null
    private var dismissed = false
    private var autoChecked = false
    private var installAfterDownload = false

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
        banner = null
        bannerProgress = null
        bannerStatus = null
    }

    /**
     * Bandeau affiché sous la barre du haut quand une nouvelle version est disponible.
     * La première fois, vérifie le dépôt en arrière-plan, sans message en cas d’échec.
     */
    fun attachBanner(container: LinearLayout) {
        banner = container
        if (!autoChecked) {
            autoChecked = true
            worker.execute {
                val found = runCatching { updates.restoreDownloaded() ?: updates.check()?.let { it to null } }.getOrNull()
                a.runOnUiThread {
                    if (a.isDestroyed || busy || available != null) return@runOnUiThread
                    if (found != null) {
                        available = found.first
                        apk = found.second
                        message = if (found.second != null) "Version ${found.first.versionName} prête à installer."
                            else "Version ${found.first.versionName} disponible."
                    }
                    renderBanner()
                    render()
                }
            }
        }
        renderBanner()
    }

    private fun renderBanner() {
        val box = banner ?: return
        box.removeAllViews()
        bannerProgress = null
        bannerStatus = null
        val candidate = available
        if (dismissed || candidate == null) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        val white = Color.WHITE
        val card = column().apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(fillStart, fillEnd)
            ).apply { cornerRadius = dp(24).toFloat() }
            elevation = dp(2).toFloat()
            setPadding(dp(16), dp(14), dp(8), dp(12))
        }
        val head = row().apply { gravity = Gravity.TOP }
        head.addView(FrameLayout(a).apply {
            background = rounded(0x33ffffff, 12)
            addView(icon(Glyph.DOWNLOAD, white), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        val copy = column().apply { setPadding(dp(12), 0, dp(4), 0) }
        copy.addView(label("DigTube ${candidate.versionName} est disponible", 16, white, true))
        val status = when {
            downloading -> message ?: "Téléchargement…"
            apk != null -> "Prête à installer. Tes J’aime et réglages sont conservés."
            busy -> message ?: "Préparation…"
            else -> "Version installée : ${updates.versionName}. Tes J’aime et réglages sont conservés."
        }
        bannerStatus = label(status, 13, 0xe6ffffff.toInt()).apply { setPadding(0, dp(2), 0, 0) }
        copy.addView(bannerStatus)
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(iconButton(Glyph.CLOSE, "Masquer jusqu’au prochain lancement", white) {
            dismissed = true
            renderBanner()
        })
        card.addView(head)
        if (downloading) {
            bannerProgress = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = this@UpdatePanel.progress
                progressTintList = ColorStateList.valueOf(white)
                progressBackgroundTintList = ColorStateList.valueOf(0x55ffffff)
            }
            card.addView(bannerProgress, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(10), dp(8), 0)
            })
        } else if (!busy) {
            val verified = apk
            val action = label(if (verified != null) "Installer maintenant" else "Mettre à jour", 16, accent, true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(42)
                setPadding(dp(20), 0, dp(20), 0)
                background = ripple(white, PILL)
                isFocusable = true
                setOnClickListener {
                    if (verified != null) install(verified) else { installAfterDownload = true; download(candidate) }
                }
            }
            card.addView(action, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(54), dp(10), 0, 0) })
        }
        box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(1), dp(8), dp(1), dp(8)) })
    }

    private fun render() {
        renderBanner()
        val section = parent ?: return
        section.removeAllViews()
        section(section, "Mises à jour", "Version installée · ${updates.versionName}")
        statusText = label(message.orEmpty(), 16, muted).apply {
            if (message != null) section.addView(this)
        }
        progressBar = null
        if (downloading) {
            progressBar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = this@UpdatePanel.progress
                section.addView(this)
            }
        }
        val verified = apk
        val candidate = available
        when {
            busy -> Unit
            verified != null -> section.addView(button("Installer la mise à jour", true) { install(verified) })
            candidate != null -> section.addView(button("Télécharger l’APK", true) { download(candidate) })
        }
        section.addView(button("Vérifier les mises à jour", candidate == null) { check() }.apply {
            isEnabled = !busy
        })
        gap(section)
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
                a.runOnUiThread {
                    if (!a.isDestroyed && downloading) {
                        progress = percent
                        message = if (percent == 100) "Vérification de l’APK…" else "Téléchargement… $percent %"
                        progressBar?.progress = percent
                        statusText?.text = message
                        bannerProgress?.progress = percent
                        bannerStatus?.text = message
                    }
                }
            }
        }) { file ->
            apk = file
            message = "Version ${candidate.versionName} prête à installer."
            if (installAfterDownload) {
                installAfterDownload = false
                a.runOnUiThread { install(file) }
            }
        }
    }

    private fun install(file: File) {
        message = try {
            if (updates.openInstaller(a, file)) "Confirme la mise à jour dans l’installateur Android."
            else "Autorise DigTube comme source d’installation, puis reviens toucher « Installer la mise à jour »."
        } catch (error: UpdateFailure) {
            apk = null
            error.message
        } catch (_: ActivityNotFoundException) {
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
            a.runOnUiThread {
                if (!a.isDestroyed) {
                    busy = false
                    downloading = false
                    result.onSuccess(done).onFailure { error ->
                        installAfterDownload = false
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
