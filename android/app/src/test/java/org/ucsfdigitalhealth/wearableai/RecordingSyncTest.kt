package org.ucsfdigitalhealth.wearableai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingSyncTest {
    @Test fun recordingThatAppearsAfterStoppingIsDownloaded() = runBlocking {
        var calls = 0
        var pauses = 0
        val pending = waitForPendingRecordings(true, listPending = {
            calls++
            if (calls >= 3) listOf("new recording") else emptyList()
        }, pause = { pauses++ })

        assertEquals(listOf("new recording"), pending)
        assertEquals(3, calls)
        assertEquals(2, pauses)
    }

    @Test fun retriesAreBoundedWhenSensorHasNoNewFiles() = runBlocking {
        var calls = 0
        var pauses = 0
        val pending = waitForPendingRecordings(true, listPending = {
            calls++
            emptyList<String>()
        }, pause = { pauses++ })

        assertEquals(emptyList<String>(), pending)
        assertEquals(6, calls)
        assertEquals(5, pauses)
    }

    @Test fun noWaitingWhenThereWasNoRecentStopOrFilesAreAlreadyReady() = runBlocking {
        var calls = 0
        var pauses = 0
        val empty = waitForPendingRecordings(false, listPending = {
            calls++
            emptyList<String>()
        }, pause = { pauses++ })
        val ready = waitForPendingRecordings(true, listPending = {
            calls++
            listOf("recording")
        }, pause = { pauses++ })

        assertEquals(emptyList<String>(), empty)
        assertEquals(listOf("recording"), ready)
        assertEquals(2, calls)
        assertEquals(0, pauses)
    }
}
