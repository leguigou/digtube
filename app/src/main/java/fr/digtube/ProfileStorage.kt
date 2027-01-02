package fr.digtube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal enum class ProfileImage(val request: Int, val edge: Int) {
    AVATAR(Requests.PROFILE_AVATAR, 512), BANNER(Requests.PROFILE_BANNER, 1600);

    fun dimensions(width: Int, height: Int): Pair<Int, Int> {
        val scale = minOf(1.0, edge.toDouble() / maxOf(width, height))
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }
}

internal data class ProfilePictures(val avatar: Bitmap? = null, val banner: Bitmap? = null)

/** Les choix locaux ne transitent ni par le cache réseau ni par la sauvegarde du compte. */
internal class ProfileStorage(context: Context) {
    private val app = context.applicationContext
    private companion object {
        val io = Executors.newSingleThreadExecutor()
    }

    private fun file(owner: String, kind: ProfileImage): AtomicFile {
        require(owner == "guest" || YouTubeLinks.isChannelId(owner))
        return AtomicFile(File(app.noBackupFilesDir, "profiles/$owner/${kind.name}.webp"))
    }

    fun load(owner: String, done: (ProfilePictures) -> Unit) = io.execute {
        fun read(kind: ProfileImage) = runCatching {
            file(owner, kind).openRead().use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
        done(ProfilePictures(read(ProfileImage.AVATAR), read(ProfileImage.BANNER)))
    }

    fun change(owner: String, kind: ProfileImage, uri: Uri?, done: (Boolean) -> Unit) = io.execute {
        val result = runCatching {
            val target = file(owner, kind)
            if (uri == null) {
                target.delete()
                check(!target.baseFile.exists())
            } else {
                require(uri.scheme == "content")
                val source = ImageDecoder.createSource(app.contentResolver, uri)
                val picture = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val (w, h) = kind.dimensions(info.size.width, info.size.height)
                    decoder.setTargetSize(w, h)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                try {
                    val stream = target.startWrite()
                    try {
                        check(picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 92, stream))
                        target.finishWrite(stream)
                    } catch (error: Throwable) {
                        target.failWrite(stream)
                        throw error
                    }
                } finally {
                    picture.recycle()
                }
            }
        }
        done(result.isSuccess)
    }
}
