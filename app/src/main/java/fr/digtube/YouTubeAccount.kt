package fr.digtube

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import org.json.JSONObject
import java.util.concurrent.Executors

internal data class YouTubeProfile(
    val channels: List<Channel>,
    val subscriptions: Page<Channel>? = null
)

internal class YouTubeAccount(private val activity: Activity, private val changed: () -> Unit) {
    companion object {
        const val AUTHORIZE = 41
        private const val READ_ONLY = "https://www.googleapis.com/auth/youtube.readonly"
    }

    private val store = activity.getSharedPreferences("youtube_session", Context.MODE_PRIVATE)
    private val client by lazy { Identity.getAuthorizationClient(activity) }
    private val worker = Executors.newSingleThreadExecutor()
    private var accessToken: String? = null
    private var generation = 0

    var resolving = false
        private set
    var loading = false
        private set
    var profile: YouTubeProfile? = null
        private set
    var message: String? = null
        private set

    fun restore(pendingConsent: Boolean) {
        if (pendingConsent) {
            resolving = true
            loading = true
            changed()
        } else if (store.getBoolean("linked", false)) {
            authorize(interactive = false)
        }
    }

    fun connect() = authorize(interactive = true)

    private fun authorize(interactive: Boolean) {
        if (loading) return
        val availability = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity)
        if (availability != ConnectionResult.SUCCESS) {
            message = "La connexion demande une version à jour des services Google Play."
            changed()
            return
        }

        val ticket = ++generation
        loading = true
        message = null
        changed()

        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(READ_ONLY))).build()
        client.authorize(request)
            .addOnSuccessListener { result ->
                if (ticket != generation) return@addOnSuccessListener
                if (result.hasResolution()) {
                    if (!interactive) {
                        finish("Reconnecte-toi pour retrouver ton compte YouTube.")
                        return@addOnSuccessListener
                    }
                    val consent = result.pendingIntent
                    if (consent == null) {
                        finish("Google n’a pas pu ouvrir la demande d’accès.")
                        return@addOnSuccessListener
                    }
                    resolving = true
                    runCatching {
                        activity.startIntentSenderForResult(consent.intentSender, AUTHORIZE, null, 0, 0, 0)
                    }.onFailure { finish("Google n’a pas pu ouvrir la demande d’accès.") }
                } else {
                    accept(result)
                }
            }
            .addOnFailureListener {
                if (ticket == generation) finish(authorizationMessage(it))
            }
    }

    fun receive(resultCode: Int, data: Intent?) {
        if (!resolving) return
        resolving = false
        if (resultCode != Activity.RESULT_OK || data == null) {
            finish("Connexion annulée.")
            return
        }
        runCatching { client.getAuthorizationResultFromIntent(data) }
            .onSuccess(::accept)
            .onFailure { finish(authorizationMessage(it)) }
    }

    private fun accept(result: AuthorizationResult) {
        val token = result.accessToken?.takeIf(String::isNotBlank)
        if (token == null || READ_ONLY !in result.grantedScopes) {
            finish("L’accès en lecture au compte YouTube n’a pas été accordé.")
            return
        }
        accessToken = token
        request(token, { YouTubeProfile(it.channels()) }) { result ->
            result.onSuccess {
                profile = it
                store.edit().putBoolean("linked", true).apply()
                fetchSubscriptions(cursor = null)
            }.onFailure {
                accessToken = null
                finish(apiMessage(it, "Le profil YouTube n’a pas pu être chargé."))
            }
        }
    }

    fun moreSubscriptions() {
        val current = profile ?: return
        if (loading) return
        if (current.subscriptions != null && current.subscriptions.next == null) return
        fetchSubscriptions(current.subscriptions?.next)
    }

    private fun fetchSubscriptions(cursor: String?) {
        val current = profile ?: return
        val token = accessToken ?: return
        loading = true
        message = null
        changed()
        request(token, { it.subscriptions(cursor) }) { result ->
            result.onSuccess { page ->
                val all = (current.subscriptions?.items.orEmpty() + page.items).distinctBy(Channel::id)
                profile = current.copy(subscriptions = Page(all, page.next))
                finish()
            }.onFailure { error ->
                if (error is GoogleHttpFailure && error.status == 401) {
                    forget()
                }
                finish(apiMessage(error, "Les abonnements YouTube n’ont pas pu être chargés."))
            }
        }
    }

    private fun <T> request(token: String, load: (YouTubeAccountApi) -> T, done: (Result<T>) -> Unit) {
        val ticket = generation
        worker.execute {
            val result = runCatching { load(YouTubeAccountApi(token)) }
            activity.runOnUiThread {
                if (ticket == generation && !activity.isDestroyed) done(result)
            }
        }
    }

    fun disconnect() {
        forget()
        finish()
    }

    private fun forget() {
        generation++
        val token = accessToken
        accessToken = null
        profile = null
        store.edit().remove("linked").apply()
        if (token != null) {
            client.clearToken(ClearTokenRequest.builder().setToken(token).build())
        }
    }

    private fun finish(status: String? = null) {
        resolving = false
        loading = false
        message = status
        changed()
    }

    fun close() {
        generation++
        accessToken = null
        worker.shutdownNow()
    }

    private fun authorizationMessage(error: Throwable): String {
        val status = (error as? ApiException)?.statusCode
        return when (status) {
            CommonStatusCodes.CANCELED -> "Connexion annulée."
            CommonStatusCodes.NETWORK_ERROR -> "Connexion à Google indisponible. Réessaie dans un instant."
            CommonStatusCodes.DEVELOPER_ERROR -> "Cette version doit être autorisée dans Google Cloud pour se connecter."
            null -> "La connexion Google n’est pas disponible."
            else -> "La connexion Google est indisponible sur cet appareil (code $status)."
        }
    }

    private fun apiMessage(error: Throwable, fallback: String): String = when ((error as? GoogleHttpFailure)?.status) {
        401 -> "La session YouTube a expiré. Reconnecte-toi."
        403 -> "YouTube a refusé cet accès. Vérifie que YouTube Data API est activée et que ton compte peut utiliser l’application."
        else -> fallback
    }
}

internal class YouTubeAccountApi(private val token: String) {
    fun channels(): List<Channel> = items(get("channels", "part" to "snippet", "mine" to "true")).mapNotNull { item ->
        channel(item.optString("id"), item.optJSONObject("snippet")?.optString("title").orEmpty())
    }

    fun subscriptions(cursor: String?): Page<Channel> {
        val filters = mutableListOf("part" to "snippet", "mine" to "true", "maxResults" to "25", "order" to "alphabetical")
        if (cursor != null) filters += "pageToken" to cursor
        val data = get("subscriptions", *filters.toTypedArray())
        val channels = items(data).mapNotNull { item ->
            val snippet = item.optJSONObject("snippet") ?: return@mapNotNull null
            val id = snippet.optJSONObject("resourceId")?.optString("channelId").orEmpty()
            channel(id, snippet.optString("title"))
        }
        return Page(channels, data.optString("nextPageToken").ifBlank { null })
    }

    private fun channel(id: String, title: String): Channel? =
        id.takeIf(YouTubeLinks::isChannelId)?.let { Channel(it, title.ifBlank { it }) }

    private fun get(path: String, vararg params: Pair<String, String>): JSONObject {
        val uri = Uri.parse("https://www.googleapis.com/youtube/v3/$path").buildUpon()
        params.forEach { (name, value) -> uri.appendQueryParameter(name, value) }
        return connect(uri.build().toString(), accessToken = token) { input ->
            JSONObject(input.bufferedReader().readText())
        }
    }

    private fun items(data: JSONObject): List<JSONObject> = data.optJSONArray("items")?.let { items ->
        (0 until items.length()).mapNotNull(items::optJSONObject)
    }.orEmpty()
}