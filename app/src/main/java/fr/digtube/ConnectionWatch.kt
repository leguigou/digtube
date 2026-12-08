package fr.digtube

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

/**
 * Surveille l’accès à internet. [onChange] est appelé sur le fil principal : faux quand la connexion est perdue
 * depuis plus de 1,5 s (un passage Wi-Fi → données mobiles ne déclenche rien), vrai quand elle revient.
 */
internal class ConnectionWatch(context: Context, private val onChange: (Boolean) -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var online = true
    private val confirmLoss = Runnable { if (!isOnline()) report(false) }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { main.post { if (isOnline()) report(true) } }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            main.post { if (isOnline()) report(true) }
        }
        override fun onLost(network: Network) {
            main.removeCallbacks(confirmLoss)
            main.postDelayed(confirmLoss, 1500)
        }
    }

    /** Un réseau actif permet d’aller sur internet (validé par Android quand c’est possible). */
    fun isOnline(): Boolean {
        val capabilities = manager?.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun report(value: Boolean) {
        if (value) main.removeCallbacks(confirmLoss)
        if (value == online) return
        online = value
        onChange(value)
    }

    fun start() {
        runCatching { manager?.registerDefaultNetworkCallback(callback) }
        // Lancement sans réseau : on prévient aussi.
        if (!isOnline()) main.postDelayed(confirmLoss, 1500)
    }

    fun stop() {
        main.removeCallbacks(confirmLoss)
        runCatching { manager?.unregisterNetworkCallback(callback) }
    }
}
