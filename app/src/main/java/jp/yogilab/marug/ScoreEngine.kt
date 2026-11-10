package jp.yogilab.marug

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 「日頃から使いたくなる」ためのゲーム性の中核。
 *
 * - 滑らかさスコア: G変化率（ジャーク）が小さいほど加点。荒い操作は加点されない。
 * - おだんご: コーナー1つを「目標G付近で一定」に保てたら獲得。連続でコンボ。
 * - オーバーG: 目標を大きく超えると減点＋警告。丁寧に走る動機づけ。
 * - 称号: スコア累積で 見習い → G使い → 匠 → 人馬一体 へ昇格。
 */
class ScoreEngine(val targetG: Float = 0.30f) {

    enum class Event { ODANGO, OVER_G }

    var score = 0.0
        private set
    var odango = 0
        private set
    var combo = 0
        private set
    var maxCombo = 0
        private set
    var peakG = 0f
        private set

    private var lastMag = 0f
    private var lastT = 0L
    private var inCorner = false
    private var cornerStart = 0L
    private val cornerMags = ArrayList<Float>()
    private var lastOverAt = 0L

    fun feed(s: GSample): Event? {
        val mag = hypot(s.gx, s.gy)
        peakG = max(peakG, mag)

        if (lastT == 0L) {
            lastT = s.tNanos
            lastMag = mag
            return null
        }
        val dt = (s.tNanos - lastT) / 1e9f
        if (dt <= 0f || dt > 0.5f) {
            lastT = s.tNanos
            lastMag = mag
            return null
        }

        val jerk = abs(mag - lastMag) / dt
        var ev: Event? = null

        // 操作中（|G| > 0.12）だけ滑らかさで加点。最大 8点/秒。
        if (mag > 0.12f) {
            score += dt * 8.0 * (1.0 - min(jerk / 1.2f, 1f))
        }

        // オーバーG: 目標の1.35倍超は減点＋警告
        if (mag > targetG * 1.35f) {
            score = max(0.0, score - dt * 20.0)
            if (s.tNanos - lastOverAt > 1_500_000_000L) {
                lastOverAt = s.tNanos
                ev = Event.OVER_G
            }
            if (inCorner) {
                inCorner = false
                cornerMags.clear()
                combo = 0
            }
        }

        // コーナー判定: 横Gが0.18Gを超えている区間
        val turning = abs(s.gx) > 0.18f
        if (turning) {
            if (!inCorner) {
                inCorner = true
                cornerStart = s.tNanos
                cornerMags.clear()
            }
            cornerMags.add(mag)
        } else if (inCorner) {
            inCorner = false
            val durS = (s.tNanos - cornerStart) / 1e9f
            if (durS > 1.2f && cornerMags.size > 10 && ev == null) {
                val mean = cornerMags.average().toFloat()
                val sd = sqrt(cornerMags.map { (it - mean) * (it - mean) }.average()).toFloat()
                if (sd < 0.040f && abs(mean - targetG) < 0.07f) {
                    odango++
                    combo++
                    maxCombo = max(maxCombo, combo)
                    score += 50.0 + combo * 10.0
                    ev = Event.ODANGO
                } else {
                    combo = 0
                }
            }
            cornerMags.clear()
        }

        lastMag = mag
        lastT = s.tNanos
        return ev
    }

    fun rank(): String = when {
        score >= 2500 -> "人馬一体"
        score >= 1500 -> "匠"
        score >= 800 -> "G使い・二段"
        score >= 300 -> "G使い・初段"
        else -> "見習い"
    }

    /** Resume without treating a paused or restarted input stream as one corner. */
    fun resumeInput() {
        lastMag = 0f
        lastT = 0L
        inCorner = false
        cornerStart = 0L
        cornerMags.clear()
    }

    fun reset() {
        score = 0.0
        odango = 0
        combo = 0
        maxCombo = 0
        peakG = 0f
        lastMag = 0f
        lastT = 0L
        inCorner = false
        cornerMags.clear()
        lastOverAt = 0L
    }
}

