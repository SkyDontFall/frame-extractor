package com.tailgunnerx.frameextractor

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FrameDecodeLoopTest {
    private val shown = mutableListOf<FrameRequest>()

    private fun preview(us: Long) = FrameRequest(us, fullResolution = false)

    @Test fun newestRequestDuringADecodeIsShownLast() = runTest {
        val loop = FrameDecodeLoop(decode = { delay(100); it }, publish = { shown += it })
        val job = launch { loop.run() }
        loop.request(preview(1))
        advanceTimeBy(50)
        loop.request(preview(2))
        loop.request(preview(3))
        advanceUntilIdle()
        assertEquals(listOf(preview(1), preview(3)), shown)
        job.cancel()
    }

    @Test fun pausingMidDecodeEndsOnTheFullResolutionFrame() = runTest {
        val loop = FrameDecodeLoop(decode = { delay(100); it }, publish = { shown += it })
        val job = launch { loop.run() }
        loop.request(preview(1))
        advanceTimeBy(50)
        loop.request(FrameRequest(1, fullResolution = true))
        advanceUntilIdle()
        assertEquals(FrameRequest(1, fullResolution = true), shown.last())
        job.cancel()
    }

    @Test fun failedDecodeIsRetried() = runTest {
        var calls = 0
        val loop = FrameDecodeLoop(decode = { if (++calls == 1) null else it }, publish = { shown += it })
        val job = launch { loop.run() }
        loop.request(preview(1))
        advanceUntilIdle()
        assertEquals(listOf(preview(1)), shown)
        job.cancel()
    }

    @Test fun permanentFailureGivesUpAndTheNextRequestStillWorks() = runTest {
        var failures = 0
        val loop = FrameDecodeLoop(
            decode = { if (it.positionUs == 1L) { failures++; null } else it },
            publish = { shown += it },
        )
        val job = launch { loop.run() }
        loop.request(preview(1))
        advanceUntilIdle()
        assertEquals(1 + FrameDecodeLoop.MAX_RETRIES, failures)
        loop.request(preview(2))
        advanceUntilIdle()
        assertEquals(listOf(preview(2)), shown)
        job.cancel()
    }
}
