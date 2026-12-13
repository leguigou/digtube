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
                activity.runOnUiThread {
                    if (activity.isDestroyed || busy || available != null) return@runOnUiThread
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
            box.visibility = android.view.View.GONE
            return
        }
        box.visibility = android.view.View.VISIBLE
        val white = android.graphics.Color.WHITE
        val card = activity.column().apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(activity.fillStart, activity.fillEnd)
            ).apply { cornerRadius = activity.dp(24).toFloat() }
            elevation = activity.dp(2).toFloat()
            setPadding(activity.dp(16), activity.dp(14), activity.dp(8), activity.dp(12))
        }
        val head = activity.row().apply { gravity = android.view.Gravity.TOP }
        head.addView(android.widget.FrameLayout(activity).apply {
            background = activity.rounded(0x33ffffff, 12)
            addView(activity.icon(Glyph.DOWNLOAD, white), android.widget.FrameLayout.LayoutParams(activity.dp(22), activity.dp(22), android.view.Gravity.CENTER))
        }, LinearLayout.LayoutParams(activity.dp(42), activity.dp(42)))
        val copy = activity.column().apply { setPadding(activity.dp(12), 0, activity.dp(4), 0) }
        copy.addView(activity.label("DigTube ${candidate.versionName} est disponible", 16, white, true))
        val status = when {
            downloading -> message ?: "Téléchargement…"
            apk != null -> "Prête à installer. Tes J’aime et réglages sont conservés."
            busy -> message ?: "Préparation…"
            else -> "Version installée : ${updates.versionName}. Tes J’aime et réglages sont conservés."
        }
        bannerStatus = activity.label(status, 13, 0xe6ffffff.toInt()).apply { setPadding(0, activity.dp(2), 0, 0) }
        copy.addView(bannerStatus)
        head.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(activity.iconButton(Glyph.CLOSE, "Masquer jusqu’au prochain lancement", white) {
            dismissed = true
            renderBanner()
        })
        card.addView(head)
        if (downloading) {
            bannerProgress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = this@UpdatePanel.progress
                progressTintList = android.content.res.ColorStateList.valueOf(white)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x55ffffff)
            }
            card.addView(bannerProgress, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, activity.dp(10), activity.dp(8), 0)
            })
        } else if (!busy) {
            val verified = apk
            val action = activity.label(if (verified != null) "Installer maintenant" else "Mettre à jour", 16, activity.accent, true).apply {
                gravity = android.view.Gravity.CENTER
                minHeight = activity.dp(42)
                setPadding(activity.dp(20), 0, activity.dp(20), 0)
                background = activity.ripple(white, PILL)
                isFocusable = true
                setOnClickListener {
                    if (verified != null) install(verified) else { installAfterDownload = true; download(candidate) }
                }
            }
            card.addView(action, LinearLayout.LayoutParams(-2, -2).apply { setMargins(activity.dp(54), activity.dp(10), 0, 0) })
        }
        box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(activity.dp(1), activity.dp(8), activity.dp(1), activity.dp(8)) })
    }

    private fun render() {
        renderBanner()
        val section = parent ?: return
        section.removeAllViews()
        activity.section(section, "Mises à jour", "Version installée · ${updates.versionName}")
        statusText = activity.label(message.orEmpty(), 16, activity.muted).apply {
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
                activity.runOnUiThread { install(file) }
            }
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