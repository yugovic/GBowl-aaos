package jp.yogilab.marug

import android.content.Context
import android.graphics.*
import android.view.View
import java.util.Locale
import kotlin.math.*

/**
 * 走行終了後の「コーナーカード」。1コーナーずつ、G‑G 図に理想の円弧とG抜けの印を重ね、
 * |G| の流れ・指標・一言を並べる。描画は 640×400 の設計座標を画面に合わせて拡大縮小する。
 */
class CornerCardView(context: Context) : View(context) {
    private var corners: List<RollAnalyzer.Corner> = emptyList()
    var index = 0
        private set
    var onPageChanged: ((index: Int, count: Int) -> Unit)? = null

    /** ゴースト（薄く重ねる比較の軌跡）。お手本はデモのコーナー、自己ベストはこの走行の同じ向きのコーナーから選ぶ。 */
    enum class Ghost(val title: String) { MODEL("お手本"), BEST("自己ベスト"), NONE("なし") }
    var ghost = Ghost.MODEL
        private set
    /** お手本のコーナー。向きが違えば左右を反転して重ねる。 */
    var model: RollAnalyzer.Corner? = null

    fun cycleGhost(): Ghost {
        ghost = Ghost.values()[(ghost.ordinal + 1) % Ghost.values().size]
        invalidate()
        return ghost
    }

    private val ink = Color.rgb(240, 243, 237)
    private val muted = Color.rgb(151, 165, 170)
    private val grid = Color.rgb(43, 52, 58)
    private val amber = Color.rgb(255, 187, 99)
    private val red = Color.rgb(255, 106, 106)
    private val blue = Color.rgb(102, 185, 255)
    private val hold = Color.rgb(108, 219, 157)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = amber
        pathEffect = DashPathEffect(floatArrayOf(7f, 6f), 0f)
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(70, 226, 234, 238)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val mono = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val path = Path()
    private val rect = RectF()

    fun setCorners(list: List<RollAnalyzer.Corner>) {
        corners = list
        // 直したいところがあるコーナーから見せる。なければ最初のコーナー。
        index = list.indexOfFirst { c -> c.handOffs.any { it.grade != RollAnalyzer.Grade.ARC } }.coerceAtLeast(0)
        changed()
    }

    fun next() { if (index < corners.size - 1) { index++; changed() } }
    fun prev() { if (index > 0) { index--; changed() } }

    private fun changed() {
        contentDescription = corners.getOrNull(index)?.let { describe(it) } ?: EMPTY
        onPageChanged?.invoke(index, corners.size)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (width == 0 || height == 0) return
        val fit = min(width / 640f, height / 400f)
        c.save()
        c.translate((width - 640f * fit) / 2f, (height - 400f * fit) / 2f)
        c.scale(fit, fit)
        rect.set(0f, 0f, 640f, 400f)
        fill.color = Color.rgb(17, 23, 28)
        c.drawRoundRect(rect, 2f, 2f, fill)
        stroke.color = grid; stroke.strokeWidth = 1f
        c.drawRoundRect(rect, 2f, 2f, stroke)
        val corner = corners.getOrNull(index)
        if (corner == null) {
            label(c, "CORNER CARD", 24f, 36f, 12f, amber, heavy = true)
            wrap(c, EMPTY, 24f, 80f, 592f, 17f, muted, 28f)
        } else {
            draw(c, corner)
        }
        c.restore()
    }

    private fun draw(c: Canvas, k: RollAnalyzer.Corner) {
        label(c, "CORNER ${index + 1} / ${corners.size}", 22f, 32f, 12f, amber, heavy = true)
        label(c, k.directionTitle, 150f, 33f, 17f, ink, heavy = true)
        label(c, "ピーク横G ${fmt(k.peakLateral)} G", 618f, 32f, 12f, muted, right = true)

        // ---- G‑G 図 ----
        val cx = 170f; val cy = 222f; val radius = 140f; val s = radius / 0.5f
        for (i in 1..5) circle(c, cx, cy, i * 0.1f * s, if (i == 3) Color.rgb(93, 82, 60) else grid)
        line(c, cx - radius, cy, cx + radius, cy, grid)
        line(c, cx, cy - radius, cx, cy + radius, grid)
        label(c, "制動", cx, cy - radius - 8f, 11f, muted, center = true)
        label(c, "加速", cx, cy + radius + 18f, 11f, muted, center = true)
        label(c, "右", cx - radius - 14f, cy + 4f, 11f, muted, center = true)
        label(c, "左", cx + radius + 14f, cy + 4f, 11f, muted, center = true)
        fun px(p: RollAnalyzer.Pt) = cx - p.gx.toFloat() * s
        fun py(p: RollAnalyzer.Pt) = cy + p.gy.toFloat() * s

        // ゴースト: 大きさ（ピーク横G）をこのコーナーにそろえて、形だけを比べる。
        val (g, ghostNote) = ghostFor(k)
        if (g != null) {
            val f = (k.peakLateral / g.peakLateral).coerceIn(0.3, 3.0)
            val mirror = if (g.direction == k.direction) 1.0 else -1.0
            path.reset()
            g.trace.forEachIndexed { i, p ->
                val x = cx - (p.gx * f * mirror).toFloat() * s
                val y = cy + (p.gy * f).toFloat() * s
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            c.drawPath(path, ghostPaint)
        }
        label(c, ghostNote, 22f, 56f, 11f, if (g != null) Color.rgb(200, 210, 214) else muted)

        // 理想の円弧（半径は入口から出口へ直線補間）
        for (h in k.handOffs) {
            val a = k.trace.minByOrNull { abs(it.t - h.startT) } ?: continue
            val b = k.trace.minByOrNull { abs(it.t - h.endT) } ?: continue
            val t0 = atan2(a.gx, -a.gy)
            var d = atan2(b.gx, -b.gy) - t0
            while (d > PI) d -= 2 * PI
            while (d < -PI) d += 2 * PI
            path.reset()
            for (i in 0..32) {
                val u = i / 32.0
                val r = a.mag + (b.mag - a.mag) * u
                val th = t0 + d * u
                val x = cx - (r * sin(th)).toFloat() * s
                val y = cy + (-r * cos(th)).toFloat() * s
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            c.drawPath(path, dashed)
        }
        // 軌跡: 受け渡しは評価の色、旋回中は緑、それ以外は灰
        for (i in 1 until k.trace.size) {
            val p = k.trace[i - 1]; val q = k.trace[i]
            val color = colorAt(k, q.t)
            line(c, px(p), py(p), px(q), py(q), color, if (color == muted) 2f else 3.5f)
        }
        // G抜けの印（2つが近いときは、ラベルを上下にずらす）
        var lastMark: Pair<Float, Float>? = null
        for (h in k.handOffs) {
            if (h.dip < 0.05) continue
            val p = k.trace.minByOrNull { abs(it.t - h.dipT) } ?: continue
            val col = gradeColor(h.grade)
            val mx = px(p); val my = py(p)
            circle(c, mx, my, 9f, col, thickness = 2.5f)
            val prev = lastMark
            val near = prev != null && hypot(prev.first - mx, prev.second - my) < 36f
            val right = mx < cx
            val ly = if (near) my + 22f else if (h.kind == RollAnalyzer.Kind.ENTRY && k.exit != null) my - 4f else my + 4f
            label(c, "${h.kind.title} G抜け ${pct(h.dip)}", mx + if (right) 14f else -14f, ly, 12f, col, right = !right)
            lastMark = Pair(mx, my)
        }

        // ---- |G| の流れ ----
        val gl = 344f; val gr = 618f; val gt = 66f; val gb = 156f
        label(c, "|G| の流れ", gl, 56f, 11f, muted)
        label(c, "${String.format(Locale.US, "%.1f", k.trace.last().t - k.trace.first().t)} 秒", gr, 56f, 11f, muted, right = true)
        val t0 = k.trace.first().t; val span = (k.trace.last().t - t0).coerceAtLeast(0.1)
        fun tx(t: Double) = gl + ((t - t0) / span).toFloat() * (gr - gl)
        fun gy(m: Double) = gb - (m / 0.5).toFloat().coerceIn(0f, 1f) * (gb - gt)
        for (h in k.handOffs) {
            fill.color = (gradeColor(h.grade) and 0x00ffffff) or 0x26000000
            c.drawRect(tx(h.startT), gt, tx(h.endT), gb, fill)
        }
        line(c, gl, gb, gr, gb, grid)
        line(c, gl, gy(0.3), gr, gy(0.3), Color.rgb(93, 82, 60))
        for (i in 1 until k.trace.size) {
            val p = k.trace[i - 1]; val q = k.trace[i]
            line(c, tx(p.t), gy(p.mag), tx(q.t), gy(q.mag), colorAt(k, q.t), 2f)
        }
        for (h in k.handOffs) if (h.dip >= 0.05) circle(c, tx(h.dipT), gy(h.minMag), 5f, gradeColor(h.grade), thickness = 2f)

        // ---- 指標 ----
        var y = 192f
        row(c, y, "進入", k.entry, when {
            k.entryFromReversal -> "切り返しから（評価なし）"
            else -> "制動なし（評価なし）"
        }); y += 30f
        val holdText = k.holdCv?.let {
            "${if (k.holdSteady == true) "一定" else "揺れ"}  ゆらぎ ${fmt(it)}  ${String.format(Locale.US, "%.1f", k.holdSeconds)}秒"
        } ?: "短い（評価なし）"
        label(c, "旋回中", gl, y, 14f, muted)
        label(c, holdText, gl + 84f, y, 14f, if (k.holdSteady == false) amber else if (k.holdSteady == true) hold else muted, heavy = true)
        y += 30f
        row(c, y, "立ち上がり", k.exit, when {
            k.exitToReversal -> "切り返しへ（評価なし）"
            else -> "加速なし（評価なし）"
        }); y += 26f
        label(c, "制動・加速と旋回の重なり ${String.format(Locale.US, "%.1f", k.overlapSeconds)}秒", gl, y, 12f, muted)
        line(c, gl, y + 14f, gr, y + 14f, grid)
        wrap(c, k.advice, gl, y + 40f, gr - gl, 15f, ink, 22f)
    }

    /** 重ねるゴーストと、その説明。 */
    private fun ghostFor(k: RollAnalyzer.Corner): Pair<RollAnalyzer.Corner?, String> = when (ghost) {
        Ghost.NONE -> Pair(null, "ゴースト なし")
        Ghost.MODEL -> model?.let { Pair(it, "ゴースト お手本（大きさをそろえて表示）") } ?: Pair(null, "ゴースト お手本なし")
        Ghost.BEST -> {
            val best = corners.filter { it.direction == k.direction && it.handOffs.isNotEmpty() }
                .sortedWith(compareByDescending<RollAnalyzer.Corner> { c -> c.handOffs.count { it.grade == RollAnalyzer.Grade.ARC } }
                    .thenBy { c -> c.handOffs.map { it.dip }.average() })
                .firstOrNull()
            when {
                best == null -> Pair(null, "ゴースト 自己ベストなし（同じ向きのコーナーがありません）")
                best === k -> Pair(null, "ゴースト 自己ベスト = このコーナー")
                else -> Pair(best, "ゴースト 自己ベスト（コーナー ${corners.indexOf(best) + 1}）")
            }
        }
    }

    private fun row(c: Canvas, y: Float, title: String, h: RollAnalyzer.HandOff?, none: String) {
        val x = 344f
        label(c, title, x, y, 14f, muted)
        if (h == null) { label(c, none, x + 84f, y, 13f, muted); return }
        label(c, h.grade.title, x + 84f, y, 15f, gradeColor(h.grade), heavy = true)
        label(c, "G抜け ${pct(h.dip)}   円弧率 ${pct(h.arcRatio)}", x + 130f, y, 13f, ink)
    }

    private fun colorAt(k: RollAnalyzer.Corner, t: Double): Int {
        for (h in k.handOffs) if (t >= h.startT && t <= h.endT) return gradeColor(h.grade)
        val e = k.entry?.endT; val x = k.exit?.startT
        val holdFrom = e ?: k.trace.firstOrNull { abs(it.gx) >= RollAnalyzer.HIGH * k.peakLateral }?.t
        val holdTo = x ?: k.trace.lastOrNull { abs(it.gx) >= RollAnalyzer.HIGH * k.peakLateral }?.t
        if (holdFrom != null && holdTo != null && t in holdFrom..holdTo) return hold
        return muted
    }

    private fun gradeColor(g: RollAnalyzer.Grade) = when (g) {
        RollAnalyzer.Grade.ARC -> blue
        RollAnalyzer.Grade.SHORTCUT -> amber
        RollAnalyzer.Grade.DROPPED -> red
    }

    private fun describe(k: RollAnalyzer.Corner): String = buildString {
        append("コーナー ${index + 1} / ${corners.size}、${k.directionTitle}。")
        k.entry?.let { append("進入は${it.grade.title}、G抜け${pct(it.dip)}。") }
        k.exit?.let { append("立ち上がりは${it.grade.title}、G抜け${pct(it.dip)}。") }
        append(k.advice)
    }

    private fun pct(v: Double) = "${(v * 100).roundToInt()}%"
    private fun fmt(v: Double) = String.format(Locale.US, "%.2f", v)

    private fun wrap(c: Canvas, value: String, x: Float, y: Float, width: Float, size: Float, color: Int, leading: Float) {
        text.textSize = size; text.typeface = sans; text.color = color; text.textAlign = Paint.Align.LEFT
        var start = 0; var line = 0
        while (start < value.length && line < 4) {
            val n = text.breakText(value, start, value.length, true, width, null).coerceAtLeast(1)
            c.drawText(value, start, start + n, x, y + line * leading, text)
            start += n; line++
        }
    }

    private fun label(c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
                      center: Boolean = false, right: Boolean = false, heavy: Boolean = false) {
        text.color = color
        text.textSize = size
        text.typeface = if (heavy) bold else if (value.firstOrNull()?.isDigit() == true) mono else sans
        text.textAlign = if (center) Paint.Align.CENTER else if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(value, x, y, text)
    }

    private fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float = 1f) {
        stroke.color = color; stroke.strokeWidth = width
        c.drawLine(x1, y1, x2, y2, stroke)
    }

    private fun circle(c: Canvas, x: Float, y: Float, r: Float, color: Int, thickness: Float = 1f) {
        stroke.color = color; stroke.strokeWidth = thickness
        c.drawCircle(x, y, r, stroke)
    }

    companion object {
        const val EMPTY = "この走行ではコーナーを検出しませんでした。横G 0.15 G 以上のコーナーを走ると、" +
            "ここに1つずつ並び、ブレーキから旋回、旋回から加速へのGのつながり方を振り返れます。"
    }
}
