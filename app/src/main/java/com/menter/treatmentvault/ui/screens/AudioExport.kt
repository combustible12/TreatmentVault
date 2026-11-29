package com.menter.treatmentvault.ui.screens

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import com.menter.treatmentvault.data.CustomEntryEntity
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object AudioExport {
    fun checkedFile(context: Context, file: File): File {
        val root = File(context.filesDir, "attachments").canonicalFile
        return file.canonicalFile.also {
            require(it.parentFile == root && it.isFile && it.length() > 0L) { "录音文件不存在或为空" }
        }
    }

    private fun source(context: Context, entry: CustomEntryEntity): File {
        val name = richBodyAudioNames(entry.content).firstOrNull()
            ?: error("没有关联音频")
        return checkedFile(context, attachmentFile(context, name))
    }

    fun copyToDocument(context: Context, file: File, destination: Uri) {
        checkedFile(context, file).inputStream().use { input ->
            val output = context.contentResolver.openOutputStream(destination, "wt")
            requireNotNull(output) { "无法写入所选位置" }.use { input.copyTo(it) }
        }
    }

    fun displayName(file: File, title: String): String {
        val ext = file.extension
        val cleanTitle = title.replace(Regex("""[\p{Cntrl}\\/:*?"<>|]"""), "_").trim()
        val withoutExtension = if (ext.isNotEmpty() && cleanTitle.endsWith(".$ext", ignoreCase = true)) {
            cleanTitle.dropLast(ext.length + 1)
        } else cleanTitle
        val base = withoutExtension.trim(' ', '.').ifBlank { "录音" }
        val end = base.offsetByCodePoints(0, minOf(60, base.codePointCount(0, base.length)))
        return base.substring(0, end) + if (ext.isEmpty()) "" else ".$ext"
    }

    private fun mimeType(file: File): String = when (val ext = file.extension.lowercase()) {
        "m4a" -> "audio/mp4"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "audio/*"
    }

    fun createDocument(context: Context, file: File, title: String): Intent {
        checkedFile(context, file)
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType(file)
            putExtra(Intent.EXTRA_TITLE, displayName(file, title))
        }
    }

    fun writeZip(context: Context, entries: List<CustomEntryEntity>, output: OutputStream, includeNotes: Boolean) {
        require(entries.isNotEmpty()) { "请先选择录音" }
        val files = entries.map { it to source(context, it) }
        ZipOutputStream(output).use { zip ->
            files.forEachIndexed { index, pair ->
                val entry = pair.first
                val file = pair.second
                val base = (index + 1).toString() + "_" + entry.title.ifBlank { "录音" }
                    .replace(Regex("[^\\p{L}\\p{N}_-]"), "_").take(45)
                zip.putNextEntry(ZipEntry(base + "." + file.extension.ifBlank { "m4a" }))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                if (includeNotes) {
                    val notes = richBodyPlainText(entry.content)
                        .replace(Regex("\\[\\[audiomark:[^\\]]+]]"), "").trim()
                    val markers = audioMarkersFromContent(entry.content)
                    val content = buildString {
                        appendLine("标题：" + entry.title)
                        appendLine("日期：" + entry.date)
                        if (notes.isNotBlank()) {
                            appendLine("文字备注：")
                            appendLine(notes)
                        }
                        if (markers.isNotEmpty()) {
                            appendLine("时间标记：")
                            markers.forEach { appendLine(it.positionMs.toString() + "ms " + it.label) }
                        }
                    }
                    zip.putNextEntry(ZipEntry(base + ".txt"))
                    zip.write(content.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
        }
    }

    fun share(context: Context, file: File, title: String): Intent {
        val source = checkedFile(context, file)
        val name = displayName(source, title)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", source, name)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType(source)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun openShareSheet(context: Context, file: File, title: String) {
        try {
            context.startActivity(Intent.createChooser(share(context, file, title), "分享录音"))
        } catch (e: Exception) {
            Toast.makeText(context, "分享失败：${e.localizedMessage ?: "无法打开分享面板"}", Toast.LENGTH_LONG).show()
        }
    }
}
