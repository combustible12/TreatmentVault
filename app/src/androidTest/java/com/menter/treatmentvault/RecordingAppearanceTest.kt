package com.menter.treatmentvault

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.setContent
import androidx.core.content.FileProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.menter.treatmentvault.data.CustomEntryEntity
import com.menter.treatmentvault.ui.screens.FloatingRecorderService
import com.menter.treatmentvault.ui.screens.NoteEditorScreen
import com.menter.treatmentvault.ui.screens.RecordingClipDialog
import com.menter.treatmentvault.ui.screens.RecordingExportPicker
import com.menter.treatmentvault.ui.screens.attachmentFile
import com.menter.treatmentvault.ui.screens.audioFileDurationMs
import com.menter.treatmentvault.ui.screens.richBodyAudioNames
import com.menter.treatmentvault.ui.screens.audioMarkersFromContent
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Runs the real app/theme, with synthetic recordings confined to this test device. */
@OptIn(ExperimentalTestApi::class)
class RecordingAppearanceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val app get() = rule.activity.application as TreatmentVaultApplication
    private val entryIds = mutableListOf<Long>()
    private val audioFiles = mutableListOf<File>()
    private val sliderMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private val listMatcher = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)

    @Test fun listenMarkDragAndPreviewOnTheOriginalTimeline() {
        seedRecordings()
        // The separate dual-save test covers both navigation paths. Exercise
        // playback independently of the asynchronous database list here.
        val open = androidx.compose.runtime.mutableStateOf(true)
        rule.runOnUiThread {
            rule.activity.setContent {
                if (open.value) RecordingClipDialog(audioFiles.first(), "录音播放测试",
                    saveInVault = { _, _ -> error("Marking a range must not save it") },
                    close = { open.value = false })
            }
        }
        val pointer = rule.onNodeWithContentDescription("播放位置", useUnmergedTree = true)
        val endpoints = rule.onAllNodes(sliderMatcher and hasAnyAncestor(isDialog()) and
            !hasContentDescription("播放位置"), useUnmergedTree = true)
        fun position() = pointer.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        fun edge(index: Int) = endpoints[index].fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        fun click(label: String) = rule.onNodeWithText(label).performScrollTo().performClick()
        fun seek(ms: Float) = pointer.performSemanticsAction(SemanticsActions.SetProgress) { it(ms) }
        try {
            rule.waitUntil(15_000) { endpoints.fetchSemanticsNodes().size == 2 }
            pointer.performTouchInput {
                swipe(Offset(width * 0.05f, centerY), Offset(width * 0.3f, centerY), durationMillis = 400)
            }
            assertTrue(position() in 95_000f..185_000f)
            assertEquals(0f, edge(0), 1f)
            assertEquals(516_000f, edge(1), 1f)
            seek(33_600f)
            click("播放原录音")
            rule.waitUntil(10_000) { position() > 33_850f }
            click("设为起点")
            val start = edge(0)
            assertTrue(start > 33_600f)
            rule.waitUntil(8_000) { position() > start + 250f }
            // Seek while playing. Neither the original playback nor the first mark should be lost.
            seek(60_000f)
            rule.waitUntil(8_000) { position() > 60_200f }
            click("设为终点")
            val end = edge(1)
            assertTrue(end > 60_000f)
            click("暂停原录音")
            assertEquals(start, edge(0), 1f)
            saveScreenshot("10-live-clip-marks")
            click("试听片段")
            rule.waitUntil(10_000) { position() > start + 100f && position() < end - 1000f }
            click("暂停试听")
            val paused = position()
            assertTrue(paused in start..end)
            click("试听片段")
            rule.waitUntil(8_000) { position() > paused + 100f }
            seek(end - 800f)
            rule.waitUntil(10_000) { rule.onAllNodesWithText("试听片段").fetchSemanticsNodes().size == 1 }
            assertEquals(end, position(), 1f)
            assertEquals(start, edge(0), 1f)
            assertEquals(end, edge(1), 1f)
            saveScreenshot("11-clip-preview-end")
            click("关闭")
            rule.onNodeWithText("裁剪录音").assertDoesNotExist()
            assertEquals(3, runBlocking { app.database.dao().allCustomEntries().count { it.categoryId == "floating_audio" } })
        } catch (failure: Throwable) {
            saveScreenshot("failure-playhead")
            throw failure
        }
    }

    @Test fun trimFromBothScreensPreservesOriginalsAndWritesMatchingCopies() {
        seedRecordings()
        val original = readFirstRecording()
        val originalBytes = audioFiles.first().readBytes()
        val destination = attachmentFile(app, "test-clip-result.m4a")
        audioFiles += destination
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", destination)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var request = 0
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                request++
                return when (request) {
                    1 -> Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                    2 -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.parse("content://invalid.test/fail")))
                    else -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                }
            }
        }
        fun select(start: Float, end: Float) {
            val handles = rule.onAllNodes(sliderMatcher and hasAnyAncestor(isDialog()) and !hasContentDescription("播放位置"), useUnmergedTree = true)
            rule.waitUntil(15_000) { handles.fetchSemanticsNodes().size == 2 }
            handles[0].performSemanticsAction(SemanticsActions.SetProgress) { it(start) }
            handles[1].performSemanticsAction(SemanticsActions.SetProgress) { it(end) }
        }
        fun save() = rule.onNodeWithText("另存片段").performScrollTo().performClick()
        fun waitForText(text: String) = rule.waitUntil(45_000) {
            rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        instrumentation.addMonitor(monitor)
        try {
            openRecordings()
            rule.onNode(listMatcher).performScrollToIndex(3)
            rule.onNodeWithText("2026-11-13 09:42", substring = true).performTouchInput { swipeLeft() }
            rule.onNodeWithContentDescription("裁剪录音").performClick()
            select(85_000f, 88_000f)
            rule.onNodeWithText("片段时长  00:03.0").assertExists()
            save()
            rule.waitForIdle()
            assertEquals(3, runBlocking { app.database.dao().allCustomEntries().count { it.categoryId == "floating_audio" } })
            save()
            waitForText("资料库已保存。手机文件写入失败，请重新选择位置。")
            rule.onNodeWithText("重试存到手机").assertIsEnabled().performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals("Retry should launch a fresh destination picker", 3, request)
            rule.waitUntil(15_000) { rule.onAllNodesWithText("裁剪录音").fetchSemanticsNodes().isEmpty() }
            val rows = runBlocking { app.database.dao().allCustomEntries() }.filter { it.categoryId == "floating_audio" }
            val clip = rows.single { it.id !in entryIds }
            entryIds += clip.id
            val copy = attachmentFile(app, richBodyAudioNames(clip.content).single())
            audioFiles += copy
            assertEquals(original, rows.single { it.id == original.id })
            assertArrayEquals(originalBytes, audioFiles.first().readBytes())
            assertEquals(listOf(1000L), audioMarkersFromContent(clip.content).map { it.positionMs })
            assertTrue(audioFileDurationMs(copy) in 2650L..3350L)
            assertArrayEquals(copy.readBytes(), destination.readBytes())

            // Re-trim the AAC output from the second block of a note.
            val noteId = runBlocking {
                app.database.dao().saveCustomEntry(CustomEntryEntity(categoryId = "inbox", title = "两段录音",
                    content = "[[audio:${audioFiles[1].name}]]\n\n[[audio:${copy.name}]]"))
            }
            entryIds += noteId
            rule.runOnUiThread {
                rule.activity.setContent { RecordingExportPicker { NoteEditorScreen(noteId, null, back = {}) } }
            }
            rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("裁剪录音").fetchSemanticsNodes().size == 2 }
            rule.onAllNodesWithContentDescription("裁剪录音")[1].performScrollTo().performClick()
            select(500f, 2000f)
            rule.onNodeWithText("试听片段").performScrollTo().performClick()
            waitForText("暂停试听")
            waitForText("试听片段")
            save()
            rule.waitUntil(45_000) { rule.onAllNodesWithText("裁剪录音").fetchSemanticsNodes().isEmpty() }
            val note = runBlocking { app.database.dao().customEntryById(noteId) }!!
            val names = richBodyAudioNames(note.content)
            assertEquals(listOf(audioFiles[1].name, copy.name), names.dropLast(1))
            val second = attachmentFile(app, names.last())
            audioFiles += second
            assertTrue(audioFileDurationMs(second) in 1150L..1850L)
            assertArrayEquals(second.readBytes(), destination.readBytes())
            assertTrue(runBlocking { app.database.dao().attachmentsForOwner("note", noteId) }.any { it.fileName == second.name })
        } catch (failure: Throwable) {
            android.util.Log.e("RecordingUITest", "Picker requests=$request, destination bytes=${destination.length()}")
            rule.onAllNodes(isRoot(), useUnmergedTree = true).printToLog("RecordingUITest")
            saveScreenshot("failure-clip")
            throw failure
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun exportAndShareUseTheSelectedRecordingFromBothScreens() {
        seedRecordings()
        val destination = attachmentFile(app, "test-export-result.wav")
        audioFiles += destination
        val destinationUri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", destination)
        val requests = LinkedBlockingQueue<Intent>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action !in setOf(Intent.ACTION_CHOOSER, Intent.ACTION_CREATE_DOCUMENT)) return null
                requests.add(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(destinationUri))
            }
        }
        fun checkExport(file: File, name: String) {
            val intent = requireNotNull(requests.poll(5, TimeUnit.SECONDS))
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
            assertEquals(name, intent.getStringExtra(Intent.EXTRA_TITLE))
            rule.waitUntil(10_000) { destination.length() == file.length() }
            assertArrayEquals(file.readBytes(), destination.readBytes())
        }
        fun checkShare(file: File, name: String) {
            val chooser = requireNotNull(requests.poll(5, TimeUnit.SECONDS))
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            val uri = requireNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertTrue(send.type.orEmpty().startsWith("audio/"))
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,
                send.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            assertEquals(uri, send.clipData?.getItemAt(0)?.uri)
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                assertEquals(name, it.getString(0))
            }
            app.contentResolver.openInputStream(uri)!!.use { assertArrayEquals(file.readBytes(), it.readBytes()) }
        }
        instrumentation.addMonitor(monitor)
        try {
            openRecordings()
            rule.onNode(listMatcher).performScrollToIndex(3)
            val rowDate = rule.onNodeWithText("2026-11-13 09:42", substring = true)
            rowDate.performTouchInput { swipeLeft() }
            rule.onNodeWithContentDescription("导出录音").performClick()
            checkExport(audioFiles[0], "医生沟通.wav")
            rowDate.performTouchInput { swipeLeft() }
            rule.onNodeWithContentDescription("分享录音").performClick()
            checkShare(audioFiles[0], "医生沟通.wav")

            val noteId = runBlocking {
                app.database.dao().saveCustomEntry(CustomEntryEntity(
                    categoryId = "inbox", title = "含两段录音的笔记",
                    content = "[[audio:${audioFiles[0].name}]]\n\n[[audio:${audioFiles[1].name}]]",
                ))
            }
            entryIds += noteId
            rule.runOnUiThread {
                rule.activity.setContent { RecordingExportPicker { NoteEditorScreen(noteId, null, back = {}) } }
            }
            rule.waitUntil(10_000) {
                rule.onAllNodesWithContentDescription("分享录音").fetchSemanticsNodes().size == 2
            }
            rule.onAllNodesWithContentDescription("导出录音")[1].performScrollTo().performClick()
            checkExport(audioFiles[1], "笔记录音 2.wav")
            rule.onAllNodesWithContentDescription("分享录音")[1].performScrollTo().performClick()
            checkShare(audioFiles[1], "笔记录音 2.wav")
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun recordingControlsMatchPreviewAndKeepPlaybackBehavior() {
        seedRecordings()
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("悬浮录音").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("悬浮录音").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(listMatcher).fetchSemanticsNodes().isNotEmpty() }
        // Keep the existing settings/search above the viewport, just as in the supplied screenshot.
        rule.onNode(listMatcher).performScrollToIndex(2)
        rule.waitUntil(10_000) { rule.onAllNodes(sliderMatcher).fetchSemanticsNodes().size == 3 }
        rule.waitUntil(10_000) {
            firstSlider().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].range.endInclusive > 500_000f
        }
        rule.onAllNodes(sliderMatcher).assertCountEquals(3)
        rule.onNodeWithText("添加标记").assertDoesNotExist()
        saveScreenshot("01-collapsed")

        // Dragging an idle recording changes its seek position, without playback or expansion.
        firstSlider().performTouchInput {
            swipe(Offset(width * 0.05f, centerY), Offset(width * 0.4f, centerY), durationMillis = 500)
        }
        rule.waitForIdle()
        rule.onNodeWithText("添加标记").assertDoesNotExist()
        rule.onAllNodesWithContentDescription("暂停").assertCountEquals(0)
        val position = firstSlider().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        assertTrue("Dragging must update the recording position", position in 100_000f..300_000f)
        assertThinTrackAndRoundThumb()
        saveScreenshot("02-collapsed-seek")

        rule.onAllNodesWithContentDescription("播放")[0].performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("暂停").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("添加标记").assertIsDisplayed()
        rule.onNodeWithText("用药说明").assertIsDisplayed()
        rule.onNodeWithText("复查时间").assertIsDisplayed()
        rule.onNodeWithContentDescription("收起详情和标记").assertIsDisplayed()
        saveScreenshot("03-expanded-playing")

        rule.onNodeWithContentDescription("收起详情和标记").performClick()
        rule.onNodeWithText("添加标记").assertDoesNotExist()
        rule.onNodeWithContentDescription("暂停").assertIsDisplayed()
        val before = firstSlider().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        rule.waitUntil(5_000) {
            firstSlider().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current > before + 300f
        }
        saveScreenshot("04-collapsed-playing")

        rule.onNodeWithContentDescription("暂停").performClick()
        rule.onNodeWithText("添加标记").assertDoesNotExist()
        rule.onAllNodesWithContentDescription("暂停").assertCountEquals(0)
        saveScreenshot("05-collapsed-paused")

        rule.onAllNodesWithContentDescription("播放")[0].performClick()
        rule.onNodeWithText("添加标记").assertIsDisplayed()
        rule.onNodeWithContentDescription("暂停").performClick()
        rule.onNodeWithText("添加标记").assertIsDisplayed()
        saveScreenshot("06-expanded-paused")
    }

    @Test fun namesEditInPlaceAfterOneTapAndPersistAcrossLayouts() {
        seedRecordings()
        openRecordings()
        rule.onNode(listMatcher).performScrollToIndex(3)
        val initial = readFirstRecording()

        // The displayed name is already the editor: one click must focus it directly.
        val originalTitle = rule.onNode(editableName("医生沟通"))
        originalTitle.performClick()
        originalTitle.assertIsFocused()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        originalTitle.performTextReplacement("医生沟通·已改名")
        val renamedTitle = rule.onNode(editableName("医生沟通·已改名"))
        renamedTitle.assertIsFocused()
        waitForFirstRecording { it.title == "医生沟通·已改名" }
        saveScreenshot("07-title-inline-edit")
        device.pressBack()
        rule.waitForIdle()

        rule.onAllNodesWithContentDescription("播放")[0].performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("暂停").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("暂停").performClick()
        rule.onNode(listMatcher).performScrollToIndex(3)
        val originalMarker = rule.onNode(editableName("用药说明"))
        originalMarker.performClick()
        originalMarker.assertIsFocused()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        originalMarker.performTextReplacement("用药说明·更新")
        val editedMarker = rule.onNode(editableName("用药说明·更新"))
        editedMarker.assertIsFocused()
        // A second edit while focused catches label-based keys that recreate the field.
        editedMarker.performTextReplacement("用药说明·更新完成")
        rule.onNode(editableName("用药说明·更新完成")).assertIsFocused()

        // Switch focus and update the title before waiting for marker persistence.
        // Saving either field must never overwrite the other field from a stale entry snapshot.
        renamedTitle.performClick()
        renamedTitle.assertIsFocused()
        renamedTitle.performTextReplacement("医生沟通·最终")
        waitForFirstRecording {
            it.title == "医生沟通·最终" && audioMarkersFromContent(it.content).first().label == "用药说明·更新完成"
        }
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        val saved = readFirstRecording()
        assertEquals(initial.date, saved.date)
        assertEquals(initial.tags, saved.tags)
        assertEquals(initial.createdAt, saved.createdAt)
        assertTrue("Renaming must preserve the recording attachment", saved.content.contains("[[audio:${audioFiles.first().name}]]"))
        assertEquals("复查时间", audioMarkersFromContent(saved.content)[1].label)
        saveScreenshot("08-marker-and-title-saved")
        device.pressBack()
        rule.onNodeWithContentDescription("返回").performClick()

        // Reopen from the actual home screen, then repeat one-tap editing in the grid.
        openRecordings()
        rule.onNode(listMatcher).performScrollToIndex(2)
        rule.waitUntil(10_000) { rule.onNode(editableName("医生沟通·最终")).isDisplayed() }
        rule.onNode(editableName("医生沟通·最终")).assertIsDisplayed()
        rule.onNodeWithContentDescription("宫格显示").performClick()
        rule.waitForIdle()
        val gridTitle = rule.onNode(editableName("医生沟通·最终"))
        gridTitle.performClick()
        gridTitle.assertIsFocused()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        gridTitle.performTextReplacement("宫格改名")
        waitForFirstRecording { it.title == "宫格改名" }
        device.pressBack()
        rule.onAllNodesWithContentDescription("播放")[0].performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("暂停").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("暂停").performClick()
        rule.onNode(listMatcher).performScrollToIndex(3)
        val gridMarker = rule.onNode(editableName("用药说明·更新完成"))
        gridMarker.performClick()
        gridMarker.assertIsFocused()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        gridMarker.performTextReplacement("宫格标记")
        waitForFirstRecording { it.title == "宫格改名" && audioMarkersFromContent(it.content).first().label == "宫格标记" }
        saveScreenshot("09-grid-inline-edit")
        device.pressBack()
        rule.onNodeWithContentDescription("返回").performClick()
        openRecordings()
        rule.onNode(listMatcher).performScrollToIndex(3)
        rule.onNode(editableName("宫格改名")).assertIsDisplayed()
        rule.onAllNodesWithContentDescription("播放")[0].performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(editableName("宫格标记")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(editableName("宫格标记")).assertIsDisplayed()
        assertEquals("宫格改名", readFirstRecording().title)
    }

    private fun editableName(value: String) = hasSetTextAction() and hasText(value)

    private fun openRecordings() {
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("悬浮录音").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("悬浮录音").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(listMatcher).fetchSemanticsNodes().isNotEmpty() }
        // The list exists before Room delivers the recordings. Wait for the
        // seeded rows before scrolling to a position or checking visibility.
        rule.onNode(listMatcher).performScrollToIndex(2)
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("悬浮录音记录 · 3").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun readFirstRecording(): CustomEntryEntity = runBlocking {
        requireNotNull(app.database.dao().customEntryById(entryIds.first()))
    }

    private fun waitForFirstRecording(predicate: (CustomEntryEntity) -> Boolean) {
        try {
            rule.waitUntil(10_000) { predicate(readFirstRecording()) }
        } catch (error: Throwable) {
            val rows = runBlocking { app.database.dao().allCustomEntries() }
            android.util.Log.e("RecordingUITest", "Saved recording names: " + rows.map { "${it.id}:${it.title}:${audioMarkersFromContent(it.content)}" })
            rule.onRoot(useUnmergedTree = true).printToLog("RecordingUITest")
            saveScreenshot("failure-inline-save")
            throw error
        }
    }

    private fun firstSlider() = rule.onAllNodes(sliderMatcher)[0]

    private fun saveScreenshot(name: String) {
        rule.waitForIdle()
        device.executeShellCommand("mkdir -p /sdcard/Download/recording-appearance")
        device.executeShellCommand("screencap -p /sdcard/Download/recording-appearance/$name.png")
    }

    private fun assertThinTrackAndRoundThumb() {
        val bitmap = firstSlider().captureToImage().asAndroidBitmap()
        val density = rule.activity.resources.displayMetrics.density
        fun inkHeight(x: Int, shade: Int): Int = (0 until bitmap.height).count { y ->
            val pixel = bitmap.getPixel(x, y)
            abs(Color.red(pixel) - shade) <= 8 && abs(Color.green(pixel) - shade) <= 8 && abs(Color.blue(pixel) - shade) <= 8
        }
        val active = inkHeight((bitmap.width * 0.2f).toInt(), 138)
        val inactive = inkHeight((bitmap.width * 0.75f).toInt(), 212)
        assertTrue("Played track must be a visible thin line, actual=$active px", active in (2f * density).toInt()..(6f * density).toInt())
        assertTrue("Unplayed track must remain visible, actual=$inactive px", inactive in (2f * density).toInt()..(6f * density).toInt())
        val darkHeights = (0 until bitmap.width).map { inkHeight(it, 138) }
        val thumbHeight = darkHeights.maxOrNull() ?: 0
        val widePart = darkHeights.count { it > 6f * density }
        assertTrue("Thumb must be a small circle rather than a tall bar, actual=$thumbHeight px", thumbHeight in (8f * density).toInt()..(12f * density).toInt())
        assertTrue("Thumb must have visible round width, actual=$widePart px", widePart >= 6f * density && widePart <= 12f * density)
        val thumbX = darkHeights.indices.maxBy { darkHeights[it] }
        fun inkCenter(x: Int, shade: Int): Float {
            val ys = (0 until bitmap.height).filter { y ->
                val pixel = bitmap.getPixel(x, y)
                abs(Color.red(pixel) - shade) <= 8 && abs(Color.green(pixel) - shade) <= 8 && abs(Color.blue(pixel) - shade) <= 8
            }
            return (ys.first() + ys.last()) / 2f
        }
        assertTrue(
            "Circular thumb must be centered on the track",
            abs(inkCenter(thumbX, 138) - inkCenter((bitmap.width * 0.75f).toInt(), 212)) <= 1f,
        )
    }

    private fun seedRecordings() {
        app.getSharedPreferences(FloatingRecorderService.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("audio_grid_mode", false)
            .putBoolean(FloatingRecorderService.PREF_ENABLED, false)
            .commit()
        val titles = listOf("医生沟通", "病房记录", "复查安排")
        val durations = listOf(516, 204, 728)
        val dates = listOf("2026-11-13 09:42:00", "2026-11-12 18:10:00", "2026-11-11 14:30:00")
        titles.forEachIndexed { index, title ->
            val file = attachmentFile(app, "recording-appearance-$index.wav")
            writeSilentWave(file, durations[index])
            audioFiles += file
            val markers = if (index == 1) "" else "\n[[audiomark:86000:用药说明]]\n[[audiomark:342000:复查时间]]"
            entryIds += runBlocking {
                app.database.dao().saveCustomEntry(
                    CustomEntryEntity(
                        categoryId = "floating_audio", title = title, date = dates[index],
                        content = "[[audio:${file.name}]]$markers", createdAt = (3 - index).toLong(),
                    ),
                )
            }
        }
    }

    private fun writeSilentWave(file: File, seconds: Int) {
        val rate = 8_000
        val dataSize = seconds * rate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(dataSize + 36).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1.toShort()).putShort(1.toShort()).putInt(rate)
            .putInt(rate * 2).putShort(2.toShort()).putShort(16.toShort())
            .put("data".toByteArray()).putInt(dataSize).array()
        file.outputStream().buffered().use { out ->
            out.write(header)
            val zeros = ByteArray(8_192)
            var remaining = dataSize
            while (remaining > 0) {
                val count = minOf(remaining, zeros.size)
                out.write(zeros, 0, count)
                remaining -= count
            }
        }
    }

    @After fun removeFixtures() {
        runBlocking { entryIds.forEach { app.database.dao().clearAttachmentsForOwner("note", it); app.database.dao().deleteCustomEntryById(it) } }
        audioFiles.forEach(File::delete)
    }
}
