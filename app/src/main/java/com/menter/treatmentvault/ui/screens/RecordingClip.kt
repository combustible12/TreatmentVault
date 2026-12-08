package com.menter.treatmentvault.ui.screens

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.room.withTransaction
import com.menter.treatmentvault.data.AppDatabase
import com.menter.treatmentvault.data.AttachmentEntity
import com.menter.treatmentvault.data.CustomEntryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class ClipRange(val start: Long, val end: Long) {
    init { require(start >= 0 && end > start) }

    fun markers(original: List<AudioTimeMarker>) = original
        .filter { it.positionMs in start until end }
        .map { it.copy(positionMs = it.positionMs - start) }

    fun title(name: String) = name.ifBlank { "录音" } + " · 片段 " +
        clipTime(start).replace(':', '-') + " 至 " + clipTime(end).replace(':', '-')

    fun item(source: File): MediaItem = MediaItem.Builder()
        .setUri(Uri.fromFile(source))
        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(start).setEndPositionMs(end).build())
        .build()
}

internal fun clipTime(ms: Long) =
    String.format(Locale.ROOT, "%02d:%02d.%d", ms / 60000, ms / 1000 % 60, ms / 100 % 10)

// Publish only a complete, readable file. The original is always opened for reading.
@androidx.annotation.OptIn(UnstableApi::class)
internal suspend fun renderClip(context: Context, source: File, range: ClipRange, output: File) {
    AudioExport.checkedFile(context, source)
    require(!output.exists())
    val temp = File.createTempFile("clip-", ".m4a", context.cacheDir)
    try {
        withContext(Dispatchers.Main.immediate) {
            val item = EditedMediaItem.Builder(range.item(source)).setRemoveVideo(true).build()
            val builder = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC)
            var transformer: Transformer? = null
            try {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val listener = object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            continuation.resume(Unit)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            continuation.resumeWithException(IllegalStateException("无法裁剪此音频，请检查格式和剩余空间", exportException))
                        }
                    }
                    transformer = builder.addListener(listener).build()
                    transformer!!.start(item, temp.absolutePath)
                }
            } finally {
                transformer?.cancel()
            }
        }
        withContext(Dispatchers.IO) {
            check(temp.length() > 0 && audioFileDurationMs(temp) > 0) { "片段为空，请重新选择范围" }
            check(temp.renameTo(output)) { "无法保存片段，请检查剩余空间" }
        }
    } finally {
        temp.delete()
    }
}

internal suspend fun saveFloatingClip(db: AppDatabase, id: Long, source: String, output: String, range: ClipRange) {
    db.withTransaction {
        val dao = db.dao()
        // A picker result may be delivered across an activity recreation.
        if (dao.hasClipAttachment(output)) return@withTransaction
        val entry = requireNotNull(dao.customEntryById(id)) { "找不到原录音" }
        require(entry.categoryId == "floating_audio" && source in richBodyAudioNames(entry.content))
        val content = contentWithAudioMarkers("[[audio:$output]]", range.markers(audioMarkersFromContent(entry.content)))
        val clipId = dao.saveCustomEntry(CustomEntryEntity(
            categoryId = entry.categoryId, date = entry.date, title = range.title(entry.title), content = content,
        ))
        dao.saveAttachment(AttachmentEntity(ownerType = "note", ownerId = clipId, fileName = output))
    }
}
