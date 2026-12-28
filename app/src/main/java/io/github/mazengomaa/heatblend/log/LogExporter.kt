package io.github.mazengomaa.heatblend.log

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Gets the log off the phone: into Download/HeatBlend (no storage permission needed) or through the share sheet. */
object LogExporter {
    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    /** Returns the saved file's Uri, or null if the system refused. */
    fun saveToDownloads(ctx: Context, log: FileAppLog): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "heatblend-${stamp()}.log")
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/HeatBlend")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        val ok = ctx.contentResolver.openOutputStream(uri)?.use { log.copyTo(it); true } ?: false
        return if (ok) uri else null
    }

    /** A share sheet for [text] as a file [name] of type [mime] (written to the shared cache folder). */
    fun shareTextIntent(ctx: Context, name: String, mime: String, text: String, title: String): Intent =
        shareFile(ctx, sharedFile(ctx, name).apply { writeText(text) }, mime, title)

    fun shareIntent(ctx: Context, log: FileAppLog): Intent {
        val file = sharedFile(ctx, "heatblend-${stamp()}.log")
        file.outputStream().use { log.copyTo(it) }
        return shareFile(ctx, file, "text/plain", "Send HeatBlend log")
    }

    /** [name] in the shared cache folder (the FileProvider's root). */
    private fun sharedFile(ctx: Context, name: String) = File(File(ctx.cacheDir, "shared").apply { mkdirs() }, name)

    /** A share sheet titled [title] for [file] (in the shared cache folder) as [mime]. */
    private fun shareFile(ctx: Context, file: File, mime: String, title: String): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.logs", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, title)
    }
}
