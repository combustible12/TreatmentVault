package com.menter.treatmentvault.ui.screens

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal val LocalRecordingExport = staticCompositionLocalOf<(File, String) -> Unit> {
    { _, _ -> error("录音导出入口未初始化") }
}

// The system picker can outlive a list item, a note dialog or an activity recreation.
@Composable
internal fun RecordingExportPicker(content: @Composable () -> Unit) {
    val model: RecordingExportModel = viewModel()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.finish(result.data?.data.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    CompositionLocalProvider(LocalRecordingExport provides { file, title ->
        model.choose(file, title) { picker.launch(it) }
    }, content = content)
}

internal class RecordingExportModel(
    application: Application,
    private val state: SavedStateHandle,
) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()
    private val pendingKey = "exportRecordingFile"

    fun choose(file: File, title: String, launchPicker: (Intent) -> Unit) {
        if (state.get<String>(pendingKey) != null) return
        try {
            val intent = AudioExport.createDocument(context, file, title)
            state[pendingKey] = file.name
            launchPicker(intent)
        } catch (e: Exception) {
            state.remove<String>(pendingKey)
            showMessage("导出失败：${e.localizedMessage ?: "无法选择保存位置"}")
        }
    }

    fun finish(destination: Uri?) {
        val name = state.remove<String>(pendingKey) ?: return
        if (destination == null) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AudioExport.copyToDocument(context, attachmentFile(context, name), destination)
                }
                showMessage("录音已导出")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage("导出失败：${e.localizedMessage ?: "无法写入所选位置"}")
            }
        }
    }

    private fun showMessage(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
