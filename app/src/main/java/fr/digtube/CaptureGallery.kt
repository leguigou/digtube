package fr.digtube

import android.app.Dialog
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ExecutorService

internal class CaptureGallery(private val a: MainActivity, private val worker: ExecutorService,
                             private val openSource: (CaptureSource) -> Unit) {
    private var grid: GridView? = null
    @Volatile private var revision = 0
    private var firstVisible = 0

    fun detach() {
        firstVisible = grid?.firstVisiblePosition ?: firstVisible
        grid = null
        revision++
    }

    fun attach(stack: FrameLayout, headerHeight: Int) = with(a) {
        val list = object : GridView(a) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val count = if (View.MeasureSpec.getSize(widthMeasureSpec) >= a.dp(480)) 5 else 4
                numColumns = count
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            horizontalSpacing = dp(4)
            verticalSpacing = dp(4)
            setPadding(dp(8), dp(8), dp(8), dp(24))
            clipToPadding = false
            selector = ColorDrawable(Color.TRANSPARENT)
        }
        grid = list
        stack.addView(list, 0, FrameLayout.LayoutParams(-1, -1).apply { topMargin = headerHeight })
        val message = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), 0)
            addView(label("Recherche des captures…", 16, muted))
        }
        stack.addView(message, 1, FrameLayout.LayoutParams(-1, -1).apply { topMargin = headerHeight })
        list.emptyView = message
        reload()
    }

    fun reload(): Unit = with(a) {
        val list = grid ?: return@with
        val ticket = ++revision
        val anchor = if (list.adapter == null) firstVisible else list.firstVisiblePosition
        val folder = library.captureFolder
        worker.execute {
            val result = runCatching { captures.list(folder) }.getOrNull()
            val history = library.watched().associateBy { it.video.id }
            val entries = result?.entries.orEmpty().map { entry ->
                val source = entry.source
                val old = source.video
                val past = history[old?.id]
                if (old != null && old.title.isBlank() && past != null)
                    entry.copy(source = source.copy(video = past.video.copy(explicitShort = past.short)))
                else entry
            }
            runOnUiThread {
                if (isDestroyed || ticket != revision || grid !== list) return@runOnUiThread
                val message = list.emptyView as LinearLayout
                message.removeAllViews()
                val incomplete = result == null || result.partial
                empty(message, Glyph.CAMERA, if (incomplete) "Un dossier de captures est inaccessible."
                    else "Tes captures apparaîtront ici. Mets une vidéo en pause et touche l’appareil photo.")
                if (incomplete) {
                    message.addView(button("Réessayer", glyph = Glyph.REFRESH) { reload() })
                    if (entries.isNotEmpty()) notice("Certains dossiers sont inaccessibles.")
                }
                list.adapter = Tiles(entries)
                list.setSelection(anchor.coerceIn(0, entries.lastIndex.coerceAtLeast(0)))
            }
        }
    }

    private fun title(source: CaptureSource) = source.video?.label ?: "Vidéo locale"
    private fun moment(source: CaptureSource): String {
        source.frameIndex?.let { return "Image ${it + 1}" }
        val seconds = (source.positionMs ?: return "") / 1000
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    private inner class Tile : ImageView(a) {
        @Volatile var bound: Capture? = null
        init {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = a.rounded(a.card, 6)
            clipToOutline = true
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val side = View.MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(side, side)
        }
    }

    private inner class Tiles(val entries: List<Capture>) : BaseAdapter() {
        private val date = DateFormat.getDateInstance(DateFormat.MEDIUM, java.util.Locale.FRENCH)
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val tile = convertView as? Tile ?: Tile()
            val entry = entries[position]
            if (tile.bound === entry) return tile
            tile.bound = entry
            tile.contentDescription = listOf(title(entry.source), date.format(Date(entry.source.created)), moment(entry.source))
                .filter(String::isNotEmpty).joinToString(" · ")
            tile.setOnClickListener { preview(entry) }
            tile.setImageDrawable(null)
            val token = revision
            worker.execute {
                if (token != revision || tile.bound !== entry) return@execute
                val side = a.dp(128)
                val image = runCatching { a.contentResolver.loadThumbnail(entry.uri, Size(side, side), null) }.getOrNull()
                a.runOnUiThread {
                    if (token == revision && tile.bound === entry) tile.setImageBitmap(image)
                }
            }
            return tile
        }
    }

    private fun preview(entry: Capture) = with(a) {
        val dialog = Dialog(a, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val box = column().apply {
            setBackgroundColor(Color.BLACK)
            setPadding(dp(12), dp(12), dp(12), dp(20))
        }
        val top = row()
        top.addView(iconButton(Glyph.BACK, "Retour", Color.WHITE) { dialog.dismiss() })
        top.addView(label(title(entry.source), 16, Color.WHITE, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(iconButton(Glyph.TRASH, "Supprimer la capture", Color.WHITE) {
            confirmSheet(Glyph.TRASH, "Supprimer cette capture ?",
                "Le fichier sera supprimé du téléphone. La vidéo d’origine sera conservée.", "Supprimer", danger = true) {
                dialog.dismiss()
                worker.execute {
                    val ok = runCatching { captures.delete(entry) }.getOrDefault(false)
                    runOnUiThread {
                        if (!isDestroyed) {
                            notice(if (ok) "Capture supprimée." else "Fichier absent ou suppression impossible.")
                            reload()
                        }
                    }
                }
            }
        })
        box.addView(top)
        val picture = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        box.addView(picture, LinearLayout.LayoutParams(-1, 0, 1f))
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, java.util.Locale.FRENCH).format(Date(entry.source.created))
        box.addView(label(date, 14, Color.LTGRAY).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        })
        if (entry.source.video != null || entry.source.local != null) {
            val suffix = moment(entry.source).let { if (it.isEmpty()) "" else " · $it" }
            box.addView(button("Ouvrir la vidéo$suffix", true, Glyph.PLAY) {
                dialog.dismiss()
                openSource(entry.source)
            }, LinearLayout.LayoutParams(-1, -2))
        } else box.addView(label("Cette ancienne capture ne contient aucun lien vers le fichier local.", 14, Color.LTGRAY))
        dialog.setContentView(box)
        dialog.show()
        worker.execute {
            val image = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, entry.uri)) { decoder, info, _ ->
                    val edge = maxOf(info.size.width, info.size.height)
                    if (edge > 2048) decoder.setTargetSize((info.size.width * 2048 / edge).coerceAtLeast(1),
                        (info.size.height * 2048 / edge).coerceAtLeast(1))
                }
            }.getOrNull()
            runOnUiThread {
                if (!dialog.isShowing || isDestroyed) return@runOnUiThread
                if (image != null) picture.setImageBitmap(image)
                else {
                    dialog.dismiss()
                    notice("Capture supprimée ou inaccessible.")
                    reload()
                }
            }
        }
    }
}
