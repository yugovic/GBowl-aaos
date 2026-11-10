package jp.yogilab.marug

import android.content.Context
import android.graphics.*
import android.view.View
import java.text.SimpleDateFormat
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 成長グラフ。週ごとの「円弧の割合」と「平均G抜け」、レッスンの進み具合、直近の走行を1枚に並べる。
 * 960×480 の設計座標を画面に合わせて拡大縮小する。
 */
class GrowthView(context: Context) : View(context) {
    private var weeks: List<WeekStat> = emptyList()
    private var recent: List<DriveRecord> = emptyList()
    /** 直近の走行の日時の文字列（描画のたびに作らない）。 */
    private var recentLabels: List<String> = emptyList()
    private var lessons = LessonProgress()
    private var venue = Venue.TOUCH

    private val ink = Color.rgb(240, 243, 237)
    private val muted = Color.rgb(151, 165, 170)
    private val grid = Color.rgb(43, 52, 58)
    private val amber = Color.rgb(255, 187, 99)
    private val blue = Color.rgb(102, 185, 255)
    private val red = Color.rgb(255, 106, 106)
    private val green = Color.rgb(108, 219, 157)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.rgb(126, 110, 78)
        pathEffect = DashPathEffect(floatArrayOf(6f, 5f), 0f)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val rect = RectF()
    private val path = Path()
    private val dayFmt = DateTimeFormatter.ofPattern("M/d")

    fun setData(weeks: List<WeekStat>, recent: List<DriveRecord>, lessons: LessonProgress, venue: Venue) {
        this.weeks = weeks
        this.recent = recent.takeLast(6).reversed()
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        recentLabels = this.recent.map { fmt.format(Date(it.endMillis)) }
        this.lessons = lessons
        this.venue = venue
        contentDescription = describe()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (width == 0 || height == 0) return
        val fit = min(width / 960f, height / 480f)
        c.save()
        c.translate((width - 960f * fit) / 2f, (height - 480f * fit) / 2f)
        c.scale(fit, fit)
        rect.set(0f, 0f, 960f, 480f)
        fill.color = Color.rgb(17, 23, 28)
        c.drawRoundRect(rect, 2f, 2f, fill)
        stroke.color = grid; stroke.strokeWidth = 1f
        c.drawRoundRect(rect, 2f, 2f, stroke)

        val drives = weeks.sumOf { it.drives }
        label(c, "GROWTH  /  ${venue.title}", 24f, 34f, 13f, amber, heavy = true)
        label(c, "直近${weeks.size}週  走行 ${drives}回・受け渡し ${weeks.sumOf { it.handOffs }}回", 600f, 34f, 12f, muted, right = true)
        chart(c, top = 58f, bottom = 236f, title = "円弧の割合", max = 1.0, good = "高いほどよい", values = weeks.map { it.arcShare }, color = blue, bars = true)
        chart(c, top = 278f, bottom = 456f, title = "平均G抜け", max = 0.5, good = "低いほどよい（円弧の目安 15%）", values = weeks.map { it.meanDip }, color = red, bars = false, ref = RollAnalyzer.DIP_ARC)
        if (drives == 0) label(c, "まだ記録がありません。走行終了で、受け渡しのあった走行を1件ずつ記録します。", 312f, 150f, 14f, muted, center = true)

        // ---- レッスン ----
        val x = 640f
        stroke.color = grid
        c.drawLine(x - 16f, 24f, x - 16f, 456f, stroke)
        label(c, "LESSONS", x, 34f, 13f, amber, heavy = true)
        label(c, "${lessons.cleared(venue)} / ${Lesson.values().size} クリア", 936f, 34f, 12f, muted, right = true)
        var y = 66f
        for (l in Lesson.values()) {
            val (mark, color) = when {
                lessons.isCleared(venue, l) -> "✓" to green
                lessons.isUnlocked(venue, l) -> "▶" to amber
                else -> "・" to grid
            }
            label(c, mark, x, y, 15f, color, heavy = true)
            label(c, "Lv${l.level}  ${l.title}", x + 26f, y, 15f, if (lessons.isUnlocked(venue, l)) ink else muted, heavy = lessons.isUnlocked(venue, l))
            y += 30f
        }

        // ---- 直近の走行 ----
        y += 12f
        label(c, "RECENT", x, y, 13f, amber, heavy = true)
        y += 28f
        if (recent.isEmpty()) label(c, "記録なし", x, y, 13f, muted)
        recent.forEachIndexed { i, r ->
            label(c, recentLabels[i], x, y, 13f, muted)
            label(c, "円弧 ${r.arc}/${r.handOffs}", x + 104f, y, 13f, if (r.arc == r.handOffs) blue else ink)
            label(c, "G抜け ${pct(r.meanDip)}", 936f, y, 13f, ink, right = true)
            y += 25f
        }
        c.restore()
    }

    private fun chart(c: Canvas, top: Float, bottom: Float, title: String, max: Double, good: String,
                      values: List<Double?>, color: Int, bars: Boolean, ref: Double? = null) {
        val left = 64f; val right = 600f
        val plotTop = top + 26f; val plotBottom = bottom - 24f
        label(c, title, 24f, top + 12f, 14f, ink, heavy = true)
        label(c, good, right, top + 12f, 11f, muted, right = true)
        fun yOf(v: Double) = plotBottom - (v / max).toFloat().coerceIn(0f, 1f) * (plotBottom - plotTop)
        for (i in 0..2) {
            val v = max * i / 2
            stroke.color = grid; stroke.strokeWidth = 1f
            c.drawLine(left, yOf(v), right, yOf(v), stroke)
            label(c, pct(v), left - 8f, yOf(v) + 4f, 10f, muted, right = true)
        }
        ref?.let { c.drawLine(left, yOf(it), right, yOf(it), dashed) }
        if (values.isEmpty()) return
        val step = (right - left) / values.size
        path.reset()
        var started = false
        values.forEachIndexed { i, v ->
            val cx = left + step * (i + 0.5f)
            weeks.getOrNull(i)?.let { label(c, it.weekStart.format(dayFmt), cx, bottom - 6f, 10f, muted, center = true) }
            if (v == null) { started = false; return@forEachIndexed }
            if (bars) {
                fill.color = (color and 0x00ffffff) or 0xb0000000.toInt()
                c.drawRect(cx - step * 0.28f, yOf(v), cx + step * 0.28f, plotBottom, fill)
            } else {
                if (!started) path.moveTo(cx, yOf(v)) else path.lineTo(cx, yOf(v))
                started = true
                fill.color = color
                c.drawCircle(cx, yOf(v), 4.5f, fill)
            }
            label(c, pct(v), cx, yOf(v) - 8f, 11f, ink, center = true)
        }
        if (!bars) {
            stroke.color = color; stroke.strokeWidth = 2.5f
            c.drawPath(path, stroke)
        }
    }

    private fun describe(): String {
        val last = weeks.lastOrNull { it.drives > 0 }
        return "成長グラフ、${venue.title}。" + (last?.let {
            "最近の週は走行${it.drives}回、円弧の割合${pct(it.arcShare ?: 0.0)}、平均G抜け${pct(it.meanDip ?: 0.0)}。"
        } ?: "記録はまだありません。") + "レッスンは${lessons.cleared(venue)}つクリア。"
    }

    private fun pct(v: Double) = "${(v * 100).roundToInt()}%"

    private fun label(c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
                      center: Boolean = false, right: Boolean = false, heavy: Boolean = false) {
        text.color = color
        text.textSize = size
        text.typeface = if (heavy) bold else sans
        text.textAlign = if (center) Paint.Align.CENTER else if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(value, x, y, text)
    }
}
