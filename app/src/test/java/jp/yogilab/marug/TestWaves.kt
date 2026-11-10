package jp.yogilab.marug

import kotlin.math.cos
import kotlin.math.sin

/** 合成波形（Phase 2 のテスト用）。t は秒、戻り値は (横G, 前後G)。 */
object TestWaves {
    enum class Shape { ARC, CHORD, L }

    fun ease(u: Double): Double { val s = u.coerceIn(0.0, 1.0); return s * s * (3 - 2 * s) }

    /** 制動 1–2.5 s → 進入の受け渡し 2.5–3.5 → 旋回 3.5–5.5 → 立ち上がり 5.5–6.5 → 加速 → 7.5–8.5 で抜く。 */
    fun corner(shape: Shape, dir: Int = 1, r: Double = 0.30): (Double) -> Pair<Double, Double> = { t ->
        fun handOff(u: Double, fromDeg: Double, toDeg: Double): Pair<Double, Double> {
            val a0 = Math.toRadians(fromDeg); val a1 = Math.toRadians(toDeg)
            val p0 = Pair(r * sin(a0), -r * cos(a0)); val p1 = Pair(r * sin(a1), -r * cos(a1))
            val e = ease(u)
            return when (shape) {
                Shape.ARC -> { val a = a0 + (a1 - a0) * e; Pair(r * sin(a), -r * cos(a)) }
                Shape.CHORD -> Pair(p0.first + (p1.first - p0.first) * e, p0.second + (p1.second - p0.second) * e)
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

    /** 波形を順に流す。onSample は (時刻, サンプル)。 */
    fun play(seconds: Double, hz: Int = 60, startT: Double = 0.0, curve: (Double) -> Pair<Double, Double>,
             onSample: (Double, GSample) -> Unit) {
        for (i in 0..(seconds * hz).toInt()) {
            val t = i.toDouble() / hz
            val (x, y) = curve(t)
            onSample(t, GSample(x.toFloat(), y.toFloat(), 1_000_000_000L + ((startT + t) * 1e9).toLong()))
        }
    }

    /** 波形を順につなぐ。各区間の長さと波形の組。 */
    fun chain(vararg parts: Pair<Double, (Double) -> Pair<Double, Double>>): Pair<Double, (Double) -> Pair<Double, Double>> {
        val total = parts.sumOf { it.first }
        return total to { t ->
            var start = 0.0
            var out = Pair(0.0, 0.0)
            for ((len, f) in parts) {
                if (t < start + len) { out = f(t - start); break }
                start += len
            }
            out
        }
    }
}
