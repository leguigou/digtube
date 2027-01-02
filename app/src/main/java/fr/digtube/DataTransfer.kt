package fr.digtube

import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/** Sauvegarde automatique, export, import et restauration des données. */

internal val backupWriter = Executors.newSingleThreadExecutor()
internal const val EXPORT_JSON = 61
internal const val EXPORT_CSV = 62
internal const val IMPORT_DATA = 63
private const val BACKUP_NAME = "digtube-sauvegarde.json"
internal class DataTransfer(a: MainActivity) : Ui(a) {
    /** Page Réglages › Historique et données : chiffres, boutons alignés, dernières actions. */
    fun dataControls(box: LinearLayout) {
        val watched = library.watchIndex()
        val shortsSeen = watched.count(WatchSummary::short)
        val stats = listOf(
            watched.size - shortsSeen to "Vidéos vues", shortsSeen to "Shorts vus", library.liked().size to "Vidéos aimées",
            library.likedChannels().size to "Chaînes aimées", library.channels().size to "Chaînes suivies",
            library.shorts().size to "Shorts gardés")
        stats.chunked(3).forEach { chunk ->
            val line = row().apply { setPadding(0, dp(4), 0, dp(4)) }
            chunk.forEachIndexed { index, (count, caption) ->
                val cell = column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = rounded(surface, 18)
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                }
                cell.addView(gradientText(label("$count", 20, textColor, true)).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) })
                cell.addView(label(caption, 12, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(8) })
            }
            box.addView(line)
        }
        fun pair(first: Button, second: Button) {
            val line = row()
            line.addView(first, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(4), dp(4), dp(4)) })
            line.addView(second, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), 0, dp(4)) })
            box.addView(line)
        }
        box.addView(button("Historique de visionnage", true, Glyph.PLAY) { a.historyScreen.openHistory(0, Screen.SETTINGS) },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(4)) })
        pair(button("Mes J’aime", glyph = Glyph.HEART) { a.historyScreen.openHistory(1, Screen.SETTINGS) },
            button("Activité", glyph = Glyph.HISTORY) { a.historyScreen.openHistory(2, Screen.SETTINGS) })
        pair(button("Export JSON", glyph = Glyph.DOWNLOAD) { exportData(json = true) },
            button("Export CSV", glyph = Glyph.DOWNLOAD) { exportData(json = false) })
        box.addView(button("Importer une sauvegarde", glyph = Glyph.UPLOAD) { importData() },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })

        val recent = library.activity().take(5)
        val head = row().apply { setPadding(dp(2), dp(14), 0, dp(2)) }
        head.addView(label("Dernières actions", 16, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (recent.isNotEmpty()) head.addView(label("Tout voir", 14, accent, true).apply {
            setPadding(dp(10), dp(8), dp(4), dp(8))
            isFocusable = true
            setOnClickListener { a.historyScreen.openHistory(2, Screen.SETTINGS) }
        })
        box.addView(head)
        if (recent.isEmpty()) box.addView(label("Aucune action enregistrée pour l’instant.", 13, muted).apply { setPadding(dp(2), dp(4), 0, dp(4)) })
        recent.forEach { entry ->
            a.historyScreen.activityRow(box, entry)
            (box.getChildAt(box.childCount - 1) as LinearLayout).let { line ->
                // Dans ce résumé, l’heure est remplacée par le jour quand l’action n’est pas d’aujourd’hui.
                val day = a.historyScreen.historyDay(entry.at)
                if (day != "Aujourd’hui") (line.getChildAt(line.childCount - 1) as TextView).text = day.substringBefore(' ').let {
                    if (day == "Hier") "Hier" else Instant.ofEpochMilli(entry.at).atZone(ZoneId.systemDefault())
                        .toLocalDate().format(DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH))
                }
            }
        }

        val saved = row().apply { setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(accentSurface, 12) }
        saved.addView(icon(Glyph.CHECK, accent), LinearLayout.LayoutParams(dp(18), dp(18)))
        saved.addView(label("Sauvegarde automatique : Téléchargements › DigTube › $BACKUP_NAME", 12, textColor).apply {
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(saved, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        box.addView(label("L’export contient tes J’aime (avec leur date), ton historique de visionnage, tes chaînes suivies, " +
            "tes Shorts enregistrés et tes réglages. La clé API n’est jamais exportée. Le JSON se réimporte, le CSV s’ouvre dans un tableur.",
            12, muted).apply { setPadding(dp(4), dp(8), dp(4), 0) })
    }

    /**
     * Sauvegarde automatique dans Téléchargements/DigTube à chaque sortie de l’appli si les données ont changé.
     * Ce fichier reste sur le téléphone même si DigTube est désinstallé.
     */
    fun backupIfChanged() {
        val resolver = a.contentResolver
        backupWriter.execute {
            if (!library.canBackUp() || library.isEmpty()) return@execute
            val signature = library.backupSignature()
            if (signature == library.backupHash) return@execute
            val saved = runCatching {
                val content = library.export()
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val folder = "${android.os.Environment.DIRECTORY_DOWNLOADS}/DigTube/"
                val existing = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                    "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${android.provider.MediaStore.MediaColumns.RELATIVE_PATH}=?",
                    arrayOf(BACKUP_NAME, folder), null)?.use { cursor ->
                    if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
                }
                val target = existing ?: resolver.insert(collection, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, BACKUP_NAME)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                }) ?: error("Téléchargements indisponible")
                resolver.openOutputStream(target, "wt")!!.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            }
            if (saved.isSuccess) library.backupHash = signature
        }
    }

    /** Après une réinstallation, propose une fois de récupérer la sauvegarde automatique. */
    fun offerRestore() {
        if (!library.isEmpty() || library.restoreOffered) return
        library.restoreOffered = true
        confirmSheet(Glyph.UPLOAD, "Récupérer tes données ?",
            "Si tu avais déjà utilisé DigTube, choisis le fichier « $BACKUP_NAME » dans Téléchargements › DigTube " +
                "pour retrouver tes J’aime, tes chaînes et tes réglages.", "Choisir le fichier", cancel = "Plus tard") { importData() }
    }

    private fun exportData(json: Boolean) {
        val date = LocalDate.now()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (json) "application/json" else "text/csv"
            putExtra(Intent.EXTRA_TITLE, if (json) "digtube-donnees-$date.json" else "digtube-jaime-$date.csv")
        }
        runCatching { a.startActivityForResult(intent, if (json) EXPORT_JSON else EXPORT_CSV) }
            .onFailure { notice("Aucune application ne permet d’enregistrer le fichier.") }
    }

    private fun importData() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        runCatching { a.startActivityForResult(intent, IMPORT_DATA) }
            .onFailure { notice("Aucune application ne permet d’ouvrir un fichier.") }
    }

    fun writeExport(uri: Uri, json: Boolean) {
        backupWriter.execute {
            val result = runCatching {
                check(library.canBackUp())
                val content = if (json) library.export() else "\uFEFF" + library.exportCsv()
                a.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            }
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                if (result.isSuccess) {
                    library.note(if (json) "export_json" else "export_csv", "Export ${if (json) "JSON" else "CSV"}")
                    notice("Données exportées.")
                } else notice("L’export a échoué.")
            }
        }
    }

    fun readImport(uri: Uri) {
        runCatching {
            val text = a.contentResolver.openInputStream(uri)!!.use { stream ->
                val bytes = stream.readBytes()
                require(bytes.size < 5_000_000) { "Fichier trop volumineux." }
                String(bytes, Charsets.UTF_8)
            }
            library.import(text)
        }.onSuccess { added ->
            a.feedLoader.feedCache = null
            notice(if (added == 0) "Rien de nouveau à importer." else "$added éléments importés.")
            a.show(a.screen, a.pageScroll.readingOrigin?.scrollY ?: 0)
        }.onFailure { notice(it.message?.takeIf { _ -> it is IllegalArgumentException } ?: "Ce fichier ne peut pas être importé.") }
    }
}
