package jp.yogilab.marug

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * 目標の帯。|G| が target ± halfWidth に入っているかと、Gを使っていた時間（|G| ≥ 0.12 G）のうち
 * 帯の中にいた割合（帯の保持率）を数える。ボウルの帯表示と振り返りに使う。
 */
class TargetBand(target: Double = 0.30, val halfWidth: Double = HALF_WIDTH) {
    var target = target
    var inBand = false
        private set
    var activeSeconds = 0.0
        private set
    var insideSeconds = 0.0
        private set
    /** 帯の保持率。Gを使っていた時間が1秒未満なら null。 */
    val ratio: Double? get() = if (activeSeconds >= MIN_ACTIVE) insideSeconds / activeSeconds else null
    private var lastNanos = Long.MIN_VALUE

    fun feed(s: GSample): Boolean {
        val m = hypot(s.gx, s.gy).toDouble()
        inBand = abs(m - target) <= halfWidth
        if (lastNanos != Long.MIN_VALUE) {
            val dt = (s.tNanos - lastNanos) / 1e9
            if (dt > 0 && dt <= MAX_GAP && m >= ACTIVE_G) {
                activeSeconds += dt
                if (inBand) insideSeconds += dt
            }
        }
        lastNanos = s.tNanos
        return inBand
    }

    fun resumeInput() {
        lastNanos = Long.MIN_VALUE
        inBand = false
    }

    fun reset() {
        resumeInput()
        activeSeconds = 0.0
        insideSeconds = 0.0
    }

    companion object {
        const val HALF_WIDTH = 0.03
        const val ACTIVE_G = 0.12
        const val MIN_ACTIVE = 1.0
        const val MAX_GAP = 0.5
    }
}

/**
 * 音の「谷」。直近 0.7 秒の |G| の最大値に対して、いまの |G| がどれだけ落ちているか（0..1）。
 * 受け渡しでGが抜けると深くなり、音量をさらに沈める。Gを保ったまま転がすと谷はほぼ出ない。
 */
class GValley {
    private val recent = ArrayDeque<Pair<Double, Double>>() // (時刻, |G|) の単調減少列 = 窓内の最大値
    private var lastNanos = Long.MIN_VALUE
    private var time = 0.0
    private var m = 0.0
    var depth = 0.0
        private set

    fun feed(s: GSample): Double {
        val raw = hypot(s.gx, s.gy).toDouble()
        if (!raw.isFinite()) { reset(); return 0.0 }
        if (lastNanos == Long.MIN_VALUE) {
            lastNanos = s.tNanos
            m = raw
        } else {
            val dt = (s.tNanos - lastNanos) / 1e9
            if (dt <= 0) return depth
            if (dt > TargetBand.MAX_GAP) { reset(); return feed(s) }
            lastNanos = s.tNanos
            time += dt
            m += (raw - m) * (1.0 - exp(-dt / SMOOTH_TAU))
        }
        while (recent.isNotEmpty() && recent.last().second <= m) recent.removeLast()
        recent.addLast(time to m)
        while (recent.first().first < time - WINDOW) recent.removeFirst()
        val ref = recent.first().second
        depth = if (ref >= MIN_REF) (1.0 - m / ref).coerceIn(0.0, 1.0) else 0.0
        return depth
    }

    fun reset() {
        recent.clear()
        lastNanos = Long.MIN_VALUE
        time = 0.0
        m = 0.0
        depth = 0.0
    }

    companion object {
        const val WINDOW = 0.7
        const val MIN_REF = 0.15
        const val SMOOTH_TAU = 0.05
        const val GAIN = 1.4

        /** 谷の深さに応じた音量の倍率。22%の谷で約0.7倍、70%以上で無音。 */
        fun gain(depth: Double): Double = (1.0 - GAIN * depth).coerceIn(0.0, 1.0)
    }
}
