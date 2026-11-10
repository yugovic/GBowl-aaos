package jp.yogilab.marug

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 練習の場。目標Gと、合格に使えるGの上限が変わる。
 * 実車では低いGでしか合格できないようにし、目標を超えたGはほめない（docs/roll-drills.md）。
 */
enum class Venue(val title: String, val holdTarget: Double, val cap: Double?) {
    TOUCH("なぞり練習", 0.30, null),
    SIM("シミュレーター", 0.40, null),
    CAR("実車", 0.20, 0.25)
}

/** ドリル（課題）。既定の回数だけ成功すると合格。レッスンでは回数を変えて使う（Lessons.kt）。 */
enum class Drill(val title: String, val reps: Int = 3) {
    MAP("Gの地図", 4),
    HOLD("一定ホールド"),
    BRAKE("まっすぐブレーキ"),
    ENTRY("進入で転がす"),
    EXIT("立ち上がりで転がす"),
    SWITCH("切り返し"),
    RUN("1本を通して", 1);

    fun goal(v: Venue): String = when (this) {
        MAP -> "指示された向き（制動・右旋回・加速・左旋回）へボールを動かす"
        HOLD -> "${String.format(Locale.US, "%.2f", v.holdTarget)} G の帯に3秒とどまる"
        BRAKE -> "まっすぐ止まる。Gを一定に、最後は滑らかに抜く"
        ENTRY -> "制動から旋回へ、外側の円に沿って転がす"
        EXIT -> "旋回から加速へ、外側の円に沿って転がす"
        SWITCH -> "S字で左右を、真ん中で止まらずにまたぐ"
        RUN -> "切り返しを含む一続きの走行で、受け渡し4回をすべて円弧に"
    }

    val next: Drill? get() = values().getOrNull(ordinal + 1)
}

/**
 * ドリル1つ分の自動判定。1サンプルずつ入れ、試技が終わったサンプルで結果を返す。
 * 一定ホールドとまっすぐブレーキはここで直接判定し、転がし・切り返しは RollAnalyzer の確定コーナーで判定する。
 */
class DrillCoach(val drill: Drill, val venue: Venue, val reps: Int = drill.reps, val label: String = "ドリル") {
    data class Attempt(val passed: Boolean, val note: String)

    var passes = 0
        private set
    var attempts = 0
        private set
    val done: Boolean get() = passes >= reps
    val target: Double get() = venue.holdTarget
    /** いまの試技の進み具合（Gの地図の次の向き、1本を通しての途中経過）。 */
    val prompt: String? get() = when (drill) {
        Drill.MAP -> "次は「${MAP_ORDER[passes % MAP_ORDER.size].first}」へ"
        Drill.RUN -> "円弧 ${runHandOffs.size} / $RUN_HANDOFFS・切り返し ${runReversals} / $RUN_REVERSALS"
        else -> null
    }
    val status: String get() = "$label ${drill.title}  $passes / $reps  ―  ${prompt ?: drill.goal(venue)}"

    private var lastNanos = Long.MIN_VALUE
    private var settled = false
    private var time = 0.0
    private var sx = 0.0
    private var sy = 0.0

    /** corner は RollAnalyzer.feed が確定させたコーナー（そのサンプルでだけ渡す）。 */
    fun feed(s: GSample, corner: RollAnalyzer.Corner? = null): Attempt? {
        if (done) return null
        if (!smooth(s)) return null
        // 始めた瞬間に続いていた操作（前の課題の続きなど）は数えない。一度Gが抜けてから判定する。
        if (!settled) settled = hypot(sx, sy) < TargetBand.ACTIVE_G
        if (!settled && (drill == Drill.MAP || drill == Drill.HOLD || drill == Drill.BRAKE)) return null
        val a = when (drill) {
            Drill.MAP -> map()
            Drill.RUN -> run(corner)
            Drill.HOLD -> hold()
            Drill.BRAKE -> brake()
            Drill.ENTRY -> handOff(corner?.entry, corner)
            Drill.EXIT -> handOff(corner?.exit, corner)
            Drill.SWITCH -> switch(corner)
        } ?: return null
        attempts++
        if (a.passed) passes++
        return a
    }

    private fun smooth(s: GSample): Boolean {
        val gx = s.gx.toDouble(); val gy = s.gy.toDouble()
        if (!gx.isFinite() || !gy.isFinite()) { resumeInput(); return false }
        if (lastNanos == Long.MIN_VALUE) { lastNanos = s.tNanos; sx = gx; sy = gy; return true }
        val dt = (s.tNanos - lastNanos) / 1e9
        if (dt <= 0) return false
        if (dt > MAX_GAP) { resumeInput(); return smooth(s) }
        lastNanos = s.tNanos
        time += dt
        val k = 1.0 - exp(-dt / SMOOTH_TAU)
        sx += (gx - sx) * k
        sy += (gy - sy) * k
        return true
    }

    // ---- Gの地図 ----
    private var mapArmed = true
    private var mapSince = Double.NaN
    private var mapDir = -1

    private fun map(): Attempt? {
        val m = hypot(sx, sy)
        if (!mapArmed) {
            // 1つ答えたら、いったん中心へ戻してから次の向きを数える。
            if (m < TargetBand.ACTIVE_G) mapArmed = true
            return null
        }
        if (m < MAP_LEVEL * target) { mapSince = Double.NaN; mapDir = -1; return null }
        val dir = nearestDirection(atan2(sx, -sy))
        if (dir != mapDir) { mapDir = dir; mapSince = time; return null }
        if (time - mapSince < MAP_HOLD) return null
        mapArmed = false
        mapSince = Double.NaN
        mapDir = -1
        venue.cap?.let { if (m > it) return over(it) }
        val want = MAP_ORDER[passes % MAP_ORDER.size]
        val got = MAP_ORDER[dir]
        val error = abs(wrap(atan2(sx, -sy) - want.second))
        return if (error <= MAP_TOLERANCE) Attempt(true, "${want.first}  OK")
        else Attempt(false, "「${got.first}」へ動かしました。「${want.first}」はボールが${MAP_WHERE[want.first]}")
    }

    private fun nearestDirection(theta: Double): Int =
        MAP_ORDER.indices.minByOrNull { abs(wrap(theta - MAP_ORDER[it].second)) }!!

    private fun wrap(a: Double): Double {
        var d = a
        while (d > PI) d -= 2 * PI
        while (d < -PI) d += 2 * PI
        return d
    }

    // ---- 1本を通して ----
    private val runHandOffs = ArrayList<RollAnalyzer.HandOff>()
    private var runReversals = 0
    private var runLastT = Double.NaN

    private fun run(k: RollAnalyzer.Corner?): Attempt? {
        // コーナーの間が長く空いたら、一続きの走行は終わったとみなして数え直す。
        if (!runLastT.isNaN() && time - runLastT > RUN_GAP && runHandOffs.isNotEmpty()) resetRun()
        if (k == null) return null
        runLastT = time
        venue.cap?.let { cap ->
            if (maxOf(k.peakLateral, k.handOffs.maxOfOrNull { maxOf(it.startMag, it.endMag) } ?: 0.0) > cap) {
                resetRun(); return over(cap)
            }
        }
        k.handOffs.firstOrNull { it.grade != RollAnalyzer.Grade.ARC }?.let { h ->
            resetRun()
            return Attempt(false, "${h.kind.title}が${h.grade.title}（G抜け ${pct(h.dip)}）。最初からもう一度")
        }
        k.reversal?.let { r ->
            if (!r.smooth) { resetRun(); return Attempt(false, "切り返しの真ん中で止まりました（${sec(r.stallSeconds)}秒）。最初からもう一度") }
            runReversals++
        }
        runHandOffs.addAll(k.handOffs)
        if (runHandOffs.size >= RUN_HANDOFFS && runReversals >= RUN_REVERSALS) {
            val dip = runHandOffs.map { it.dip }.average()
            val n = runHandOffs.size
            resetRun()
            // お手本に近いこと: 円弧の中でも、G抜けの平均が小さいこと。
            return if (dip <= RUN_MEAN_DIP) Attempt(true, "受け渡し ${n} 回すべて円弧  平均G抜け ${pct(dip)}")
            else Attempt(false, "すべて円弧ですが、平均G抜け ${pct(dip)}。お手本は ${pct(RUN_MEAN_DIP)} 以下")
        }
        return null
    }

    private fun resetRun() {
        runHandOffs.clear()
        runReversals = 0
    }

    // ---- 一定ホールド ----
    private var armed = true
    private var holdStart = Double.NaN
    private var outSince = Double.NaN
    private val holdMags = ArrayList<Double>()

    private fun hold(): Attempt? {
        val m = hypot(sx, sy)
        if (!armed) {
            // 合格の後は、いったんGを抜いてから次の1回を数える（長い1回を3回と数えない）。
            if (m < TargetBand.ACTIVE_G) armed = true
            return null
        }
        val hi = target + TargetBand.HALF_WIDTH
        val inside = abs(m - target) <= TargetBand.HALF_WIDTH
        if (holdStart.isNaN()) {
            if (inside) { holdStart = time; outSince = Double.NaN; holdMags.clear(); holdMags.add(m) }
            return null
        }
        if (inside) { outSince = Double.NaN; holdMags.add(m) } else if (outSince.isNaN()) outSince = time
        if (!outSince.isNaN() && time - outSince > HOLD_GRACE) {
            val held = outSince - holdStart
            holdStart = Double.NaN
            if (held < HOLD_COUNTS) return null // 帯を通り過ぎただけ
            return Attempt(false, (if (m > hi) "帯より強くなりました" else "帯から落ちました") + "（${sec(held)}秒）")
        }
        if (time - holdStart >= HOLD_SECONDS) {
            holdStart = Double.NaN
            armed = false
            val cv = cv(holdMags)
            return if (cv <= HOLD_CV) Attempt(true, "3秒キープ  ゆらぎ ${f2(cv)}")
            else Attempt(false, "帯の中で揺れています  ゆらぎ ${f2(cv)}")
        }
        return null
    }

    // ---- まっすぐブレーキ ----
    private enum class BrakePhase { IDLE, ON, AFTER }
    private var bp = BrakePhase.IDLE
    private val brakePts = ArrayList<RollAnalyzer.Pt>()
    private var releaseT = 0.0
    private var maxAfter = 0.0

    private fun brake(): Attempt? {
        when (bp) {
            BrakePhase.IDLE -> if (sy <= -BRAKE_ON) {
                bp = BrakePhase.ON
                brakePts.clear()
                brakePts.add(RollAnalyzer.Pt(time, sx, sy))
            }
            BrakePhase.ON -> {
                brakePts.add(RollAnalyzer.Pt(time, sx, sy))
                if (sy > -BRAKE_OFF) { bp = BrakePhase.AFTER; releaseT = time; maxAfter = sy }
                else if (time - brakePts.first().t > BRAKE_MAX) bp = BrakePhase.IDLE
            }
            BrakePhase.AFTER -> {
                // 止まった瞬間の揺り戻し（カックン）は、抜いた直後の前向きのGとして出る。
                maxAfter = max(maxAfter, sy)
                if (time - releaseT >= REBOUND_WINDOW || sy <= -BRAKE_ON) {
                    bp = BrakePhase.IDLE
                    return judgeBrake()
                }
            }
        }
        return null
    }

    private fun judgeBrake(): Attempt? {
        val pts = brakePts
        if (pts.size < 5) return null
        val peak = pts.maxOf { -it.gy }
        if (peak < BRAKE_MIN_PEAK) return null
        if (pts.maxOf { abs(it.gx) } > BRAKE_MAX_LAT) return null // コーナーの手前のブレーキは数えない
        venue.cap?.let { if (peak > it) return over(it) }
        val duration = pts.last().t - pts.first().t
        if (duration < BRAKE_MIN_SECONDS) return Attempt(false, "短いブレーキです（${sec(duration)}秒）。${sec(BRAKE_MIN_SECONDS)}秒以上かけて止まる")
        // 一定区間: 制動Gが初めて頂点の80%に届いてから、最後に80%を下回るまで（途中の揺れも含める）。
        val first = pts.first { -it.gy >= PLATEAU_LEVEL * peak }.t
        val from = pts.last { -it.gy >= PLATEAU_LEVEL * peak }.t
        val plateau = pts.filter { it.t in first..from }
        val cv = cv(plateau.map { -it.gy })
        if (from - first < PLATEAU_MIN) return Attempt(false, "一定に保つ時間が短いです（${sec(from - first)}秒）")
        if (cv > PLATEAU_CV) return Attempt(false, "制動のGが揺れています  ゆらぎ ${f2(cv)}")
        val to = pts.firstOrNull { it.t > from && -it.gy <= RELEASE_LEVEL * peak }?.t ?: releaseT
        val release = to - from
        if (release < RELEASE_MIN) return Attempt(false, "最後にGが急に抜けています（${f2(release)}秒）。止まる直前にブレーキを少し緩める")
        if (maxAfter > REBOUND_G) return Attempt(false, "止まる瞬間に揺り戻し（カックン）があります")
        return Attempt(true, "一定のGから ${sec(release)}秒かけて抜けました")
    }

    // ---- 転がし・切り返し ----
    private fun handOff(h: RollAnalyzer.HandOff?, k: RollAnalyzer.Corner?): Attempt? {
        if (h == null || k == null) return null
        venue.cap?.let { if (maxOf(h.startMag, h.endMag, k.peakLateral) > it) return over(it) }
        return if (h.grade == RollAnalyzer.Grade.ARC) Attempt(true, "円弧  G抜け ${pct(h.dip)}")
        else Attempt(false, "${h.grade.title}  G抜け ${pct(h.dip)}  円弧率 ${pct(h.arcRatio)}")
    }

    private fun switch(k: RollAnalyzer.Corner?): Attempt? {
        val r = k?.reversal ?: return null
        venue.cap?.let { if (max(r.fromPeak, r.toPeak) > it) return over(it) }
        return when {
            r.stallSeconds > RollAnalyzer.STALL_MAX -> Attempt(false, "真ん中で止まっています（${sec(r.stallSeconds)}秒）")
            r.seconds > RollAnalyzer.REVERSAL_MAX -> Attempt(false, "切り返しに時間がかかっています（${sec(r.seconds)}秒）")
            else -> Attempt(true, "${sec(r.seconds)}秒でまたぎました  真ん中 ${sec(r.stallSeconds)}秒")
        }
    }

    private fun over(cap: Double) = Attempt(false, "Gが大きすぎます（${venue.title}は ${f2(cap)} G まで）")

    /** 入力が途切れたら、進行中の試技は捨てる。合格数は残す。 */
    fun resumeInput() {
        lastNanos = Long.MIN_VALUE
        holdStart = Double.NaN
        outSince = Double.NaN
        armed = true
        bp = BrakePhase.IDLE
        mapArmed = true
        mapSince = Double.NaN
        mapDir = -1
        runLastT = Double.NaN
        resetRun()
    }

    private fun cv(v: List<Double>): Double {
        if (v.size < 2) return 0.0
        val mean = v.average()
        if (mean < 1e-6) return 0.0
        return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size) / mean
    }

    private fun sec(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)
    private fun pct(v: Double) = "${(v * 100).toInt()}%"

    companion object {
        /** Gの地図の向き（向き θ = atan2(横G, −前後G)）。この順に1つずつ指示する。 */
        val MAP_ORDER = listOf("制動" to 0.0, "右旋回" to PI / 2, "加速" to PI, "左旋回" to -PI / 2)
        private val MAP_WHERE = mapOf("制動" to "上です", "右旋回" to "左です", "加速" to "下です", "左旋回" to "右です")
        const val MAP_LEVEL = 0.6
        const val MAP_HOLD = 0.3
        const val MAP_TOLERANCE = PI / 7 // ±約26°
        const val RUN_HANDOFFS = 4
        const val RUN_REVERSALS = 1
        const val RUN_GAP = 15.0
        const val RUN_MEAN_DIP = 0.10
        const val SMOOTH_TAU = 0.05
        const val MAX_GAP = 0.5
        // 一定ホールド
        const val HOLD_SECONDS = 3.0
        const val HOLD_GRACE = 0.2
        const val HOLD_COUNTS = 0.8
        const val HOLD_CV = 0.08
        // まっすぐブレーキ
        const val BRAKE_ON = 0.10
        const val BRAKE_OFF = 0.03
        const val BRAKE_MAX = 20.0
        const val BRAKE_MIN_PEAK = 0.12
        const val BRAKE_MAX_LAT = 0.12
        const val BRAKE_MIN_SECONDS = 1.5
        const val PLATEAU_LEVEL = 0.8
        const val PLATEAU_MIN = 0.6
        const val PLATEAU_CV = 0.10
        const val RELEASE_LEVEL = 0.2
        const val RELEASE_MIN = 0.25
        const val REBOUND_WINDOW = 0.5
        const val REBOUND_G = 0.06
    }
}
