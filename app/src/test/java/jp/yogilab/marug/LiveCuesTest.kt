package jp.yogilab.marug

import jp.yogilab.marug.TestWaves.Shape
import org.junit.Assert.*
import org.junit.Test

class LiveCuesTest {
    private fun bandRatio(shape: Shape, target: Double = 0.30): Double {
        val band = TargetBand(target)
        TestWaves.play(11.0, curve = TestWaves.corner(shape)) { _, s -> band.feed(s) }
        return band.ratio!!
    }

    @Test fun rollingKeepsTheBallInTheBandLongest() {
        val arc = bandRatio(Shape.ARC)
        val chord = bandRatio(Shape.CHORD)
        val l = bandRatio(Shape.L)
        assertTrue("arc $arc", arc > 0.75)
        // 保持率の分母は |G| ≥ 0.12 G の時間だけなので、L字の抜けた時間は数えない（G抜けは谷と dip で見る）。
        assertTrue("arc $arc vs chord $chord / L $l", arc > chord + 0.1 && arc > l + 0.1)
    }

    @Test fun bandFollowsTheTargetAndDoesNotPraiseStrongerG() {
        // 0.20 G の帯に対して 0.30 G で走っても、帯の中にはほとんどいない。
        assertTrue(bandRatio(Shape.ARC, target = 0.20) < 0.2)
    }

    @Test fun bandHasNoRatioUntilGIsUsed() {
        val band = TargetBand()
        TestWaves.play(5.0, curve = { Pair(0.02, 0.01) }) { _, s -> band.feed(s) }
        assertNull(band.ratio)
        assertFalse(band.inBand)
    }

    private fun maxValley(shape: Shape, from: Double, to: Double): Double {
        val v = GValley()
        var worst = 0.0
        TestWaves.play(11.0, curve = TestWaves.corner(shape)) { t, s ->
            val d = v.feed(s)
            if (t in from..to) worst = maxOf(worst, d)
        }
        return worst
    }

    @Test fun valleyIsDeepForAnLShapeAndAbsentWhenRolling() {
        val arc = maxValley(Shape.ARC, 2.5, 3.6)
        val chord = maxValley(Shape.CHORD, 2.5, 3.6)
        val l = maxValley(Shape.L, 2.5, 3.6)
        assertTrue("arc $arc", arc < 0.08)
        assertTrue("chord $chord", chord in 0.15..0.45)
        assertTrue("L $l", l > 0.8)
    }

    @Test fun valleyStaysFlatWhileHoldingTheTurn() {
        assertTrue(maxValley(Shape.ARC, 4.0, 5.5) < 0.03)
    }

    @Test fun valleyGainSinksTheVolume() {
        assertEquals(1.0, GValley.gain(0.0), 1e-9)
        assertEquals(0.69, GValley.gain(0.22), 0.01)
        assertEquals(0.0, GValley.gain(0.8), 1e-9)
    }
}
