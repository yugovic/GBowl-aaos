package jp.yogilab.marug

import kotlin.math.*

/**
 * 「Gを一定に保つ」「Gを転がす」の計測。DriveCoach（体の揺れ）・ScoreEngine（Gボウル課題）とは別枠。
 *
 * コーナーを横Gで切り出し、前後に広げて次の2つの「受け渡し」を評価する。
 *  - 進入: 制動のGが横Gへ移るところ（制動の終わり → 横Gが頂点の90%に届くまで）
 *  - 立ち上がり: 横Gが加速のGへ移るところ（横Gが頂点の90%を下回る直前 → 加速Gが最大の90%に届くまで）
 *
 * 受け渡しの間に |G| が落ちることを「G抜け」と呼ぶ。入口と出口をつなぐ円弧（半径は向きに応じて
 * 直線補間）を理想とし、G抜けの深さと円弧に沿っていた時間の割合で、円弧 / 近道 / L字 に分ける。
 * 入力は横Gと前後Gだけ。車速・舵角・ペダルは使っていない。閾値はG FLOWの仮置きで docs/roll-metrics.md に記録。
 */
class RollAnalyzer {

    data class Pt(val t: Double, val gx: Double, val gy: Double) {
        val mag: Double get() = hypot(gx, gy)
    }

    enum class Grade(val title: String) {
        ARC("円弧"), SHORTCUT("近道"), DROPPED("L字")
    }

    enum class Kind(val title: String) { ENTRY("進入"), EXIT("立ち上がり") }

    data class HandOff(
        val kind: Kind,
        val startT: Double,
        val endT: Double,
        val startMag: Double,
        val endMag: Double,
        val minMag: Double,
        val dipT: Double,
        /** 1 − min|G| ÷ (入口と出口の|G|の平均)。0 なら抜けなし。 */
        val dip: Double,
        /** 理想の円弧から ±15% 以内にいた時間の割合。 */
        val arcRatio: Double,
        val grade: Grade
    )

    data class Corner(
        val number: Int,
        /** +1 = 右コーナー（横Gが正）、-1 = 左コーナー。 */
        val direction: Int,
        val trace: List<Pt>,
        val peakLateral: Double,
        val apexT: Double,
        val entry: HandOff?,
        val exit: HandOff?,
        /** 入口が切り返し（直前が逆向きのコーナー）だったか。 */
        val entryFromReversal: Boolean,
        /** 出口がそのまま逆向きのコーナーへ続いたか。 */
        val exitToReversal: Boolean,
        val holdSeconds: Double,
        /** 旋回中（頂点90%以上の区間）の |G| の変動係数。1秒未満なら null。 */
        val holdCv: Double?,
        /** |横G| と |前後G| が両方 0.08 G を超えていた時間。 */
        val overlapSeconds: Double,
        /** 入口が切り返しだったときの、またぎ方。 */
        val reversal: Reversal? = null
    ) {
        val directionTitle: String get() = if (direction > 0) "右コーナー" else "左コーナー"
        val holdSteady: Boolean? get() = holdCv?.let { it <= HOLD_CV_STEADY }
        val handOffs: List<HandOff> get() = listOfNotNull(entry, exit)

        /** 停車後に読む一言。いちばん直したいところを1つだけ言う。 */
        val advice: String get() {
            // 形の悪さ → 進入を優先 → G抜けの深さ、の順で1つ選ぶ。
            val worst = handOffs.sortedWith(compareByDescending<HandOff> { it.grade.ordinal }
                .thenBy { it.kind.ordinal }.thenByDescending { it.dip }).firstOrNull()
            return when {
                worst != null && worst.grade == Grade.DROPPED && worst.kind == Kind.ENTRY ->
                    "ブレーキを抜き切ってから曲がっています。少し残したまま舵を足すと、Gがつながります。"
                worst != null && worst.grade == Grade.DROPPED ->
                    "舵を戻し切ってから加速しています。戻しながらアクセルを足すと、Gがつながります。"
                worst != null && worst.grade == Grade.SHORTCUT && worst.kind == Kind.ENTRY ->
                    "制動と旋回は重なっています。ボールを外側の円に沿わせると、さらに滑らかです。"
                worst != null && worst.grade == Grade.SHORTCUT ->
                    "旋回と加速は重なっています。舵を戻す速さとアクセルを足す速さをそろえましょう。"
                holdSteady == false ->
                    "旋回中のGが揺れています。舵とアクセルを一定に保ちましょう。"
                worst != null ->
                    "Gを転がせています。この受け渡しを他のコーナーでも。"
                holdSteady == true ->
                    "旋回中のGを一定に保てています。"
                else -> "短いコーナーです。"
            }
        }
    }

    /**
     * S字の切り返し。前のコーナーの横Gが頂点の90%を下回る直前から、次のコーナーの横Gが頂点の90%に届くまで。
     * stallSeconds は |横G| が 0.08 G 未満（真ん中）にいた時間。
     */
    data class Reversal(
        val startT: Double,
        val endT: Double,
        val stallSeconds: Double,
        val fromPeak: Double,
        val toPeak: Double
    ) {
        val seconds: Double get() = endT - startT
        val smooth: Boolean get() = stallSeconds <= STALL_MAX && seconds <= REVERSAL_MAX
    }

    data class Summary(
        val corners: Int,
        val handOffs: Int,
        val arc: Int,
        val shortcut: Int,
        val dropped: Int,
        val meanDip: Double?,
        val steadyHolds: Int,
        val measuredHolds: Int
    )

    private val buffer = ArrayDeque<Pt>()
    private val finished = ArrayList<Corner>()
    private var count = 0
    private var sx = 0.0
    private var sy = 0.0
    private var lastNanos = Long.MIN_VALUE
    private var time = 0.0
    private var seeded = false

    private enum class Phase { IDLE, TURN, EXIT }
    private var phase = Phase.IDLE
    private var turnStart = 0.0
    private var turnEnd = 0.0
    private var sign = 0
    private var peak = 0.0
    private var prevCornerEnd = Double.NEGATIVE_INFINITY
    private var prevCornerSign = 0
    private var entryFromReversal = false
    private var quietSince = Double.NaN
    // 速報（走行中に音を鳴らすための、受け渡し直後の判定）
    private var peakRef = 0.0
    private var peakT = 0.0
    private var liveEntryDone = false
    private var liveExitDone = false
    private var exitFrom = Double.NaN
    private var accelRef = 0.0
    private var accelT = 0.0
    // 切り返しの計測用に、前のコーナーの終わり方を覚えておく
    private var prevLastHigh = Double.NaN
    private var prevPeak = 0.0

    val corners: List<Corner> get() = finished
    val lastCorner: Corner? get() = finished.lastOrNull()

    /**
     * 受け渡しの速報。横G（進入）または加速G（立ち上がり）が伸びきって 0.3 秒たったサンプルでだけ非null。
     * 計算はコーナー確定時と同じで、Gがその後さらに伸びなければ確定の結果と一致する。
     */
    var live: HandOff? = null
        private set

    /** 1サンプルを入れる。コーナーが確定したサンプルでだけ、そのコーナーを返す。 */
    fun feed(s: GSample): Corner? {
        live = null
        val gx = s.gx.toDouble()
        val gy = s.gy.toDouble()
        if (!gx.isFinite() || !gy.isFinite() || abs(gx) > 3 || abs(gy) > 3) { resumeInput(); return null }
        if (!seeded) {
            seeded = true
            lastNanos = s.tNanos
            sx = gx; sy = gy
            buffer.addLast(Pt(time, sx, sy))
            return null
        }
        val dt = (s.tNanos - lastNanos) / 1e9
        if (dt <= 0.0) return null
        if (dt > MAX_GAP) { resumeInput(); return feed(s) }
        lastNanos = s.tNanos
        time += dt
        val k = 1.0 - exp(-dt / SMOOTH_TAU)
        sx += (gx - sx) * k
        sy += (gy - sy) * k
        val p = Pt(time, sx, sy)
        buffer.addLast(p)
        trim()
        return step(p)
    }

    private fun step(p: Pt): Corner? {
        val lat = p.gx
        when (phase) {
            Phase.IDLE -> if (abs(lat) >= TURN_ON) startTurn(p)
            Phase.TURN -> {
                val v = lat * sign
                if (v > peak) peak = v
                if (v > max(peakRef * (1 + PEAK_RISE), peakRef + 0.003)) { peakRef = v; peakT = p.t }
                if (!liveEntryDone && v >= HIGH * peak && p.t - peakT >= PLATEAU) {
                    liveEntryDone = true
                    val all = buffer.toList()
                    firstHigh(all, peak)?.let { live = entryOf(all, it).handOff }
                }
                if (v < TURN_OFF) {
                    if (p.t - turnStart < MIN_TURN) {
                        phase = Phase.IDLE
                        if (abs(lat) >= TURN_ON) startTurn(p)
                    } else {
                        turnEnd = p.t
                        quietSince = Double.NaN
                        phase = Phase.EXIT
                        // 立ち上がりの速報に備えて、横Gが落ち始めた時刻とそれ以降の加速を拾っておく。
                        val all = buffer.toList()
                        exitFrom = lastHigh(all, peak) ?: Double.NaN
                        val best = all.filter { it.t >= exitFrom }.maxByOrNull { it.gy }
                        accelRef = best?.gy ?: 0.0
                        accelT = best?.t ?: p.t
                    }
                }
                if (p.t - turnStart > MAX_TURN) { phase = Phase.IDLE }
            }
            Phase.EXIT -> {
                if (p.gy > max(accelRef * (1 + PEAK_RISE), accelRef + 0.003)) { accelRef = p.gy; accelT = p.t }
                if (!liveExitDone && !exitFrom.isNaN() && accelRef >= ACCEL_ON && p.t - accelT >= PLATEAU) {
                    liveExitDone = true
                    live = exitOf(buffer.toList(), exitFrom, p.t)
                }
                val nextTurn = abs(lat) >= TURN_ON
                val reversal = nextTurn && sign(lat).toInt() != sign
                if (p.mag >= QUIET) quietSince = Double.NaN else if (quietSince.isNaN()) quietSince = p.t
                // 舵を戻し切ってから加速する（L字）も拾えるよう、静かな状態が続いたときだけ打ち切る。
                val settled = !quietSince.isNaN() && p.t - quietSince >= SETTLE
                if (nextTurn || settled || p.t - turnEnd >= EXIT_WINDOW) {
                    val corner = finish(p.t, reversal)
                    phase = Phase.IDLE
                    if (nextTurn) startTurn(p, fromReversal = reversal)
                    return corner
                }
            }
        }
        return null
    }

    private fun startTurn(p: Pt, fromReversal: Boolean = false) {
        phase = Phase.TURN
        turnStart = p.t
        sign = if (p.gx > 0) 1 else -1
        peak = abs(p.gx)
        peakRef = peak
        peakT = p.t
        liveEntryDone = false
        liveExitDone = false
        exitFrom = Double.NaN
        entryFromReversal = fromReversal ||
            (prevCornerSign == -sign && p.t - prevCornerEnd < 0.5)
    }

    private fun firstHigh(all: List<Pt>, pk: Double) =
        all.firstOrNull { it.t >= turnStart && it.gx * sign >= HIGH * pk }?.t

    private fun lastHigh(all: List<Pt>, pk: Double) =
        all.lastOrNull { it.t >= turnStart && it.t <= turnEnd && it.gx * sign >= HIGH * pk }?.t

    private class EntryResult(val handOff: HandOff?, val windowStart: Double)

    /** 進入: 3秒前まで（前のコーナーの終わりより後）で制動を探す。 */
    private fun entryOf(all: List<Pt>, firstHigh: Double): EntryResult {
        val searchFrom = max(turnStart - ENTRY_LOOKBACK, prevCornerEnd)
        val before = all.filter { it.t > searchFrom && it.t <= firstHigh }
        val brakeMin = before.minByOrNull { it.gy }
        val windowStart = before.firstOrNull()?.t ?: turnStart
        if (!entryFromReversal && brakeMin != null && brakeMin.gy <= -BRAKE_ON) {
            val brakeEnd = before.last { it.t <= firstHigh && it.gy <= HIGH * brakeMin.gy }.t
            return EntryResult(
                measure(Kind.ENTRY, all.filter { it.t in brakeEnd..firstHigh }),
                before.lastOrNull { it.t < brakeMin.t && it.mag < QUIET }?.t ?: windowStart
            )
        }
        return EntryResult(null, before.lastOrNull { it.t < turnStart && it.mag < QUIET }?.t ?: windowStart)
    }

    /** 立ち上がり: 横Gが落ち始めてから endT までで加速を探す。 */
    private fun exitOf(all: List<Pt>, lastHigh: Double, endT: Double): HandOff? {
        val after = all.filter { it.t >= lastHigh && it.t <= endT }
        val accelMax = after.maxByOrNull { it.gy } ?: return null
        if (accelMax.gy < ACCEL_ON) return null
        val accelStart = after.first { it.gy >= HIGH * accelMax.gy }.t
        return measure(Kind.EXIT, all.filter { it.t in lastHigh..accelStart })
    }

    private fun finish(endT: Double, exitToReversal: Boolean): Corner? {
        val all = buffer.toList()
        val firstHigh = firstHigh(all, peak) ?: return null
        val lastHigh = lastHigh(all, peak) ?: return null
        val apex = all.filter { it.t in turnStart..turnEnd }.maxByOrNull { it.gx * sign } ?: return null

        val entryResult = entryOf(all, firstHigh)
        val entry = entryResult.handOff
        val windowStart = entryResult.windowStart
        val exit = if (exitToReversal) null else exitOf(all, lastHigh, endT)

        // 切り返し: 前のコーナーの横Gが落ち始めてから、このコーナーの横Gが伸びきるまで。
        var reversal: Reversal? = null
        if (entryFromReversal && !prevLastHigh.isNaN()) {
            val seg = all.filter { it.t in prevLastHigh..firstHigh }
            if (seg.size >= 3) {
                var stall = 0.0
                for (i in 1 until seg.size) if (abs(seg[i].gx) < STALL_G) stall += seg[i].t - seg[i - 1].t
                reversal = Reversal(prevLastHigh, firstHigh, stall, prevPeak, peak)
            }
        }

        val trace = all.filter { it.t in min(windowStart, reversal?.startT ?: windowStart)..endT }
        val hold = all.filter { it.t in firstHigh..lastHigh }
        val holdSeconds = lastHigh - firstHigh
        val holdCv = if (holdSeconds >= HOLD_MIN && hold.size >= 5) {
            val m = hold.map { it.mag }
            val mean = m.average()
            if (mean > 1e-6) sqrt(m.sumOf { (it - mean) * (it - mean) } / m.size) / mean else null
        } else null
        var overlap = 0.0
        for (i in 1 until trace.size) {
            val q = trace[i]
            if (abs(q.gx) > OVERLAP_G && abs(q.gy) > OVERLAP_G) overlap += q.t - trace[i - 1].t
        }
        count++
        val corner = Corner(
            number = count,
            direction = sign,
            trace = downsample(trace),
            peakLateral = peak,
            apexT = apex.t,
            entry = entry,
            exit = exit,
            entryFromReversal = entryFromReversal,
            exitToReversal = exitToReversal,
            holdSeconds = holdSeconds,
            holdCv = holdCv,
            overlapSeconds = overlap,
            reversal = reversal
        )
        finished.add(corner)
        while (finished.size > MAX_CORNERS) finished.removeAt(0)
        prevCornerEnd = endT
        prevCornerSign = sign
        prevLastHigh = lastHigh
        prevPeak = peak
        return corner
    }

    private fun measure(kind: Kind, seg: List<Pt>): HandOff? {
        if (seg.size < 3 || seg.last().t - seg.first().t < 0.08) return null
        val g0 = seg.first().mag
        val g1 = seg.last().mag
        val ref = (g0 + g1) / 2.0
        if (ref < 1e-6) return null
        val low = seg.minByOrNull { it.mag }!!
        val dip = (1.0 - low.mag / ref).coerceIn(0.0, 1.0)

        // 向き θ = atan2(横G, −前後G)：制動 0°、右旋回 +90°、加速 ±180°。連続になるよう展開する。
        val theta = DoubleArray(seg.size)
        theta[0] = atan2(seg[0].gx, -seg[0].gy)
        for (i in 1 until seg.size) {
            var d = atan2(seg[i].gx, -seg[i].gy) - atan2(seg[i - 1].gx, -seg[i - 1].gy)
            while (d > PI) d -= 2 * PI
            while (d < -PI) d += 2 * PI
            theta[i] = theta[i - 1] + d
        }
        val span = theta.last() - theta.first()
        val duration = seg.last().t - seg.first().t
        var inside = 0.0
        for (i in 1 until seg.size) {
            val u = if (abs(span) > 0.17) ((theta[i] - theta[0]) / span).coerceIn(0.0, 1.0)
                else (seg[i].t - seg[0].t) / duration
            val ideal = g0 + (g1 - g0) * u
            if (abs(seg[i].mag - ideal) <= ARC_TOLERANCE * ideal) inside += seg[i].t - seg[i - 1].t
        }
        val arc = (inside / duration).coerceIn(0.0, 1.0)
        val grade = when {
            dip <= DIP_ARC && arc >= ARC_RATIO_ARC -> Grade.ARC
            dip >= DIP_DROPPED -> Grade.DROPPED
            else -> Grade.SHORTCUT
        }
        return HandOff(kind, seg.first().t, seg.last().t, g0, g1, low.mag, low.t, dip, arc, grade)
    }

    private fun downsample(pts: List<Pt>): List<Pt> {
        if (pts.size <= MAX_TRACE) return pts
        val step = pts.size.toDouble() / MAX_TRACE
        return List(MAX_TRACE) { pts[(it * step).toInt()] } + pts.last()
    }

    private fun trim() {
        val keepFrom = when (phase) {
            Phase.IDLE -> time - BUFFER_SECONDS
            else -> min(time - BUFFER_SECONDS, turnStart - ENTRY_LOOKBACK - 0.5)
        }
        while (buffer.isNotEmpty() && buffer.first().t < keepFrom) buffer.removeFirst()
    }

    fun summary(): Summary {
        val h = finished.flatMap { it.handOffs }
        val holds = finished.mapNotNull { it.holdSteady }
        return Summary(
            corners = finished.size,
            handOffs = h.size,
            arc = h.count { it.grade == Grade.ARC },
            shortcut = h.count { it.grade == Grade.SHORTCUT },
            dropped = h.count { it.grade == Grade.DROPPED },
            meanDip = if (h.isEmpty()) null else h.map { it.dip }.average(),
            steadyHolds = holds.count { it },
            measuredHolds = holds.size
        )
    }

    /** 入力が途切れたら、走りかけのコーナーは捨てる（欠測をまたいで評価しない）。 */
    fun resumeInput() {
        seeded = false
        buffer.clear()
        phase = Phase.IDLE
        prevCornerEnd = Double.NEGATIVE_INFINITY
        prevCornerSign = 0
        entryFromReversal = false
        prevLastHigh = Double.NaN
        live = null
    }

    fun reset() {
        resumeInput()
        finished.clear()
        count = 0
        time = 0.0
    }

    companion object {
        const val SMOOTH_TAU = 0.05
        const val MAX_GAP = 0.5
        const val TURN_ON = 0.15
        const val TURN_OFF = 0.10
        const val MIN_TURN = 0.6
        const val MAX_TURN = 20.0
        const val HIGH = 0.9
        const val BRAKE_ON = 0.10
        const val ACCEL_ON = 0.10
        const val QUIET = 0.06
        const val ENTRY_LOOKBACK = 3.0
        const val EXIT_WINDOW = 2.0
        const val SETTLE = 0.8
        const val HOLD_MIN = 1.0
        const val HOLD_CV_STEADY = 0.08
        const val OVERLAP_G = 0.08
        const val ARC_TOLERANCE = 0.15
        const val DIP_ARC = 0.15
        const val ARC_RATIO_ARC = 0.75
        const val DIP_DROPPED = 0.50
        /** 速報: Gが伸びきった（1%以上伸びなくなった）と見なすまでの時間。 */
        const val PLATEAU = 0.3
        const val PEAK_RISE = 0.01
        const val STALL_G = 0.08
        const val STALL_MAX = 0.40
        const val REVERSAL_MAX = 2.5
        const val BUFFER_SECONDS = 8.0
        const val MAX_TRACE = 240
        const val MAX_CORNERS = 30
    }
}
