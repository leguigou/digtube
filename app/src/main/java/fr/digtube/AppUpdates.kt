package fr.digtube

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

internal data class AvailableUpdate(
    val versionCode: Long,
    val versionName: String,
    val size: Long,
    val sha256: String
)

internal class UpdateFailure(message: String) : IOException(message)

internal class AppUpdates(private val context: Context) {
    companion object {
        private const val DEPOT = "https://digtube.deloffre.fr/apk"
        private const val APK = "$DEPOT/latest.apk"
        private const val MAX_MANIFEST_BYTES = 64L * 1024
        private const val MAX_APK_BYTES = 200L * 1024 * 1024
        private val hashFormat = Regex("[0-9a-f]{64}")
    }

    private val cache = File(context.cacheDir, "updates")
    private val preferences = context.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val packageManager = context.packageManager

    @Suppress("DEPRECATION")
    private val installed = packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    val versionName: String = installed.versionName.orEmpty()

    fun check(): AvailableUpdate? {
        val text = fetch("$DEPOT/latest.json") { _, input ->
            ByteArrayOutputStream().use { output ->
                copyBounded(input, MAX_MANIFEST_BYTES) { buffer, count -> output.write(buffer, 0, count) }
                output.toString(Charsets.UTF_8.name())
            }
        }
        return parseManifest(text).takeIf { it.versionCode > installed.longVersionCode }
    }

    private fun parseManifest(text: String): AvailableUpdate =
        try {
            val manifest = JSONObject(text)
            val version = manifest.exactLong("versionCode")
            val name = manifest.get("versionName") as? String ?: error("versionName")
            val size = manifest.exactLong("size")
            val hash = (manifest.get("sha256") as? String)?.lowercase(Locale.ROOT) ?: error("sha256")
            require(manifest.get("apkUrl") == APK)
            require(version > 0 && name.isNotBlank() && name.length <= 60 &&
                size in 1..MAX_APK_BYTES && hashFormat.matches(hash))
            AvailableUpdate(version, name, size, hash)
        } catch (_: Exception) {
            throw UpdateFailure("Le dépôt a renvoyé des informations de version invalides.")
        }

    fun download(update: AvailableUpdate, progress: (Int) -> Unit): File {
        if (update.versionCode <= installed.longVersionCode) {
            throw UpdateFailure("Cette version n’est pas plus récente que la version installée.")
        }
        if (!cache.isDirectory && !cache.mkdirs()) throw UpdateFailure("Le dossier de téléchargement est indisponible.")
        val destination = fileFor(update)
        val temporary = File.createTempFile("update-", ".apk", cache)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var transferred = 0L
            var reported = -1
            fetch(APK) { length, input ->
                if (length >= 0 && length != update.size) invalidFile()
                temporary.outputStream().buffered().use { output ->
                    copyBounded(input, update.size) { buffer, count ->
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        transferred += count
                        val percent = (100 * transferred / update.size).toInt()
                        if (reported != percent) {
                            reported = percent
                            progress(percent)
                        }
                    }
                }
            }

            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (transferred != update.size || hash != update.sha256) invalidFile()
            verifyPackage(temporary, update)
            val previous = stagedUpdate()?.let(::fileFor)
            Files.move(temporary.toPath(), destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING)
            val manifest = JSONObject()
                .put("versionCode", update.versionCode)
                .put("versionName", update.versionName)
                .put("size", update.size)
                .put("sha256", update.sha256)
                .put("apkUrl", APK)
            preferences.edit().putString("staged", manifest.toString()).commit()
            if (previous != null && previous != destination) previous.delete()
            return destination
        } finally {
            temporary.delete()
        }
    }

    fun restoreDownloaded(): Pair<AvailableUpdate, File>? {
        val update = stagedUpdate() ?: return null
        val file = fileFor(update)
        if (!file.isFile || update.versionCode <= installed.longVersionCode) return null
        try {
            if (file.length() != update.size) invalidFile()
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                copyBounded(input, update.size) { buffer, count -> digest.update(buffer, 0, count) }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != update.sha256) invalidFile()
            verifyPackage(file, update)
            return update to file
        } catch (_: IOException) {
            file.delete()
            preferences.edit().remove("staged").apply()
            return null
        }
    }

    /**
     * Ménage du dossier des mises à jour : garde seulement l’APK téléchargé d’une version plus récente que celle
     * installée. Les APK déjà installés et les téléchargements interrompus (plus d’une heure) sont supprimés.
     * Rend les octets libérés.
     */
    fun cleanUp(): Long {
        val staged = stagedUpdate()?.takeIf { it.versionCode > installed.longVersionCode }
        if (staged == null) preferences.edit().remove("staged").apply()
        val keep = staged?.let(::fileFor)
        var freed = 0L
        // Un fichier touché dans l’heure peut être un téléchargement en cours : il est laissé.
        val recent = System.currentTimeMillis() - 60 * 60_000L
        cache.listFiles().orEmpty().filter { it.isFile && it != keep && it.lastModified() < recent }.forEach { file ->
            val length = file.length()
            if (file.delete()) freed += length
        }
        return freed
    }

    private fun stagedUpdate(): AvailableUpdate? = preferences.getString("staged", null)?.let {
        runCatching { parseManifest(it) }.getOrNull()
    }

    private fun fileFor(update: AvailableUpdate): File =
        File(cache, "digtube-${update.versionCode}-${update.sha256}.apk")

    fun consumePermissionReturn(): Boolean {
        val requested = preferences.getBoolean("return_to_updates", false)
        if (requested) preferences.edit().remove("return_to_updates").commit()
        return requested
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(file: File, update: AvailableUpdate) {
        val candidate = packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: invalidFile()
        if (candidate.packageName != context.packageName || candidate.longVersionCode != update.versionCode ||
            candidate.versionName != update.versionName) invalidFile()
        val trust = installed.signingInfo?.apkContentsSigners.orEmpty().toSet()
        if (trust.isEmpty() || candidate.signingInfo?.apkContentsSigners.orEmpty().toSet() != trust) {
            throw UpdateFailure("La signature de l’APK diffère de celle de l’application installée.")
        }
        if ((candidate.applicationInfo?.minSdkVersion ?: 0) > Build.VERSION.SDK_INT) {
            throw UpdateFailure("Cette version demande un Android plus récent.")
        }
    }

    fun openInstaller(activity: Activity, apk: File): Boolean {
        if (!apk.isFile) throw UpdateFailure("L’APK n’est plus disponible. Télécharge-le à nouveau.")
        if (!packageManager.canRequestPackageInstalls()) {
            preferences.edit().putBoolean("return_to_updates", true).commit()
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))
                )
            } catch (error: RuntimeException) {
                consumePermissionReturn()
                throw error
            }
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        return true
    }

    private fun <T> fetch(address: String, read: (Long, InputStream) -> T): T {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Cache-Control", "no-cache")
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw UpdateFailure("Le dépôt APK est indisponible (HTTP $status).")
            return connection.inputStream.use { read(connection.contentLengthLong, it) }
        } finally {
            connection.disconnect()
        }
    }

    private fun copyBounded(input: InputStream, limit: Long, consume: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var transferred = 0L
        while (true) {
            if (Thread.currentThread().isInterrupted) throw IOException("Téléchargement interrompu.")
            val count = input.read(buffer)
            if (count < 0) return
            transferred += count
            if (transferred > limit) invalidFile()
            consume(buffer, count)
        }
    }

    private fun JSONObject.exactLong(key: String): Long = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> error(key)
    }

    private fun invalidFile(): Nothing = throw UpdateFailure("Le fichier reçu ne correspond pas à la mise à jour annoncée. Vérifie de nouveau la version.")
}

// Limit the provider to the private update cache and temporary read grants.
internal class UpdateFileProvider : FileProvider()
