package com.tailgunnerx.frameextractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTimelineTest {
    // The last frame starts well before the container duration.
    private val timeline = FrameTimeline(longArrayOf(0, 40_000, 80_000, 120_000), durationUs = 160_000)

    @Test fun stepsOneFrameFromTheStart() = assertEquals(40_000, timeline.step(0, 1))

    @Test fun stepsOneFrameFromTheMiddle() {
        assertEquals(120_000, timeline.step(80_000, 1))
        assertEquals(40_000, timeline.step(80_000, -1))
    }

    @Test fun steppingStopsAtBothEnds() {
        assertEquals(0, timeline.step(0, -1))
        assertEquals(120_000, timeline.step(120_000, 1))
    }

    @Test fun snapsToTheNearestFrame() {
        assertEquals(40_000, timeline.snap(59_000))
        assertEquals(80_000, timeline.snap(61_000))
        assertEquals(120_000, timeline.snap(999_000))
    }

    @Test fun playbackFinishesOnLastFrameBeforeDuration() {
        assertFalse(timeline.playbackAt(0, 119_000).finished)
        assertEquals(PlaybackTick(120_000, finished = true), timeline.playbackAt(0, 120_000))
        assertTrue(timeline.isAtEnd(120_000))
    }

    @Test fun lateTickThatJumpsPastTheEndFinishes() =
        assertEquals(PlaybackTick(120_000, finished = true), timeline.playbackAt(40_000, 5_000_000))

    @Test fun unsortedAndDuplicateTimestampsStillStep() {
        val messy = FrameTimeline(longArrayOf(80_000, 0, 40_000, 40_000, 80_000), durationUs = 120_000)
        assertEquals(40_000, messy.step(0, 1))
        assertEquals(80_000, messy.step(40_000, 1))
        assertEquals(3, messy.frameNumber(80_000))
    }

    @Test fun lastTimestampAfterDurationIsReachable() {
        val late = FrameTimeline(longArrayOf(0, 40_000, 80_000), durationUs = 70_000)
        assertEquals(80_000, late.step(40_000, 1))
        assertTrue(late.isAtEnd(80_000))
    }

    @Test fun missingTimestampsFallBackToDuration() {
        val plain = FrameTimeline(longArrayOf(), durationUs = 100_000)
        assertEquals(33_333, plain.step(0, 1))
        assertEquals(100_000, plain.step(90_000, 1))
        assertEquals(PlaybackTick(100_000, finished = true), plain.playbackAt(0, 100_000))
    }
}
