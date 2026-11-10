package jp.yogilab.marug

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class DriveCoachTest {
    private fun run(seconds: Double, hz: Int = 50, curve: (Double) -> Pair<Double, Double>): DriveCoach {
        val coach = DriveCoach()
        for (i in 0..(seconds * hz).toInt()) {
            val (x, y) = curve(i.toDouble() / hz)
            coach.feed(GSample(x.toFloat(), y.toFloat(), 1_000_000_000L + i * 1_000_000_000L / hz))
        }
        return coach
    }

    @Test fun stationaryNoiseDoesNotProduceAScoreOrSavableTrip() {
        val c = run(60.0) { t -> Pair(0.005 * sin(7 * t), 0.005 * cos(9 * t)) }
        assertNull(c.score)
        assertFalse(c.summary().eligible)
        assertEquals(DriveCoach.State.WAITING, c.state)
    }

    @Test fun smoothRampHasLessBodyOvershootThanAnAbruptStep() {
        val step = run(9.0) { t -> Pair(0.0, if (t < 1.0) 0.0 else 0.30) }
        val smooth = run(9.0) { t ->
            val u = ((t - 1) / 2.0).coerceIn(0.0, 1.0)
            Pair(0.0, 0.30 * u * u * (3 - 2 * u))
        }
        assertTrue("step rough seconds = ${step.roughSeconds}", step.roughSeconds > 0.5)
        assertTrue("smooth=${smooth.score}, step=${step.score}", smooth.score!! > step.score!!)
        assertTrue(smooth.roughSeconds < step.roughSeconds)
    }

    @Test fun constantMagnitudeDirectionReversalIsDetected() {
        // |G| stays 0.30: the previous magnitude-only jerk detector missed this.
        val c = run(7.0) { t -> Pair(if (t < 2) 0.30 else -0.30, 0.0) }
        assertTrue(c.roughSeconds > 0.5)
        assertTrue(c.summary().operationScores[DriveCoach.Operation.STEERING] != null)
    }

    @Test fun highConstantGIsNotAnAutomaticPenalty() {
        val low = run(8.0) { Pair(0.20, 0.0) }
        val high = run(8.0) { Pair(0.60, 0.0) }
        assertEquals(DriveCoach.State.SMART, high.state)
        assertEquals(0.0, high.roughSeconds, 1e-9)
        assertEquals(low.score!!, high.score!!, 0.01)
    }

    @Test fun greenIsDistinctFromBlueAndIdle() {
        val c = run(5.0) { Pair(0.06, 0.0) }
        assertEquals(DriveCoach.State.MILD, c.state)
        assertEquals(3.0, c.score!!, 0.01)
    }

    @Test fun SmallRoadOscillationsDuringConstantGDoNotTriggerWhite() {
        val c = run(20.0) { t -> Pair(0.30 + 0.012 * sin(t * 7.3) + 0.007 * sin(t * 13.1), 0.0) }
        assertEquals(0.0, c.roughSeconds, 0.01)
        assertTrue(c.smartSeconds > 10.0)
    }

    @Test fun unnecessaryRepeatedChangesAreCountedAsEventsNotSamples() {
        val c = run(12.0) { t -> Pair(0.0, if ((t / 0.7).toInt() % 2 == 0) 0.25 else 0.08) }
        assertTrue(c.frequentChanges > 0)
        assertTrue(c.changes in 8..25)
        assertTrue(c.frequentChanges < 25)
    }

    @Test fun sampleRateDoesNotMateriallyChangeResult() {
        val curve: (Double) -> Pair<Double, Double> = { t -> Pair(0.20 * sin(t * 0.7), 0.15 * sin(t * 0.4)) }
        val slow = run(30.0, 20, curve)
        val fast = run(30.0, 100, curve)
        assertEquals(slow.score!!, fast.score!!, 0.20)
        assertEquals(slow.roughSeconds, fast.roughSeconds, 0.30)
    }

    @Test fun gapsInvalidAndReorderedInputDoNotPoisonTheModel() {
        val c = run(6.0) { Pair(0.2, 0.0) }
        val score = c.score!!
        val duration = c.evaluatedSeconds
        c.feed(GSample(-0.3f, 0f, 500L)) // Out of order: ignore.
        assertEquals(duration, c.evaluatedSeconds, 0.0)
        c.feed(GSample(-0.3f, 0f, 20_000_000_000L)) // Gap: seed, don't infer a maneuver.
        assertEquals(DriveCoach.State.WAITING, c.state)
        assertEquals(score, c.score!!, 0.0)
        c.feed(GSample(Float.NaN, 0f, 21_000_000_000L))
        c.feed(GSample(0.3f, 0f, 22_000_000_000L))
        assertEquals(DriveCoach.State.WAITING, c.state)
        assertTrue(c.score!!.isFinite())
        assertEquals(0.0, c.roughSeconds, 0.0)
        c.resumeInput()
        assertEquals(score, c.score!!, 0.0)
    }

    @Test fun summaryContainsOnlyEvaluatedOperations() {
        val c = run(8.0) { Pair(0.0, -0.2) }
        val s = c.summary()
        assertNotNull(s.operationScores[DriveCoach.Operation.BRAKING])
        assertNull(s.operationScores[DriveCoach.Operation.STEERING])
        assertNull(s.operationScores[DriveCoach.Operation.ACCELERATION])
        assertFalse(s.eligible)
    }

    @Test fun bundledDemoProducesACompleteFiniteCoachingSession() {
        val c = run(68.0) { t ->
            val sample = DemoGSource.sampleCourse(t % DemoGSource.LAP_T)
            Pair(sample.first.toDouble(), sample.second.toDouble())
        }
        assertTrue(c.summary().eligible)
        assertTrue(c.smartSeconds > 5.0)
        assertTrue("Noisy reference demo: ${c.summary()}", c.score!! in 3.0..5.0)
        assertTrue("Road noise must not dominate: ${c.summary()}", c.smartSeconds > c.roughSeconds)
        assertTrue(c.summary().operationScores.values.all { it == null || it.isFinite() })
    }
}
