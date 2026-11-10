package jp.yogilab.marug

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class RollAnalyzerTest {
    private enum class Shape { ARC, CHORD, L }

    private fun ease(u: Double): Double { val s = u.coerceIn(0.0, 1.0); return s * s * (3 - 2 * s) }

    /** 制動 → 旋回 → 加速 の1コーナー。shape は2つの受け渡しの形。 */
    private fun corner(shape: Shape, dir: Int = 1, r: Double = 0.30): (Double) -> Pair<Double, Double> = { t ->
        fun handOff(u: Double, fromDeg: Double, toDeg: Double): Pair<Double, Double> {
            val a0 = Math.toRadians(fromDeg); val a1 = Math.toRadians(toDeg)
            val p0 = Pair(r * sin(a0), -r * cos(a0)); val p1 = Pair(r * sin(a1), -r * cos(a1))
            val e = ease(u)
            return when (shape) {
                Shape.ARC -> { val a = a0 + (a1 - a0) * e; Pair(r * sin(a), -r * cos(a)) }
                Shape.CHORD -> Pair(p0.first + (p1.first - p0.first) * e, p0.second + (p1.second - p0.second) * e)
                // 前の軸を0まで抜いてから、次の軸を立ち上げる。
                Shape.L -> if (u < 0.5) Pair(p0.first * (1 - ease(u * 2)), p0.second * (1 - ease(u * 2)))
                    else Pair(p1.first * ease(u * 2 - 1), p1.second * ease(u * 2 - 1))
            }
        }
        val (x, y) = when {
            t < 1.0 -> Pair(0.0, 0.0)
            t < 2.0 -> Pair(0.0, -r * ease(t - 1.0))
            t < 2.5 -> Pair(0.0, -r)
            t < 3.5 -> handOff(t - 2.5, 0.0, 90.0)
            t < 5.5 -> Pair(r, 0.0)
            t < 6.5 -> handOff(t - 5.5, 90.0, 180.0)
            t < 7.5 -> Pair(0.0, r)
            t < 8.5 -> Pair(0.0, r * (1 - ease(t - 7.5)))
            else -> Pair(0.0, 0.0)
        }
        Pair(x * dir, y)
    }

    private fun run(seconds: Double, hz: Int = 60, a: RollAnalyzer = RollAnalyzer(),
                    curve: (Double) -> Pair<Double, Double>): RollAnalyzer {
        for (i in 0..(seconds * hz).toInt()) {
            val (x, y) = curve(i.toDouble() / hz)
            a.feed(GSample(x.toFloat(), y.toFloat(), 1_000_000_000L + i * 1_000_000_000L / hz))
        }
        return a
    }

    private fun one(shape: Shape, dir: Int = 1, hz: Int = 60): RollAnalyzer.Corner {
        val a = run(11.0, hz, curve = corner(shape, dir))
        assertEquals("corners for $shape", 1, a.corners.size)
        return a.corners.single()
    }

    @Test fun arcHandOffsAreGradedAsRolled() {
        val c = one(Shape.ARC)
        assertEquals(1, c.direction)
        val entry = c.entry!!; val exit = c.exit!!
        assertEquals(RollAnalyzer.Grade.ARC, entry.grade)
        assertEquals(RollAnalyzer.Grade.ARC, exit.grade)
        assertTrue("entry dip ${entry.dip}", entry.dip < 0.08)
        assertTrue("entry arc ${entry.arcRatio}", entry.arcRatio > 0.85)
        assertTrue("overlap ${c.overlapSeconds}", c.overlapSeconds in 0.4..2.5)
        assertEquals(true, c.holdSteady)
    }

    @Test fun straightChordIsAShortcutWithAModerateDip() {
        val c = one(Shape.CHORD)
        assertEquals(RollAnalyzer.Grade.SHORTCUT, c.entry!!.grade)
        assertEquals(RollAnalyzer.Grade.SHORTCUT, c.exit!!.grade)
        assertTrue("dip ${c.entry!!.dip}", c.entry!!.dip in 0.15..0.45)
    }

    @Test fun releasingBeforeTurningIsAnLShapeWithDeepDip() {
        val c = one(Shape.L)
        assertEquals(RollAnalyzer.Grade.DROPPED, c.entry!!.grade)
        assertEquals(RollAnalyzer.Grade.DROPPED, c.exit!!.grade)
        assertTrue("dip ${c.entry!!.dip}", c.entry!!.dip > 0.8)
        assertTrue(c.advice.contains("ブレーキを抜き切って"))
        // G抜けの場所は受け渡しの真ん中あたり（制動を抜き切った瞬間）。
        assertTrue(c.entry!!.minMag < 0.05)
    }

    @Test fun metricsOrderLShapeChordArc() {
        val l = one(Shape.L).entry!!; val chord = one(Shape.CHORD).entry!!; val arc = one(Shape.ARC).entry!!
        assertTrue(l.dip > chord.dip && chord.dip > arc.dip)
        assertTrue(l.arcRatio < chord.arcRatio && chord.arcRatio < arc.arcRatio)
    }

    @Test fun leftCornerMirrorsRightCorner() {
        for (shape in Shape.values()) {
            val right = one(shape, 1); val left = one(shape, -1)
            assertEquals(-1, left.direction)
            assertEquals("$shape entry", right.entry!!.dip, left.entry!!.dip, 1e-6)
            assertEquals("$shape exit", right.exit!!.dip, left.exit!!.dip, 1e-6)
            assertEquals(right.exit!!.arcRatio, left.exit!!.arcRatio, 1e-6)
        }
    }

    @Test fun sampleRateDoesNotMateriallyChangeTheMetrics() {
        for (shape in Shape.values()) {
            val slow = one(shape, hz = 20); val fast = one(shape, hz = 100)
            assertEquals("$shape", slow.entry!!.dip, fast.entry!!.dip, 0.06)
            assertEquals(slow.entry!!.grade, fast.entry!!.grade)
            assertEquals(slow.exit!!.grade, fast.exit!!.grade)
        }
    }

    @Test fun cornerWithoutBrakingOrAccelerationHasNoHandOffs() {
        val c = run(10.0) { t -> Pair(0.25 * ease(t - 1) * (1 - ease(t - 6)), 0.0) }.corners.single()
        assertNull(c.entry)
        assertNull(c.exit)
        assertEquals(true, c.holdSteady)
        assertTrue(c.advice.contains("一定"))
    }

    @Test fun wobblingDuringTheTurnIsNotSteady() {
        val c = run(10.0) { t ->
            val base = 0.30 * ease(t - 1) * (1 - ease(t - 7))
            Pair(base * (1 + 0.25 * sin(t * 6)), 0.0)
        }.corners.single()
        assertEquals(false, c.holdSteady)
    }

    @Test fun sBendReversalIsNotGradedAsAHandOff() {
        val a = run(10.0) { t ->
            val x = when {
                t < 1 -> 0.0
                t < 2 -> -0.30 * ease(t - 1)
                t < 4 -> -0.30
                t < 5.2 -> -0.30 + 0.60 * ease((t - 4) / 1.2)
                t < 7 -> 0.30
                t < 8 -> 0.30 * (1 - ease(t - 7))
                else -> 0.0
            }
            Pair(x, 0.0)
        }
        assertEquals(2, a.corners.size)
        val (first, second) = a.corners
        assertTrue(first.exitToReversal)
        assertTrue(second.entryFromReversal)
        assertEquals(-1, first.direction)
        assertEquals(1, second.direction)
        assertNull(first.exit)
        assertNull(second.entry)
    }

    @Test fun stationaryNoiseAndStraightBrakingProduceNoCorners() {
        val a = run(30.0) { t -> Pair(0.01 * sin(7 * t), -0.30 * ease(t - 5) * (1 - ease(t - 9)) + 0.01 * cos(9 * t)) }
        assertEquals(0, a.corners.size)
        assertEquals(0, a.summary().handOffs)
        assertNull(a.summary().meanDip)
    }

    @Test fun aGapMidCornerDiscardsThatCorner() {
        val a = RollAnalyzer()
        val shape = corner(Shape.ARC)
        for (i in 0..(11 * 60)) {
            val t = i / 60.0
            if (t in 4.0..4.8) continue // 0.8秒の欠測
            val (x, y) = shape(t)
            a.feed(GSample(x.toFloat(), y.toFloat(), 1_000_000_000L + i * 1_000_000_000L / 60))
        }
        assertTrue(a.corners.all { it.entry == null })
    }

    @Test fun summaryCountsGradesAcrossCorners() {
        val a = RollAnalyzer()
        var offset = 0.0
        for (shape in listOf(Shape.ARC, Shape.CHORD, Shape.L)) {
            val curve = corner(shape)
            val start = offset
            for (i in 0..(11 * 60)) {
                val t = i / 60.0
                val (x, y) = curve(t)
                a.feed(GSample(x.toFloat(), y.toFloat(), 1_000_000_000L + ((start + t) * 1e9).toLong()))
            }
            offset += 11.0 + 1.0 / 60
        }
        val s = a.summary()
        assertEquals(3, s.corners)
        assertEquals(6, s.handOffs)
        assertEquals(2, s.arc); assertEquals(2, s.shortcut); assertEquals(2, s.dropped)
        assertEquals(listOf(1, 2, 3), a.corners.map { it.number })
    }

    @Test fun bundledDemoIsAnExampleOfRolling() {
        val a = run(DemoGSource.LAP_T * 2) { t ->
            val s = DemoGSource.sampleCourse(t % DemoGSource.LAP_T)
            Pair(s.first.toDouble(), s.second.toDouble())
        }
        val lap = a.corners.take(3)
        assertEquals(listOf(1, -1, 1), lap.map { it.direction })
        val graded = lap.flatMap { it.handOffs }
        assertEquals("demo hand-offs: $graded", 4, graded.size)
        assertTrue("demo hand-offs: $graded", graded.all { it.grade == RollAnalyzer.Grade.ARC })
        assertTrue(lap[1].exitToReversal && lap[2].entryFromReversal)
    }

    // ---- Phase 2: 速報と切り返し ----

    private fun withLive(shape: Shape, dir: Int = 1, hz: Int = 60): Pair<List<Pair<Double, RollAnalyzer.HandOff>>, RollAnalyzer> {
        val a = RollAnalyzer()
        val lives = ArrayList<Pair<Double, RollAnalyzer.HandOff>>()
        val curve = corner(shape, dir)
        for (i in 0..(11 * hz)) {
            val t = i.toDouble() / hz
            val (x, y) = curve(t)
            a.feed(GSample(x.toFloat(), y.toFloat(), 1_000_000_000L + i * 1_000_000_000L / hz))
            a.live?.let { lives.add(t to it) }
        }
        return lives to a
    }

    @Test fun liveHandOffsAgreeWithTheFinalCornerAndArriveSoonAfter() {
        for (shape in Shape.values()) for (dir in listOf(1, -1)) for (hz in listOf(20, 60, 100)) {
            val (lives, a) = withLive(shape, dir, hz)
            val c = a.corners.single()
            val tag = "$shape dir=$dir hz=$hz"
            assertEquals(tag, listOf(RollAnalyzer.Kind.ENTRY, RollAnalyzer.Kind.EXIT), lives.map { it.second.kind })
            val (te, entry) = lives[0]
            val (tx, exit) = lives[1]
            assertEquals(tag, c.entry!!.grade, entry.grade)
            assertEquals(tag, c.exit!!.grade, exit.grade)
            assertEquals(tag, c.entry!!.dip, entry.dip, 0.03)
            assertEquals(tag, c.exit!!.dip, exit.dip, 0.03)
            // 受け渡しは 3.5 秒と 6.5 秒に終わる。速報はそこから1秒以内、コーナーの確定より前に出る。
            assertTrue("$tag entry at $te", te in 3.5..4.5)
            assertTrue("$tag exit at $tx", tx in 6.5..7.5)
        }
    }

    @Test fun liveHandOffIsNotIssuedWithoutBrakingOrAcceleration() {
        val a = RollAnalyzer()
        var lives = 0
        for (i in 0..600) {
            val t = i / 60.0
            a.feed(GSample((0.25 * ease(t - 1) * (1 - ease(t - 6))).toFloat(), 0f, 1_000_000_000L + i * 1_000_000_000L / 60))
            if (a.live != null) lives++
        }
        assertEquals(0, lives)
    }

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
            // 真ん中でいったん止まる切り返し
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

    @Test fun smoothReversalIsMeasured() {
        val second = run(10.0, curve = sBend(0.0)).corners[1]
        val r = second.reversal!!
        assertTrue("stall ${r.stallSeconds}", r.stallSeconds < 0.3)
        assertTrue("seconds ${r.seconds}", r.seconds in 0.6..1.5)
        assertTrue(r.smooth)
        assertEquals(0.30, r.fromPeak, 0.01)
        assertEquals(0.30, r.toPeak, 0.01)
    }

    @Test fun pausingInTheMiddleOfAReversalIsNotSmooth() {
        val a = run(11.0, curve = sBend(0.3))
        assertEquals(2, a.corners.size)
        val r = a.corners[1].reversal!!
        assertTrue("stall ${r.stallSeconds}", r.stallSeconds > RollAnalyzer.STALL_MAX)
        assertFalse(r.smooth)
        assertNull(a.corners[0].reversal)
    }

    @Test fun demoReversalIsSmoothAndModelCornerIsAFullCorner() {
        val a = run(DemoGSource.LAP_T + 3) { t ->
            val s = DemoGSource.sampleCourse(t)
            Pair(s.first.toDouble(), s.second.toDouble())
        }
        val r = a.corners[2].reversal!!
        assertTrue("demo stall ${r.stallSeconds}", r.smooth)
        val model = DemoGSource.modelCorners.first()
        assertEquals(1, model.direction)
        assertNotNull(model.entry)
        assertNotNull(model.exit)
    }

    @Test fun everyDemoMomentHasACaption() {
        var t = 0.0
        while (t < DemoGSource.LAP_T) {
            assertTrue("t=$t", DemoGSource.captionAt(t).isNotBlank())
            t += 0.1
        }
    }
}
