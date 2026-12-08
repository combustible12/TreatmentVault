package com.menter.treatmentvault.ui.screens

import org.junit.Assert.*
import org.junit.Test

class RecordingClipTest {
    @Test fun markersKeepDuplicatesAndShiftToClipTimeWithoutChangingOriginal() {
        val original = listOf(999L, 1000L, 1000L, 2499L, 2500L).mapIndexed { i, ms -> AudioTimeMarker(ms, "标记 $i") }
        val clip = ClipRange(1000, 2500).markers(original)
        assertEquals(listOf(0L, 0L, 1499L), clip.map { it.positionMs })
        assertEquals(listOf("标记 1", "标记 2", "标记 3"), clip.map { it.label })
        assertEquals(1000L, original[1].positionMs)
        assertEquals(clip, audioMarkersFromContent(contentWithAudioMarkers("[[audio:clip.m4a]]", clip)))
    }

    @Test fun disallowsEmptyAndReversedClips() {
        for ((a, b) in listOf(-1L to 5L, 0L to 0L, 3L to 2L)) {
            assertThrows(IllegalArgumentException::class.java) { ClipRange(a, b) }
        }
    }

    @Test fun longRecordingTimesDoNotWrapAfterOneHour() {
        assertEquals("121:03.4", clipTime(7_263_400))
        assertTrue(ClipRange(0, 7_263_400).title("沟通").contains("121-03.4"))
    }
}
