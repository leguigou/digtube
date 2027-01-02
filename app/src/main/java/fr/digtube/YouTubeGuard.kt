package fr.digtube

import java.net.URL

/**
 * Ménage les requêtes vers youtube.com pour éviter la vérification « Confirmez que vous n’êtes pas un robot ».
 * - [pace] espace les requêtes : au plus une toutes les 150 ms, tous fils confondus.
 * - [report] repère un blocage (SignInConfirmNotBot, reCAPTCHA, code 429) : pendant 15 minutes, les lectures
 *   d’arrière-plan (vérification des chaînes, posts, vidéos liées, préparation des Shorts) sont suspendues.
 *   Ce que tu demandes toi-même (lire une vidéo, Réessayer) reste permis.
 */
internal object YouTubeGuard {
    const val MESSAGE = "YouTube limite temporairement les lectures depuis ta connexion. Réessaie dans quelques minutes."
    private const val GAP_MS = 150L
    private const val PAUSE_MS = 15 * 60_000L

    @Volatile private var blockedUntil = 0L
    private val lock = Any()
    private var nextSlot = 0L

    /** Vrai pendant la pause qui suit un blocage : ne rien lancer en arrière-plan vers youtube.com. */
    val blocked get() = System.currentTimeMillis() < blockedUntil

    fun isYouTube(url: String) = runCatching { URL(url).host.orEmpty() }.getOrDefault("").let { host ->
        host == "youtube.com" || host.endsWith(".youtube.com")
    }

    /** Attend son tour avant une requête vers youtube.com. */
    fun pace(url: String) {
        if (!isYouTube(url)) return
        val wait = synchronized(lock) {
            val now = System.currentTimeMillis()
            val slot = maxOf(now, nextSlot)
            nextSlot = slot + GAP_MS
            slot - now
        }
        if (wait > 0) Thread.sleep(wait)
    }

    /** Blocage de YouTube (vérification anti-robot ou trop de requêtes) ? */
    fun isBotCheck(error: Throwable?): Boolean {
        var current = error
        var depth = 0
        while (current != null && depth++ < 8) {
            val name = current.javaClass.simpleName
            val text = current.message.orEmpty()
            if (name.contains("SignInConfirmNotBot") || name.contains("ReCaptcha") ||
                (current is GoogleHttpFailure && current.status == 429) ||
                text.contains("not a bot", ignoreCase = true) || text.contains("code 429")) return true
            current = current.cause
        }
        return false
    }

    /** À appeler sur chaque échec : un blocage suspend l’arrière-plan pendant 15 minutes. Renvoie vrai si c’en est un. */
    fun report(error: Throwable?): Boolean {
        if (!isBotCheck(error)) return false
        blockedUntil = System.currentTimeMillis() + PAUSE_MS
        return true
    }
}
