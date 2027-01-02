package fr.digtube

import java.net.HttpURLConnection
import java.net.URL

/** Ouvre [url] avec ses délais (ms), laisse [use] régler et lire la connexion, puis la ferme dans tous les cas. */
internal inline fun <T> http(url: String, connect: Int, read: Int, use: (HttpURLConnection) -> T): T {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = connect
        connection.readTimeout = read
        return use(connection)
    } finally {
        connection.disconnect()
    }
}
