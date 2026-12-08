package com.menter.treatmentvault.ui.screens

import android.net.Uri
import android.widget.NumberPicker
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
internal fun RecordingClipDialog(
    source: File,
    title: String,
    saveInVault: suspend (String, ClipRange) -> Unit,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val duration by produceState<Long?>(null, source) {
        value = withContext(Dispatchers.IO) { audioFileDurationMs(source) }
    }
    var start by rememberSaveable { mutableLongStateOf(0L) }
    var end by rememberSaveable { mutableLongStateOf(-1L) }
    val total = duration ?: 0L
    val range = if (total > 0) ClipRange(start, end.takeIf { it > start } ?: total) else null
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var destination by rememberSaveable { mutableStateOf<String?>(null) }
    val outputName = rememberSaveable { "${UUID.randomUUID()}.m4a" }
    val output = attachmentFile(context, outputName)
    var rendered by rememberSaveable { mutableStateOf(false) }
    var attached by rememberSaveable { mutableStateOf(false) }
    val busy = destination != null
    val locked = busy || rendered
    val saveLatest by rememberUpdatedState(saveInVault)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mp4")) { uri ->
        if (uri != null) {
            message = null
            destination = uri.toString()
        }
    }

    // A cancelled picker changes nothing. On retry, reuse the same attachment and
    // only repeat the unfinished steps, including after an activity recreation.
    LaunchedEffect(destination, duration) {
        val uri = destination?.let(Uri::parse) ?: return@LaunchedEffect
        if (duration == null) return@LaunchedEffect
        // Keep editor state and notifications on Android's main looper even
        // when the composition uses a different coroutine dispatcher.
        withContext(Dispatchers.Main.immediate) {
            try {
                val selection = requireNotNull(range) { "无法读取原录音" }
                if (!rendered) {
                    if (!output.exists()) renderClip(context, source, selection, output)
                    rendered = true
                }
                if (!attached) {
                    saveLatest(outputName, selection)
                    attached = true
                }
                withContext(Dispatchers.IO) { AudioExport.copyToDocument(context, output, uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("RecordingClip", "Save failed, vaultSaved=$attached, ${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull()}")
                message = if (attached) "资料库已保存。手机文件写入失败，请重新选择位置。"
                    else "未完成保存。${e.localizedMessage ?: "请重试"}"
                destination = null
                return@withContext
            }
            destination = null
            close()
            Toast.makeText(context.applicationContext, "片段已保存到资料库和所选位置", Toast.LENGTH_SHORT).show()
        }
    }

    val cursor = rememberSaveable(source.absolutePath) { mutableLongStateOf(0L) }
    val playback = remember(source) { ClipPlayback(context, source, cursor) { message = "无法播放此音频" } }
    DisposableEffect(playback) { onDispose { playback.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { playback.pause() }
    LaunchedEffect(playback, playback.playing, total) {
        withContext(Dispatchers.Main.immediate) {
            while (playback.playing) {
                playback.tick(total)
                delay(40)
            }
        }
    }
    fun change(next: ClipRange) {
        playback.selectionChanged(next)
        message = null
        start = next.start
        end = next.end
    }

    Dialog(onDismissRequest = { if (!busy) close() }) {
        Surface(shape = RoundedCornerShape(16.dp), color = Color(0xFFF5F5F5), contentColor = Color.DarkGray) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("裁剪录音", style = MaterialTheme.typography.titleMedium)
                Text(title.ifBlank { "录音" })
                if (range == null) {
                    Text(if (duration == null) "正在读取录音…" else "无法读取录音，请检查原文件")
                } else {
                    Text("${clipTime(playback.position.coerceIn(0L, total))} / ${clipTime(total)}",
                        modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    ClipTimeline(total, range, playback, !busy, !locked, ::change)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlatButton({ playback.toggleOriginal(total) }, Modifier.weight(1f), enabled = !busy,
                            contentPadding = PaddingValues(8.dp)) {
                            Text(if (playback.playing && !playback.previewing) "暂停原录音" else "播放原录音")
                        }
                        FlatButton({ playback.togglePreview(range) }, Modifier.weight(1f), enabled = !busy,
                            contentPadding = PaddingValues(8.dp)) {
                            Text(if (playback.playing && playback.previewing) "暂停试听" else "试听片段")
                        }
                    }
                    ClipEndpoints(total, range, !locked, ::change) { first ->
                        val here = playback.current().coerceIn(0L, total)
                        when {
                            first && here >= range.end -> message = "起点须早于终点，请先调整终点"
                            !first && here <= range.start -> message = "终点须晚于起点，请先调整起点"
                            first -> change(ClipRange(here, range.end))
                            else -> change(ClipRange(range.start, here))
                        }
                    }
                    Text("片段时长  ${clipTime(range.end - range.start)}")
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color.Gray)
                        Text(if (attached) "正在写入手机文件…" else if (rendered) "正在保存到资料库…" else "正在裁剪…")
                    } else if (!attached) {
                        Text("另存到资料库和所选位置，保留原录音。", style = MaterialTheme.typography.bodySmall)
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlatButton(close, Modifier.weight(1f), enabled = !busy) { Text("关闭") }
                    FlatButton(onClick = {
                        playback.pause()
                        if (range != null) try {
                            picker.launch(AudioExport.displayName(output, range.title(title)))
                        } catch (_: Exception) {
                            message = "无法打开文件保存位置"
                        }
                    }, modifier = Modifier.weight(1f), enabled = range != null && !busy,
                        contentPadding = PaddingValues(8.dp)) {
                        Text(when {
                            busy -> "保存中"
                            attached -> "重试存到手机"
                            else -> "另存片段"
                        }, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipEndpoints(
    total: Long, range: ClipRange, enabled: Boolean,
    change: (ClipRange) -> Unit, mark: (Boolean) -> Unit,
) {
    var editingStart by rememberSaveable { mutableStateOf<Boolean?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(true, false).forEach { first ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                FlatButton({ mark(first) }, Modifier.fillMaxWidth(), enabled = enabled,
                    contentPadding = PaddingValues(8.dp)) {
                    Text(if (first) "设为起点" else "设为终点")
                }
                TextButton(onClick = { editingStart = first }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.DarkGray)) {
                    Text(clipTime(if (first) range.start else range.end))
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Rounded.Edit, if (first) "微调起点" else "微调终点", Modifier.size(15.dp))
                }
            }
        }
    }
    editingStart?.let { first ->
        val initial = if (first) range.start else range.end
        var time by rememberSaveable { mutableLongStateOf(initial / 100 * 100) }
        Dialog(onDismissRequest = { editingStart = null }) {
            Surface(shape = RoundedCornerShape(16.dp), color = Color(0xFFF5F5F5), contentColor = Color.DarkGray) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text(if (first) "开始时间" else "结束时间")
                    Row {
                        listOf(60000L, 1000L, 100L).forEachIndexed { index, unit ->
                            val max = listOf((total / 60000).toInt(), 59, 9)[index]
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(listOf("分", "秒", "0.1 秒")[index])
                                AndroidView(factory = { ctx ->
                                    NumberPicker(ctx).apply {
                                        maxValue = max
                                        wrapSelectorWheel = false
                                        descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
                                        value = ((time / unit) % (max + 1)).toInt()
                                        setOnValueChangedListener { _, old, new -> time += (new - old) * unit }
                                    }
                                })
                            }
                        }
                    }
                    val valid = if (first) time < range.end else time > range.start && time <= total
                    if (!valid) Text("开始须早于结束，且不能超过录音时长")
                    FlatButton(onClick = {
                        change(if (first) ClipRange(time, range.end) else ClipRange(range.start, time))
                        editingStart = null
                    }, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text("确定") }
                }
            }
        }
    }
}
