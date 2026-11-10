package jp.yogilab.marug

import java.util.UUID
import kotlin.math.*

/**
 * Independent IMU adaptation of the concepts in Mazda Technical Review 29 (2011), no.4.
 * Not Mazda's i-DM algorithm or calibration. See docs/idm-coaching.md for all differences.
 * G magnitude and the G-bowl target do NOT enter the penalty calculation.
 */
class DriveCoach(val stage: Int = 1) {
    init { require(stage in 1..3) }

    enum class State(val title: String) {
        WAITING("評価待ち"), MILD("やさしい"), SMART("しなやか"), ROUGH("揺れが大きい")
    }
    enum class Operation(val title: String) {
        ACCELERATION("加速"), BRAKING("減速"), STEERING("旋回")
    }
    data class Summary(
        val id: String,
        val stage: Int,
        val score: Double?,
        val evaluatedSeconds: Double,
        val changes: Int,
        val smartSeconds: Double,
        val roughSeconds: Double,
        val frequentChanges: Int,
        val operationScores: Map<Operation, Double?>,
        val advice: String
    ) {
        val eligible: Boolean get() = score != null && evaluatedSeconds >= 30.0 && changes >= 2
    }

    private class Totals {
        var seconds = 0.0
        var smart = 0.0
        var rough = 0.0
        var frequent = 0
        fun score(): Double? = if (seconds < 3.0) null else
            (3.0 + 2.0 * smart / seconds - 3.0 * rough / seconds -
                min(1.0, frequent * 0.12)).coerceIn(0.0, 5.0)
    }

    // G FLOW tuning, not Mazda parameters: normalized displacement q has units of G.
    // q'' + 2*zeta*omega*q' + omega^2*q = omega^2*inputG.
    private class Axis {
        var g = 0.0
        var q = 0.0
        var v = 0.0
        var jerk = 0.0
        var low = 0.0
        var high = 0.0
        var heldSeconds = 0.0
        var lastCrossTime = Double.NaN
        var lastCrossVelocity = 0.0
        var pulseSign = 0
        var lastPulseTime = -10.0
        val pulses = ArrayDeque<Double>()
        var delta = 0.0
        var overshootIndex: Double? = null
        var newPulse = false
        var frequentPulse = false

        fun seed(value: Double) {
            g = value; q = value; v = 0.0; jerk = 0.0
            low = value; high = value; heldSeconds = 0.0
            lastCrossTime = Double.NaN; lastCrossVelocity = 0.0
            pulseSign = 0; lastPulseTime = -10.0; pulses.clear()
            delta = 0.0; overshootIndex = null; newPulse = false; frequentPulse = false
        }

        fun step(input: Double, dt: Double, time: Double, stage: Int) {
            overshootIndex = null; newPulse = false; frequentPulse = false
            val oldG = g
            g += (input - g) * (1.0 - exp(-dt / 0.08))
            jerk += ((g - oldG) / dt - jerk) * (1.0 - exp(-dt / 0.10))
            low = min(low, g); high = max(high, g)
            heldSeconds = if (abs(g) >= 0.12 && abs(jerk) < 0.15 / (1.0 + (stage - 1) * 0.2))
                heldSeconds + dt else 0.0

            // Count threshold entries/sign reversals, not every sample above a threshold.
            val direction = if (jerk > 0.18) 1 else if (jerk < -0.18) -1 else 0
            if (abs(jerk) < 0.07) pulseSign = 0
            if (direction != 0 && direction != pulseSign && time - lastPulseTime >= 0.30) {
                pulseSign = direction; lastPulseTime = time
                pulses.addLast(time); newPulse = true
            }
            while (pulses.isNotEmpty() && time - pulses.first() > 5.0) pulses.removeFirst()
            frequentPulse = newPulse && pulses.size >= 3

            // RK4 at <=10 ms with linearly interpolated forcing makes the model rate-independent.
            val n = ceil(dt / 0.01).toInt().coerceAtLeast(1)
            val h = dt / n
            for (i in 0 until n) {
                val a0 = oldG + (g - oldG) * i / n
                val am = oldG + (g - oldG) * (i + 0.5) / n
                val a1 = oldG + (g - oldG) * (i + 1.0) / n
                val q0 = q
                val v0 = v
                val k1q = v
                val k1v = acceleration(q, v, a0)
                val k2q = v + k1v * h / 2
                val k2v = acceleration(q + k1q * h / 2, k2q, am)
                val k3q = v + k2v * h / 2
                val k3v = acceleration(q + k2q * h / 2, k3q, am)
                val k4q = v + k3v * h
                val k4v = acceleration(q + k3q * h, k4q, a1)
                q += h * (k1q + 2 * k2q + 2 * k3q + k4q) / 6
                v += h * (k1v + 2 * k2v + 2 * k3v + k4v) / 6
                val before = q0 - a0
                val after = q - a1
                if (before * after < 0.0 && high - low >= 0.025) {
                    val fraction = abs(before) / (abs(before) + abs(after))
                    val crossingV = v0 + (v - v0) * fraction
                    val crossingTime = time - dt + (i + fraction) * h
                    val elapsed = crossingTime - lastCrossTime
                    // Approximate free-decay residual subtraction; not Mazda's proprietary correction.
                    val residual = if (elapsed.isFinite()) lastCrossVelocity * exp(-ZETA * OMEGA * elapsed) *
                        (cos(DAMPED * elapsed) - ZETA * OMEGA / DAMPED * sin(DAMPED * elapsed)) else 0.0
                    delta = high - low
                    // A noise floor avoids magnifying tiny road-noise crossings into rough maneuvers.
                    val ratio = (crossingV - residual) / (OMEGA * sqrt(delta * delta + 0.12 * 0.12))
                    overshootIndex = max(overshootIndex ?: 0.0, ratio * ratio)
                    lastCrossVelocity = crossingV; lastCrossTime = crossingTime
                    low = a1; high = a1
                }
            }
        }

        private fun acceleration(position: Double, velocity: Double, input: Double) =
            OMEGA * OMEGA * (input - position) - 2.0 * ZETA * OMEGA * velocity

        companion object {
            private const val ZETA = 0.35
            private val OMEGA = 2.0 * PI * 1.2
            private val DAMPED = OMEGA * sqrt(1.0 - ZETA * ZETA)
        }
    }

    private val id = UUID.randomUUID().toString()
    private val lateral = Axis()
    private val longitudinal = Axis()
    private val totals = Totals()
    private val byOperation = Operation.entries.associateWith { Totals() }
    private var lastNanos: Long? = null
    private var time = 0.0
    private var roughUntil = 0.0
    private var smartUntil = 0.0
    private var warmupUntil = 0.0
    private var lastLongitudinalOperation = Operation.ACCELERATION
    var state = State.WAITING
        private set
    var changes = 0
        private set
    var overshootIndex = 0.0
        private set
    val score: Double? get() = totals.score()
    val evaluatedSeconds: Double get() = totals.seconds
    val frequentChanges: Int get() = totals.frequent
    val smartSeconds: Double get() = totals.smart
    val roughSeconds: Double get() = totals.rough
    private val roughThreshold get() = when (stage) { 1 -> 0.065; 2 -> 0.050; else -> 0.038 }

    fun feed(s: GSample) {
        if (!s.gx.isFinite() || !s.gy.isFinite() || abs(s.gx) > 3f || abs(s.gy) > 3f) {
            resumeInput(); return
        }
        val previous = lastNanos
        if (previous != null && s.tNanos <= previous) return // Ignore duplicate/reordered samples.
        val dt = if (previous == null) 0.0 else (s.tNanos - previous) / 1e9
        lastNanos = s.tNanos
        if (previous == null || dt > 0.5) {
            lateral.seed(s.gx.toDouble()); longitudinal.seed(s.gy.toDouble())
            roughUntil = 0.0; smartUntil = 0.0; warmupUntil = time + 0.5
            state = State.WAITING; overshootIndex = 0.0
            return
        }
        time += dt
        lateral.step(s.gx.toDouble(), dt, time, stage)
        longitudinal.step(s.gy.toDouble(), dt, time, stage)
        if (abs(longitudinal.g) > 0.04) lastLongitudinalOperation =
            if (longitudinal.g >= 0) Operation.ACCELERATION else Operation.BRAKING

        fun observe(axis: Axis, operation: Operation) {
            val index = axis.overshootIndex
            if (index != null) {
                overshootIndex = index
                if (index > roughThreshold) roughUntil = time + 1.2
                else if (axis.delta >= 0.08) smartUntil = time + 1.2
            }
            if (axis.newPulse) changes++
            if (axis.frequentPulse) {
                totals.frequent++
                byOperation.getValue(operation).frequent++
            }
        }
        observe(lateral, Operation.STEERING)
        observe(longitudinal, lastLongitudinalOperation)
        val active = hypot(lateral.g, longitudinal.g) >= 0.04 ||
            hypot(lateral.jerk, longitudinal.jerk) >= 0.08 || time < roughUntil || time < smartUntil
        state = when {
            time < warmupUntil || !active -> State.WAITING
            time < roughUntil -> State.ROUGH
            time < smartUntil || lateral.heldSeconds >= 0.8 || longitudinal.heldSeconds >= 0.8 -> State.SMART
            else -> State.MILD
        }
        if (state == State.WAITING) return
        val operation = if (abs(lateral.g) + abs(lateral.jerk) * 0.2 >
            abs(longitudinal.g) + abs(longitudinal.jerk) * 0.2) Operation.STEERING else lastLongitudinalOperation
        for (bucket in arrayOf(totals, byOperation.getValue(operation))) {
            bucket.seconds += dt
            if (state == State.SMART) bucket.smart += dt
            if (state == State.ROUGH) bucket.rough += dt
        }
    }

    /** Break temporal continuity after pause, calibration, or invalid data; retain earned totals. */
    fun resumeInput() {
        lastNanos = null
        state = State.WAITING
        roughUntil = 0.0; smartUntil = 0.0
    }

    fun summary(): Summary {
        val scores = byOperation.mapValues { it.value.score() }
        val weakest = scores.filterValues { it != null }.minByOrNull { it.value!! }?.key
        val advice = when {
            score == null -> "操作データが集まると評価を表示します。"
            frequentChanges > 0 -> "細かな操作の繰り返しを減らすと、Gのつながりが整います。"
            roughSeconds > 0 && weakest != null -> "${weakest.title}の始めと終わりを穏やかにつないでみましょう。"
            else -> "穏やかなGのつながりを保てています。道路状況に合わせて続けましょう。"
        }
        return Summary(id, stage, score, evaluatedSeconds, changes, smartSeconds, roughSeconds,
            frequentChanges, scores, advice)
    }
}
