package jp.yogilab.marug

import org.junit.Assert.*
import org.junit.Test

class CoachProgressTest {
    private fun trip(id: String, score: Double = 5.0, stage: Int = 1, seconds: Double = 40.0) =
        DriveCoach.Summary(id, stage, score, seconds, 4, 35.0, 0.0, 0, emptyMap(), "")

    @Test fun rejectsShortAndDuplicateTrips() {
        val p = CoachProgress()
        assertFalse(p.record(trip("short", seconds = 10.0)))
        val s = trip("one")
        assertTrue(p.record(s))
        assertFalse(p.record(s))
        assertEquals(1, p.scores.size)
    }

    @Test fun advancesAfterFiveFullRollingAveragesAndRestartsHarderStage() {
        val p = CoachProgress()
        repeat(13) { assertTrue(p.record(trip("$it"))) }
        assertEquals(1, p.stage)
        assertEquals(4, p.streak)
        assertEquals(10, p.scores.size)
        assertTrue(p.record(trip("promote")))
        assertEquals(2, p.stage)
        assertEquals(0, p.streak)
        assertNull(p.average)
        assertFalse(p.record(trip("old-stage", stage = 1)))
    }

    @Test fun lowAverageBreaksStreakAndStageIsCapped() {
        val p = CoachProgress(1, 3, List(10) { 5.0 })
        p.record(trip("low", 0.0))
        assertEquals(0, p.streak)
        val top = CoachProgress(3, 4, List(10) { 5.0 })
        top.record(trip("max", stage = 3))
        assertEquals(3, top.stage)
        assertEquals(10, top.scores.size)
    }

    @Test fun restoredHistoryRejectsInvalidValuesAndKeepsLatestTen() {
        val p = CoachProgress(99, 99, listOf(Double.NaN, -1.0, 8.0) + List(12) { 4.0 }, "saved")
        assertEquals(3, p.stage)
        assertEquals(10, p.scores.size)
        assertEquals(4.0, p.average!!, 0.0)
        assertFalse(p.record(trip("saved", stage = 3)))
    }

    @Test fun demoAndRealHistoriesStayIndependent() {
        val demo = CoachProgress()
        val real = CoachProgress()
        demo.record(trip("demo"))
        assertNull(real.average)
        assertEquals(0, real.streak)
    }
}
