package jp.yogilab.marug

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import jp.yogilab.marug.vehicle.Reception
import jp.yogilab.marug.vehicle.VehicleReadout
import java.util.Locale
import kotlin.math.*

/** Resolution-independent dashboard. The marker follows the inertial direction. */
class GBowlView(context: Context) : View(context) {
    private val appName = context.getString(R.string.app_name)
    private data class Point(val x: Float, val y: Float, val time: Long)
    private data class Ripple(val x: Float, val y: Float, val time: Long, val radius: Float)
    private var gx = 0f
    private var gy = 0f
    private var engine: ScoreEngine? = null
    var coach = DriveCoach()
    var progress = CoachProgress()
    private var lastSample = 0L
    private var hasSample = false
    private var lastAccessibility = 0L
    private var lastHistory = 0L
    private var lastRipple = 0L
    private val trail = ArrayDeque<Point>()
    private val history = ArrayDeque<Point>()
    private val ripples = ArrayDeque<Ripple>()
    private var message = ""
    private var messageUntil = 0L
    private var warning = false
    var sourceName = "デモ走行（お手本）"
        set(value) { field = value; invalidate() }
    var demoMode = true
        set(value) { field = value; invalidate() }
    /** なぞり練習中。指で触れた位置が目標のGになる。 */
    var traceMode = false
        set(value) { field = value; invalidate() }
    /** ネットワーク入力（UDP）中。 */
    var netMode = false
        set(value) { field = value; invalidate() }
    internal var vehicleReadout: VehicleReadout? = null
        set(value) { field = value; invalidate() }
    internal var showVehicleDetails = false
        set(value) { field = value; invalidate() }
    /** ボウルの下に出す一言（デモの字幕・練習の案内）。null なら通常の説明。 */
    var caption: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    /** 目標の帯。中心の金色リングを幅のある帯にし、|G| が帯に入っている間だけ光らせる。 */
    var band: TargetBand? = null
    /** なぞり練習のタッチ: (横G, 前後G) または指を離したとき null。 */
    var onTouchG: ((Pair<Double, Double>?) -> Unit)? = null
    var rippleMode = false
        set(value) { field = value; ripples.clear(); lastRipple = 0L; invalidate() }

    private val ink = Color.rgb(240, 243, 237)
    private val muted = Color.rgb(151, 165, 170)
    private val green = Color.rgb(190, 242, 100)
    private val amber = Color.rgb(255, 187, 99)
    private val red = Color.rgb(255, 106, 106)
    private val blue = Color.rgb(135, 211, 239)
    private val grid = Color.rgb(43, 52, 58)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val graphArea = Path()
    private val clip = Path().apply { addCircle(600f, 320f, 158f, Path.Direction.CW) }
    private val background = Paint().apply {
        shader = LinearGradient(0f, 0f, 1200f, 600f,
            Color.rgb(17, 22, 27), Color.rgb(7, 10, 13), Shader.TileMode.CLAMP)
    }
    private val surface = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(600f, 300f, 180f,
            intArrayOf(Color.rgb(24, 33, 38), Color.rgb(9, 14, 18)), null, Shader.TileMode.CLAMP)
    }
    private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val mono = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val dangoColors = intArrayOf(Color.rgb(238, 166, 182), Color.rgb(239, 233, 212), Color.rgb(170, 201, 146))
    private val staleCheck = Runnable {
        contentDescription = "$sourceName。入力を待っています。"
        invalidate()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "$appName（ジーフロー）。Gの動きと走行スコアを表示します。"
    }

    fun update(s: GSample, e: ScoreEngine, ev: ScoreEngine.Event?) {
        gx = s.gx
        gy = s.gy
        engine = e
        val now = SystemClock.uptimeMillis()
        lastSample = now
        hasSample = true
        trail.addLast(Point(gx, gy, now))
        while (trail.isNotEmpty() && now - trail.first().time > 2600) trail.removeFirst()
        if (now - lastHistory >= 100) {
            lastHistory = now
            history.addLast(Point(gx, gy, now))
            while (history.isNotEmpty() && now - history.first().time > 12000) history.removeFirst()
        }
        if (now - lastAccessibility >= 2000) {
            lastAccessibility = now
            contentDescription = "$sourceName。合成G ${fmt(hypot(gx, gy))}。" +
                "独自評価 ${coach.score?.let { String.format(Locale.US, "%.1f", it) } ?: "待機中"}。" +
                "${coach.state.title}。ステージ ${coach.stage}。おだんご ${e.odango}。"
        }
        if (rippleMode && hypot(gx, gy) >= 0.1f && now - lastRipple >= 1400) {
            lastRipple = now
            ripples.addLast(Ripple(gx, gy, now, 24f + 110f * (hypot(gx, gy) / 0.5f).coerceAtMost(1f)))
        }
        when (ev) {
            ScoreEngine.Event.ODANGO -> showMessage("Gボウル課題達成  /  おだんご ×${e.odango}")
            ScoreEngine.Event.OVER_G -> Unit // The reference-G game does not determine coaching quality.
            null -> Unit
        }
        postInvalidateOnAnimation()
        removeCallbacks(staleCheck)
        postDelayed(staleCheck, 1100)
    }

    fun showMessage(value: String, isWarning: Boolean = false) {
        message = value
        warning = isWarning
        messageUntil = SystemClock.uptimeMillis() + 2400
        invalidate()
    }

    fun resetSession() {
        trail.clear()
        history.clear()
        ripples.clear()
        lastHistory = 0L
        lastRipple = 0L
        messageUntil = 0L
        hasSample = false
        gx = 0f
        gy = 0f
        contentDescription = "$sourceName。新しいセッション。入力を待っています。"
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val listener = onTouchG ?: return super.onTouchEvent(e)
        val fit = min(width / 1200f, height / 600f)
        if (fit <= 0f) return false
        val x = (e.x - (width - 1200f * fit) / 2f) / fit
        val y = (e.y - (height - 600f * fit) / 2f) / fit
        val scale = 158f / 0.5f
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (e.actionMasked == MotionEvent.ACTION_DOWN && hypot(x - 600f, y - 320f) > 230f) return false
                // ボールは慣性方向へ動く: 画面の左 = 右旋回（横G 正）、上 = 制動（前後G 負）。
                listener(Pair(-(x - 600f) / scale.toDouble(), (y - 320f) / scale.toDouble()))
                if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                listener(null)
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        removeCallbacks(staleCheck)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        c.drawColor(Color.rgb(7, 10, 13))
        if (width == 0 || height == 0) return
        val fit = min(width / 1200f, height / 600f)
        c.save()
        c.translate((width - 1200f * fit) / 2f, (height - 600f * fit) / 2f)
        c.scale(fit, fit)
        c.drawRect(0f, 0f, 1200f, 600f, background)
        val now = SystemClock.uptimeMillis()
        val live = hasSample && now - lastSample <= 1000
        val mag = hypot(gx, gy)
        val target = band?.target?.toFloat() ?: engine?.targetG ?: 0.3f
        val accent = if (rippleMode) blue else green
        val vehicle = if (netMode) vehicleReadout else null
        if (showVehicleDetails && vehicle != null) {
            drawVehicleDetails(c, vehicle)
            c.restore()
            return
        }
        header(c, live, accent)
        if (vehicle != null) drawVehicleStrip(c, vehicle)
        session(c, accent, live)
        bowl(c, now, live, mag, target, accent)
        telemetry(c, now, live, mag, target, accent)
        if (now < messageUntil) {
            val color = if (warning) red else amber
            panel(c, 358f, 99f, 842f, 139f, Color.rgb(27, 32, 36), color)
            label(c, message, 600f, 125f, 17f, color, center = true)
            postInvalidateOnAnimation()
        }
        c.restore()
    }

    private fun header(c: Canvas, live: Boolean, accent: Int) {
        line(c, 31f, 27f, 31f, 57f, accent, 5f)
        line(c, 42f, 27f, 42f, 57f, accent, 2f)
        label(c, appName, 59f, 55f, if (appName.length > 7) 29f else 39f, ink, numeric = true)
        label(c, "DRIVING DYNAMICS", 230f, 39f, 12f, ink, heavy = true)
        label(c, "PRECISION IN EVERY MOTION", 230f, 58f, 10f, muted)
        label(c, "Gのつながりを、感じよう。", 29f, 82f, 13f, muted)
        panel(c, 842f, 25f, 1055f, 61f, Color.rgb(22, 29, 32), grid)
        fill.color = if (live) accent else amber
        c.drawRect(857f, 39f, 865f, 47f, fill)
        label(c, if (traceMode) "TRACE  /  なぞり練習" else if (netMode) "NET  /  ネットワーク" else if (demoMode) "DEMO  /  お手本走行" else "LIVE  /  実センサー", 876f, 48f, 14f, ink)
        label(c, if (rippleMode) "波紋モード" else "ボールモード", 1170f, 48f, 14f, accent, right = true)
        label(c, if (traceMode) "停車中に・指でボールを転がす" else if (netMode) (if (live) "UDP  /  G 受信中" else "UDP  /  G 待ち受け中") else if (demoMode) "34秒のデモを再生中" else if (live) "センサー入力中" else "センサー入力待ち", 1170f, 79f, 12f, muted, right = true)
        line(c, 28f, 96f, 1172f, 96f, grid)
        line(c, 28f, 96f, 147f, 96f, accent, 2f)
    }

    /** Network-only, deliberately separate from the G ball and score graphs. */
    private fun drawVehicleStrip(c: Canvas, v: VehicleReadout) {
        val color = if (v.snapshot.reception == Reception.LIVE) green else amber
        line(c, 415f, 28f, 415f, 76f, grid, 2f)
        label(c, v.origin, 433f, 43f, 17f, color, heavy = true)
        label(c, v.status, 485f, 43f, 15f, ink)
        label(c, v.coverage, 813f, 43f, 15f, color, right = true, numeric = true)
        if (v.connected) {
            label(c, v.speed, 433f, 74f, 23f, ink, numeric = true)
            label(c, v.gear, 558f, 74f, 23f, color, numeric = true)
            label(c, "燃料  ${v.fuel}", 594f, 73f, 16f, ink)
            label(c, v.range, 813f, 74f, 20f, ink, right = true, numeric = true)
        } else {
            label(c, "表示専用  /  採点はG入力のみ", 433f, 72f, 15f, muted)
        }
    }

    private fun drawVehicleDetails(c: Canvas, v: VehicleReadout) {
        val color = if (v.snapshot.reception == Reception.LIVE) green else amber
        panel(c, 30f, 24f, 112f, 68f, green, green)
        label(c, v.origin, 71f, 55f, 26f, Color.rgb(13, 22, 14), center = true, numeric = true)
        label(c, "Sonnet Drive", 132f, 57f, 33f, ink, numeric = true)
        label(c, "車両信号  /  表示専用", 340f, 54f, 19f, muted)
        label(c, v.status, 1008f, 54f, 22f, color, right = true, heavy = true)
        label(c, v.coverage, 1168f, 57f, 31f, color, right = true, numeric = true)
        line(c, 30f, 90f, 1170f, 90f, grid)
        v.primary.forEachIndexed { i, (title, value) ->
            val x = 32f + i * 289f
            if (i > 0) line(c, x - 18f, 111f, x - 18f, 187f, grid)
            label(c, title, x, 124f, 18f, muted)
            label(c, value, x, 179f, 45f, if (value == "—") muted else ink, numeric = true)
        }
        fun column(x: Float, title: String, note: String, rows: List<Pair<String, String>>) {
            panel(c, x, 210f, x + 369f, 535f)
            line(c, x + 1f, 210f, x + 76f, 210f, blue, 3f)
            label(c, title, x + 20f, 248f, 22f, ink, heavy = true)
            label(c, note, x + 349f, 248f, 15f, blue, right = true)
            val pitch = 258f / rows.size
            rows.forEachIndexed { i, (name, value) ->
                val top = 265f + pitch * i
                val baseline = top + pitch / 2 + 7f
                line(c, x + 20f, top, x + 349f, top, grid)
                label(c, name, x + 20f, baseline, 17f, muted)
                label(c, value, x + 349f, baseline, 22f, if (value == "—") muted else ink,
                    right = true, numeric = true)
            }
        }
        column(30f, "車両状態", "SIM", v.vehicle)
        column(415f, "加速度・角速度", "右  /  前  /  上", v.motion)
        column(800f, "GPS", v.gpsNote, v.gps)
        label(c, "—  未受信・期限切れ・範囲外", 30f, 575f, 16f, muted)
        label(c, "採点はG入力のみ  /  詳細は停車中に確認してください", 1169f, 575f, 16f, muted, right = true)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val v = vehicleReadout ?: return
        if (netMode) info.contentDescription =
            if (showVehicleDetails) v.description else "${info.contentDescription} ${v.summary}"
    }

    private fun coachingColor(live: Boolean): Int = when (if (live) coach.state else DriveCoach.State.WAITING) {
        DriveCoach.State.WAITING -> muted
        DriveCoach.State.MILD -> Color.rgb(108, 219, 157)
        DriveCoach.State.SMART -> Color.rgb(102, 185, 255)
        DriveCoach.State.ROUGH -> ink
    }

    private fun session(c: Canvas, accent: Int, live: Boolean) {
        val e = engine
        val score = coach.score
        val state = if (live) coach.state else DriveCoach.State.WAITING
        val qualityColor = coachingColor(live)
        panel(c, 28f, 116f, 290f, 574f)
        label(c, "01  /  DRIVE COACH", 50f, 148f, 12f, accent, heavy = true)
        label(c, "i-DM参考・G FLOW独自評価", 50f, 175f, 13f, muted)
        label(c, score?.let { String.format(Locale.US, "%.1f", it) } ?: "—", 48f, 245f, 68f, ink, numeric = true)
        label(c, "/ 5.0", 167f, 241f, 24f, muted, numeric = true)
        label(c, if (traceMode) "なぞり練習の評価" else if (netMode) "ネットワーク入力の評価" else if (demoMode) "今回のデモ評価" else "今回の走行評価", 51f, 268f, 12f, muted)
        fill.color = qualityColor
        c.drawRect(50f, 284f, 56f, 308f, fill)
        label(c, state.title, 66f, 305f, 22f, qualityColor, heavy = true)
        label(c, "STAGE ${coach.stage} / 3", 50f, 337f, 15f, ink, heavy = true)
        label(c, if (coach.stage == 3) "最終ステージ" else "昇格 ${progress.streak} / 5", 268f, 337f, 13f, amber, right = true)
        val average = progress.average?.let { String.format(Locale.US, "%.1f", it) } ?: "—"
        label(c, "${if (netMode || traceMode) "練習平均" else if (demoMode) "デモ平均" else "直近平均"} $average  /  ${progress.scores.size}回", 50f, 359f, 13f, muted)
        line(c, 50f, 371f, 268f, 371f, grid)
        label(c, "Gボウル課題", 50f, 402f, 14f, ink)
        label(c, "おだんご ×${e?.odango ?: 0}", 267f, 402f, 13f, ink, right = true)
        line(c, 53f, 423f, 177f, 423f, Color.rgb(157, 138, 99), 2f)
        repeat(6) { i ->
            circle(c, 62f + i * 21f, 423f, 7f, if (i < (e?.odango ?: 0)) dangoColors[i % 3] else grid)
        }
        label(c, "基準Gでの旋回課題・評価点とは別", 50f, 450f, 12f, muted)
        label(c, "COMBO", 50f, 484f, 11f, muted)
        label(c, "BEST", 173f, 484f, 11f, muted)
        label(c, "×${e?.combo ?: 0}", 50f, 517f, 27f, accent, numeric = true)
        label(c, "×${e?.maxCombo ?: 0}", 173f, 517f, 27f, ink, numeric = true)
        label(c, "PEAK", 50f, 553f, 11f, muted)
        label(c, "${fmt(e?.peakG ?: 0f)} G", 268f, 554f, 18f, ink, right = true, numeric = true)
    }

    private fun bowl(c: Canvas, now: Long, live: Boolean, mag: Float, target: Float, accent: Int) {
        val cx = 600f
        val cy = 320f
        val radius = 158f
        val scale = radius / 0.5f
        val color = coachingColor(live)
        // Rectilinear chassis around the circular instrument.
        label(c, "02  /  G VECTOR", 324f, 128f, 11f, muted, heavy = true)
        label(c, "SCALE  0.50 G", 878f, 128f, 11f, muted, right = true)
        for (side in 0..1) {
            val x = if (side == 0) 324f else 878f
            val direction = if (side == 0) 1f else -1f
            line(c, x, 153f, x + direction * 23f, 153f, grid)
            line(c, x, 153f, x, 176f, grid)
            line(c, x, 491f, x + direction * 23f, 491f, grid)
            line(c, x, 468f, x, 491f, grid)
        }
        c.drawCircle(cx, cy, radius + 5f, surface)
        circle(c, cx, cy, radius + 7f, grid, outline = true)
        rect.set(cx - 181f, cy - 181f, cx + 181f, cy + 181f)
        stroke.color = grid
        stroke.strokeWidth = 3f
        c.drawArc(rect, -90f, 360f, false, stroke)
        if (live) {
            stroke.color = color
            c.drawArc(rect, -90f, 360f * (mag / 0.5f).coerceIn(0f, 1f), false, stroke)
        }
        for (i in 0 until 72) {
            val angle = i * Math.PI / 36.0
            val outer = radius + 17f
            val inner = outer - if (i % 6 == 0) 10f else 4f
            line(c, cx + cos(angle).toFloat() * inner, cy + sin(angle).toFloat() * inner,
                cx + cos(angle).toFloat() * outer, cy + sin(angle).toFloat() * outer, if (i % 6 == 0) muted else grid)
        }
        line(c, cx - radius, cy, cx + radius, cy, grid)
        line(c, cx, cy - radius, cx, cy + radius, grid)
        for (i in 1..5) {
            val g = i * 0.1f
            val isTarget = abs(g - target) < 0.011f
            circle(c, cx, cy, g * scale, if (isTarget) amber else grid, outline = true, thickness = if (isTarget) 2f else 1f)
            if (i == 1 || i == 3 || i == 5) label(c, fmt(g),
                cx + g * scale * 0.707f + 4f, cy - g * scale * 0.707f - 5f, 10f, if (isTarget) amber else muted)
        }
        band?.let { b ->
            // 目標の帯: target ± halfWidth の環。帯に乗っている間は明るく光る。
            val inner = ((b.target - b.halfWidth) * scale).toFloat()
            val outer = ((b.target + b.halfWidth) * scale).toFloat()
            val on = live && b.inBand
            stroke.color = (amber and 0x00ffffff) or ((if (on) 0x66 else 0x1f) shl 24)
            stroke.strokeWidth = outer - inner
            c.drawCircle(cx, cy, (inner + outer) / 2f, stroke)
            val edge = (amber and 0x00ffffff) or ((if (on) 0xee else 0x70) shl 24)
            circle(c, cx, cy, inner, edge, outline = true, thickness = if (on) 2f else 1f)
            circle(c, cx, cy, outer, edge, outline = true, thickness = if (on) 2f else 1f)
        }
        label(c, "制動", cx, 128f, 13f, ink, center = true)
        label(c, "加速", cx, 518f, 13f, ink, center = true)
        label(c, "右旋回", 380f, cy + 5f, 13f, ink, center = true)
        label(c, "左旋回", 820f, cy + 5f, 13f, ink, center = true)
        c.save()
        c.clipPath(clip)
        var previous: Point? = null
        for (p in trail) {
            val q = previous
            if (q != null) {
                val alpha = (210f * (1f - (now - p.time) / 2600f)).toInt().coerceIn(0, 210)
                line(c, cx - q.x * scale, cy + q.y * scale, cx - p.x * scale, cy + p.y * scale,
                    (accent and 0x00ffffff) or (alpha shl 24), 3f)
            }
            previous = p
        }
        while (ripples.isNotEmpty() && now - ripples.first().time > 2600) ripples.removeFirst()
        if (rippleMode) {
            for (r in ripples) {
                val progress = ((now - r.time) / 2600f).coerceIn(0f, 1f)
                val alpha = (160 * (1f - progress)).toInt()
                circle(c, cx - r.x * scale, cy + r.y * scale, r.radius * progress,
                    (blue and 0x00ffffff) or (alpha shl 24), outline = true, thickness = 2f - progress)
            }
            if (ripples.isNotEmpty()) postInvalidateOnAnimation()
        }
        c.restore()
        if (live) {
            // Keep the marker inside the scale while retaining the true numeric reading.
            val factor = if (mag > 0.5f) 0.5f / mag else 1f
            val bx = cx - gx * factor * scale
            val by = cy + gy * factor * scale
            val ballColor = if (rippleMode) blue else color
            line(c, cx, cy, bx, by, (ballColor and 0x00ffffff) or 0x55000000)
            circle(c, bx, by, if (rippleMode) 15f else 25f, (ballColor and 0x00ffffff) or 0x18000000)
            circle(c, bx, by, if (rippleMode) 9f else 17f, (ballColor and 0x00ffffff) or 0x88000000.toInt(), outline = true)
            circle(c, bx, by, if (rippleMode) 4f else 10f, ballColor)
            if (!rippleMode) circle(c, bx - 3f, by - 3f, 3f, Color.rgb(224, 255, 244))
        }
        if (live && mag > 0.5f) label(c, "表示範囲 0.50 G 超", 600f, 490f, 12f, red, center = true)
        label(c, if (live) "${fmt(mag)} G" else "— G", 600f, 566f, 52f, if (live) color else muted, center = true, numeric = true)
        line(c, 421f, 546f, 489f, 546f, grid)
        line(c, 711f, 546f, 779f, 546f, grid)
        val note = caption
        if (note != null) label(c, note, 600f, 588f, 15f, amber, center = true)
        else label(c, if (live) "合成G  /  ボールは慣性方向へ" else "入力を待っています", 600f, 586f, 12f, muted, center = true)
    }

    private fun telemetry(c: Canvas, now: Long, live: Boolean, mag: Float, target: Float, accent: Int) {
        panel(c, 910f, 116f, 1172f, 574f)
        label(c, "03  /  TELEMETRY", 932f, 148f, 12f, amber, heavy = true)
        val b = band
        label(c, if (b != null) "目標の帯  ±${fmt(b.halfWidth.toFloat())} G" else "基準G / ボウル課題", 932f, 176f, 14f, ink)
        label(c, "${fmt(target)} G", 932f, 220f, 42f, ink, numeric = true)
        val onBand = live && b?.inBand == true
        if (onBand) label(c, "帯の中", 1150f, 214f, 15f, amber, right = true, heavy = true)
        val status = if (live) String.format(Locale.US, "差  %+.2f G", mag - target) else "入力待ち"
        val color = if (!live) muted else if (onBand) amber else accent
        meter(c, 932f, 237f, 218f, if (live) mag / 0.5f else 0f, color)
        line(c, 932f + 218f * target / 0.5f, 233f, 932f + 218f * target / 0.5f, 248f, amber, 2f)
        label(c, status, 932f, 274f, 16f, color)
        if (b != null) label(c, "保持 ${b.ratio?.let { "${(it * 100).roundToInt()}%" } ?: "—"}", 1150f, 274f, 14f, muted, right = true)
        line(c, 932f, 296f, 1150f, 296f, grid)
        label(c, "G HISTORY", 932f, 325f, 11f, muted)
        label(c, "12秒", 1150f, 325f, 11f, muted, right = true)
        for (i in 0..2) line(c, 932f, 344f + i * 43f, 1150f, 344f + i * 43f, grid)
        for (i in 0..4) line(c, 932f + i * 54.5f, 344f, 932f + i * 54.5f, 430f, Color.rgb(29, 37, 42))
        val targetY = 344f + 86f * (1f - target / 0.5f)
        for (i in 0..21) line(c, 932f + i * 10f, targetY, 936f + i * 10f, targetY, Color.rgb(126, 110, 78))
        path.reset()
        var first = true
        var firstX = 932f
        var lastX = 932f
        for (p in history) {
            val age = now - p.time
            if (age > 12000) continue
            val x = 932f + 218f * (1f - age / 12000f)
            val y = 344f + 86f * (1f - (hypot(p.x, p.y) / 0.5f).coerceIn(0f, 1f))
            if (first) { path.moveTo(x, y); firstX = x; first = false } else path.lineTo(x, y)
            lastX = x
        }
        if (!first) {
            graphArea.set(path)
            graphArea.lineTo(lastX, 430f)
            graphArea.lineTo(firstX, 430f)
            graphArea.close()
            fill.color = (accent and 0x00ffffff) or 0x18000000
            c.drawPath(graphArea, fill)
        }
        stroke.color = accent
        stroke.strokeWidth = 2f
        c.drawPath(path, stroke)
        label(c, "0–0.50 G", 932f, 448f, 10f, muted)
        label(c, "現在", 1150f, 448f, 10f, muted, right = true)
        label(c, "横 G", 932f, 483f, 14f, muted)
        label(c, if (live) String.format(Locale.US, "%+.2f", gx) else "—", 1150f, 484f, 22f, ink, right = true, numeric = true)
        label(c, "前後 G", 932f, 518f, 14f, muted)
        label(c, if (live) String.format(Locale.US, "%+.2f", gy) else "—", 1150f, 519f, 22f, ink, right = true, numeric = true)
        label(c, "青: しなやか / 緑: やさしい / 白: 揺れ", 932f, 553f, 11f, muted)
    }

    private fun fmt(value: Float) = String.format(Locale.US, "%.2f", value)
    private fun label(c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
                      center: Boolean = false, right: Boolean = false, heavy: Boolean = false, numeric: Boolean = false) {
        text.color = color
        text.textSize = size
        text.typeface = if (numeric) mono else if (heavy) bold else sans
        text.textAlign = if (center) Paint.Align.CENTER else if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(value, x, y, text)
    }
    private fun panel(c: Canvas, left: Float, top: Float, right: Float, bottom: Float,
                      color: Int = Color.rgb(17, 23, 28), border: Int = grid) {
        rect.set(left, top, right, bottom)
        fill.color = color
        c.drawRoundRect(rect, 2f, 2f, fill)
        stroke.color = border
        stroke.strokeWidth = 1f
        c.drawRoundRect(rect, 2f, 2f, stroke)
        line(c, left + 1f, top + 1f, left + 33f, top + 1f, muted)
    }
    private fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float = 1f) {
        stroke.color = color
        stroke.strokeWidth = width
        c.drawLine(x1, y1, x2, y2, stroke)
    }
    private fun circle(c: Canvas, x: Float, y: Float, radius: Float, color: Int, outline: Boolean = false, thickness: Float = 1f) {
        val paint = if (outline) stroke else fill
        paint.color = color
        paint.strokeWidth = thickness
        c.drawCircle(x, y, radius, paint)
    }
    private fun meter(c: Canvas, x: Float, y: Float, width: Float, fraction: Float, color: Int) {
        val progress = fraction.coerceIn(0f, 1f) * width
        val step = width / 28f
        for (i in 0 until 28) {
            val start = i * step
            val end = start + step - 2f
            fill.color = grid
            c.drawRect(x + start, y, x + end, y + 7f, fill)
            if (progress > start) {
                fill.color = color
                c.drawRect(x + start, y, x + min(end, progress), y + 7f, fill)
            }
        }
    }
}


