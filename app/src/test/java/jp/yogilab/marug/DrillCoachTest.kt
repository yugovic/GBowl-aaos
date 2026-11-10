package jp.yogilab.marug

import jp.yogilab.marug.TestWaves.Shape
import jp.yogilab.marug.TestWaves.ease
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class DrillCoachTest {
    private fun attempts(drill: Drill, venue: Venue, seconds: Double, curve: (Double) -> Pair<Double, Double>,
                         coach: DrillCoach = DrillCoach(drill, venue)): List<DrillCoach.Attempt> {
        val roll = RollAnalyzer()
        val out = ArrayList<DrillCoach.Attempt>()
        TestWaves.play(seconds, curve = curve) { _, s ->
            val corner = roll.feed(s)
            coach.feed(s, corner)?.let { out.add(it) }
        }
        return out
    }

    // ---- 一定ホールド ----

    /** 1–2 s で target まで上げ、hold 秒保ち、1秒で抜いて1秒休む。 */
    private fun hold(target: Double, hold: Double, wobble: Double = 0.0, overshootAt: Double? = null): Pair<Double, (Double) -> Pair<Double, Double>> =
        (hold + 4.0) to { t ->
            val m = when {
                t < 1 -> 0.0
                t < 2 -> target * ease(t - 1)
                t < 2 + hold -> target + wobble * sin(t * 2 * PI * 1.5) +
                    (if (overshootAt != null && t > 2 + overshootAt) 0.08 * ease((t - 2 - overshootAt) / 0.3) else 0.0)
                t < 3 + hold -> target * (1 - ease(t - 2 - hold))
                else -> 0.0
            }
            Pair(m, 0.0)
        }

    @Test fun threeSeparateHoldsPassTheDrill() {
        val one = hold(0.30, 4.0)
        val (len, curve) = TestWaves.chain(one, one, one)
        val coach = DrillCoach(Drill.HOLD, Venue.TOUCH)
        val a = attempts(Drill.HOLD, Venue.TOUCH, len, curve, coach)
        assertEquals(listOf(true, true, true), a.map { it.passed })
        assertTrue(coach.done)
        assertNull("no more attempts once done", coach.feed(GSample(0.3f, 0f, Long.MAX_VALUE / 2)))
    }

    @Test fun oneLongHoldCountsOnce() {
        val (len, curve) = hold(0.30, 12.0)
        val a = attempts(Drill.HOLD, Venue.TOUCH, len, curve)
        assertEquals(1, a.size)
        assertTrue(a.single().passed)
    }

    @Test fun droppingOutOfTheBandFails() {
        val (len, curve) = TestWaves.chain(1.0 to { _ -> Pair(0.0, 0.0) }, 6.0 to { t ->
            Pair(when { t < 1 -> 0.30 * ease(t); t < 2.8 -> 0.30; t < 3.3 -> 0.30 - 0.12 * ease((t - 2.8) / 0.5); else -> 0.18 }, 0.0)
        })
        val a = attempts(Drill.HOLD, Venue.TOUCH, len, curve).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("帯から落ちました"))
    }

    @Test fun goingAboveTheBandIsNotPraised() {
        val (len, curve) = hold(0.30, 4.0, overshootAt = 1.5)
        val a = attempts(Drill.HOLD, Venue.TOUCH, len, curve).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("帯より強く"))
    }

    @Test fun carVenueOnlyPassesAtLowG() {
        val (len, strong) = hold(0.30, 4.0)
        assertTrue(attempts(Drill.HOLD, Venue.CAR, len, strong).none { it.passed })
        val (len2, gentle) = hold(0.20, 4.0)
        assertEquals(listOf(true), attempts(Drill.HOLD, Venue.CAR, len2, gentle).map { it.passed })
        assertTrue(DrillCoach(Drill.HOLD, Venue.CAR).status.contains("0.20 G"))
    }

    // ---- まっすぐブレーキ ----

    private fun brake(peak: Double = 0.30, rampIn: Double = 0.8, plateau: Double = 2.0, release: Double = 0.8,
                      rebound: Double = 0.0, lateral: Double = 0.0, wobble: Double = 0.0): (Double) -> Pair<Double, Double> = { t ->
        val t1 = 1 + rampIn; val t2 = t1 + plateau; val t3 = t2 + release
        val y = when {
            t < 1 -> 0.0
            t < t1 -> -peak * ease((t - 1) / rampIn)
            t < t2 -> -peak - wobble * sin((t - t1) * 2 * PI * 1.5)
            t < t3 -> -peak * (1 - ease((t - t2) / release))
            t < t3 + 0.3 -> rebound * sin(PI * (t - t3) / 0.3)
            else -> 0.0
        }
        Pair(if (t in 1.0..t3) lateral else 0.0, y)
    }

    @Test fun smoothStraightStopPasses() {
        val a = attempts(Drill.BRAKE, Venue.TOUCH, 7.0, brake()).single()
        assertTrue(a.note, a.passed)
    }

    @Test fun abruptReleaseAtTheStopFails() {
        val a = attempts(Drill.BRAKE, Venue.TOUCH, 7.0, brake(release = 0.05)).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("急に抜けて"))
    }

    @Test fun reboundAfterTheStopFails() {
        val a = attempts(Drill.BRAKE, Venue.TOUCH, 7.0, brake(rebound = 0.12)).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("カックン"))
    }

    @Test fun wobblingBrakeFails() {
        val a = attempts(Drill.BRAKE, Venue.TOUCH, 7.0, brake(wobble = 0.07)).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("揺れて"))
    }

    @Test fun shortBrakeFails() {
        val a = attempts(Drill.BRAKE, Venue.TOUCH, 5.0, brake(rampIn = 0.3, plateau = 0.4, release = 0.4)).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("短い"))
    }

    @Test fun brakingIntoACornerIsNotAnAttempt() {
        assertTrue(attempts(Drill.BRAKE, Venue.TOUCH, 7.0, brake(lateral = 0.2)).isEmpty())
    }

    @Test fun carVenueCapsTheBrakingG() {
        val strong = attempts(Drill.BRAKE, Venue.CAR, 7.0, brake(peak = 0.30)).single()
        assertFalse(strong.passed)
        assertTrue(strong.note, strong.note.contains("大きすぎ"))
        assertTrue(attempts(Drill.BRAKE, Venue.CAR, 7.0, brake(peak = 0.20)).single().passed)
    }

    // ---- 転がし ----

    @Test fun entryDrillPassesOnlyRolledEntries() {
        assertTrue(attempts(Drill.ENTRY, Venue.TOUCH, 11.0, TestWaves.corner(Shape.ARC)).single().passed)
        val chord = attempts(Drill.ENTRY, Venue.TOUCH, 11.0, TestWaves.corner(Shape.CHORD)).single()
        assertFalse(chord.passed)
        assertTrue(chord.note, chord.note.startsWith("近道"))
        val l = attempts(Drill.ENTRY, Venue.TOUCH, 11.0, TestWaves.corner(Shape.L)).single()
        assertTrue(l.note, l.note.startsWith("L字"))
    }

    @Test fun exitDrillUsesTheExitHandOff() {
        assertTrue(attempts(Drill.EXIT, Venue.TOUCH, 11.0, TestWaves.corner(Shape.ARC, dir = -1)).single().passed)
        assertFalse(attempts(Drill.EXIT, Venue.TOUCH, 11.0, TestWaves.corner(Shape.L)).single().passed)
    }

    @Test fun threeRolledCornersCompleteTheEntryDrill() {
        val c = 11.0 to TestWaves.corner(Shape.ARC)
        val (len, curve) = TestWaves.chain(c, c, c)
        val coach = DrillCoach(Drill.ENTRY, Venue.TOUCH)
        assertEquals(3, attempts(Drill.ENTRY, Venue.TOUCH, len, curve, coach).count { it.passed })
        assertTrue(coach.done)
    }

    @Test fun carVenueRejectsStrongCornersEvenWhenRolled() {
        val strong = attempts(Drill.ENTRY, Venue.CAR, 11.0, TestWaves.corner(Shape.ARC, r = 0.30)).single()
        assertFalse(strong.passed)
        assertTrue(strong.note, strong.note.contains("大きすぎ"))
        assertTrue(attempts(Drill.ENTRY, Venue.CAR, 11.0, TestWaves.corner(Shape.ARC, r = 0.20)).single().passed)
    }

    // ---- 切り返し ----

    private fun sBend(centreHold: Double): (Double) -> Pair<Double, Double> = { t ->
        val x = if (centreHold <= 0) when {
            t < 1 -> 0.0
            t < 2 -> -0.30 * ease(t - 1)
            t < 4 -> -0.30
            t < 5.2 -> -0.30 + 0.60 * ease((t - 4) / 1.2)
            t < 7 -> 0.30
            t < 8 -> 0.30 * (1 - ease(t - 7))
            else -> 0.0
        } else when {
            t < 1 -> 0.0
            t < 2 -> -0.30 * ease(t - 1)
            t < 4 -> -0.30
            t < 4.6 -> -0.30 * (1 - ease((t - 4) / 0.6))
            t < 4.6 + centreHold -> 0.0
            t < 5.2 + centreHold -> 0.30 * ease((t - 4.6 - centreHold) / 0.6)
            t < 7 + centreHold -> 0.30
            t < 8 + centreHold -> 0.30 * (1 - ease(t - 7 - centreHold))
            else -> 0.0
        }
        Pair(x, 0.0)
    }

    @Test fun switchDrillJudgesTheCrossing() {
        assertTrue(attempts(Drill.SWITCH, Venue.TOUCH, 10.0, sBend(0.0)).single().passed)
        val stalled = attempts(Drill.SWITCH, Venue.TOUCH, 11.0, sBend(0.3)).single()
        assertFalse(stalled.passed)
        assertTrue(stalled.note, stalled.note.contains("真ん中で止まって"))
    }

    @Test fun drillsRunInCurriculumOrder() {
        assertEquals(listOf(Drill.HOLD, Drill.BRAKE, Drill.ENTRY, Drill.EXIT, Drill.SWITCH, Drill.RUN, null), Drill.values().map { it.next })
        assertEquals(listOf(4, 3, 3, 3, 3, 3, 1), Drill.values().map { it.reps })
    }

    // ---- Gの地図 ----

    /** 向き thetaDeg（制動 0・右旋回 90・加速 180・左旋回 -90）へ G を出して 1 秒保ち、中心へ戻す。 */
    private fun push(thetaDeg: Double, g: Double = 0.30): Pair<Double, (Double) -> Pair<Double, Double>> = 3.0 to { t ->
        val m = when { t < 0.5 -> g * ease(t / 0.5); t < 1.5 -> g; t < 2.0 -> g * (1 - ease((t - 1.5) / 0.5)); else -> 0.0 }
        val a = Math.toRadians(thetaDeg)
        Pair(m * sin(a), -m * kotlin.math.cos(a))
    }

    @Test fun mapDrillPassesWhenFollowingTheFourDirections() {
        val (len, curve) = TestWaves.chain(push(0.0), push(90.0), push(180.0), push(-90.0))
        val coach = DrillCoach(Drill.MAP, Venue.TOUCH)
        val a = attempts(Drill.MAP, Venue.TOUCH, len, curve, coach)
        assertEquals(a.toString(), listOf(true, true, true, true), a.map { it.passed })
        assertTrue(coach.done)
    }

    @Test fun mapDrillNamesTheWrongDirection() {
        val coach = DrillCoach(Drill.MAP, Venue.TOUCH)
        assertEquals("次は「制動」へ", coach.prompt)
        val (len, curve) = TestWaves.chain(push(90.0), push(0.0))
        val a = attempts(Drill.MAP, Venue.TOUCH, len, curve, coach)
        assertEquals(listOf(false, true), a.map { it.passed })
        assertTrue(a[0].note, a[0].note.contains("「右旋回」へ動かしました"))
        assertEquals("次は「右旋回」へ", coach.prompt)
    }

    @Test fun mapDrillInACarRejectsStrongG() {
        val a = attempts(Drill.MAP, Venue.CAR, 3.0, push(0.0, g = 0.32).second).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("大きすぎ"))
        assertTrue(attempts(Drill.MAP, Venue.CAR, 3.0, push(0.0, g = 0.20).second).single().passed)
    }

    @Test fun aNewDrillWaitsUntilGSettles() {
        // 0.30 G を保ったまま始めても、一度Gが抜けるまでは判定しない（前の課題の続きを数えない）。
        val (len, curve) = TestWaves.chain(5.0 to { _ -> Pair(0.30, 0.0) }, 1.0 to { t -> Pair(0.30 * (1 - ease(t)), 0.0) }, hold(0.30, 4.0))
        val a = attempts(Drill.HOLD, Venue.TOUCH, len, curve)
        assertEquals(listOf(true), a.map { it.passed })
    }

    // ---- 1本を通して ----

    @Test fun demoLapIsOneCleanRun() {
        val coach = DrillCoach(Drill.RUN, Venue.TOUCH)
        val a = attempts(Drill.RUN, Venue.TOUCH, DemoGSource.LAP_T + 3, { t ->
            val s = DemoGSource.sampleCourse(t); Pair(s.first.toDouble(), s.second.toDouble())
        }, coach)
        assertEquals(a.toString(), listOf(true), a.map { it.passed })
        assertTrue(coach.done)
    }

    @Test fun anLShapeBreaksTheRun() {
        val (len, curve) = TestWaves.chain(11.0 to TestWaves.corner(Shape.ARC), 11.0 to TestWaves.corner(Shape.L))
        val coach = DrillCoach(Drill.RUN, Venue.TOUCH)
        val a = attempts(Drill.RUN, Venue.TOUCH, len, curve, coach).single()
        assertFalse(a.passed)
        assertTrue(a.note, a.note.contains("L字"))
        assertTrue(coach.prompt!!.startsWith("円弧 0 / 4"))
    }

    @Test fun runWithoutAReversalKeepsWaiting() {
        // 円弧のコーナーを2つ（受け渡し4回）走っても、切り返しがなければまだ合格にならない。
        val c = 11.0 to TestWaves.corner(Shape.ARC)
        val (len, curve) = TestWaves.chain(c, c)
        val coach = DrillCoach(Drill.RUN, Venue.TOUCH)
        assertTrue(attempts(Drill.RUN, Venue.TOUCH, len, curve, coach).isEmpty())
        assertEquals("円弧 4 / 4・切り返し 0 / 1", coach.prompt)
    }

    @Test fun lessonCoachesUseTheirOwnRepsAndLabel() {
        val c = Lesson.L4.coach(Venue.SIM)
        assertEquals(5, c.reps)
        assertEquals(Drill.ENTRY, c.drill)
        assertTrue(c.status, c.status.startsWith("レッスン Lv4 進入で転がす  0 / 5"))
    }
}
