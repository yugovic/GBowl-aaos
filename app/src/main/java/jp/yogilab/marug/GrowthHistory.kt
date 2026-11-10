package jp.yogilab.marug

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** 1回の走行の転がしの結果。「走行終了」で1件ずつ保存し、成長グラフに使う。 */
data class DriveRecord(
    val endMillis: Long,
    val venue: Venue,
    val handOffs: Int,
    val arc: Int,
    val meanDip: Double,
    val meanArcRatio: Double,
    /** 目標の帯の保持率。Gを使っていた時間が短ければ null。 */
    val bandRatio: Double?
) {
    companion object {
        /** 評価した受け渡しが1つもなければ null（保存しない）。 */
        fun of(corners: List<RollAnalyzer.Corner>, venue: Venue, endMillis: Long, bandRatio: Double?): DriveRecord? {
            val h = corners.flatMap { it.handOffs }
            if (h.isEmpty()) return null
            return DriveRecord(endMillis, venue, h.size, h.count { it.grade == RollAnalyzer.Grade.ARC },
                h.map { it.dip }.average(), h.map { it.arcRatio }.average(), bandRatio)
        }
    }
}

/** 週ごとのまとめ。受け渡しの回数で重みをつけた平均。走行のない週は値が null。 */
data class WeekStat(
    val weekStart: LocalDate,
    val drives: Int,
    val handOffs: Int,
    val arcShare: Double?,
    val meanDip: Double?,
    val meanArcRatio: Double?
)

/** 走行記録の履歴。新しいものから MAX_RECORDS 件まで持つ。Android に依存しない（保存は LearningStore）。 */
class GrowthHistory(records: List<DriveRecord> = emptyList()) {
    private val list = records.sortedBy { it.endMillis }.takeLast(MAX_RECORDS).toMutableList()
    val records: List<DriveRecord> get() = list.toList()

    fun add(r: DriveRecord) {
        list.add(r)
        list.sortBy { it.endMillis }
        while (list.size > MAX_RECORDS) list.removeAt(0)
    }

    fun forVenue(v: Venue?): List<DriveRecord> = if (v == null) records else list.filter { it.venue == v }

    /** 今週を含む直近 weeks 週（月曜はじまり）。古い週から順に並べる。 */
    fun weekly(nowMillis: Long, zone: ZoneId, venue: Venue? = null, weeks: Int = 8): List<WeekStat> {
        val thisWeek = weekStart(nowMillis, zone)
        val byWeek = forVenue(venue).groupBy { weekStart(it.endMillis, zone) }
        return (weeks - 1 downTo 0).map { back ->
            val start = thisWeek.minusWeeks(back.toLong())
            val rs = byWeek[start].orEmpty()
            val n = rs.sumOf { it.handOffs }
            WeekStat(
                weekStart = start,
                drives = rs.size,
                handOffs = n,
                arcShare = if (n == 0) null else rs.sumOf { it.arc }.toDouble() / n,
                meanDip = if (n == 0) null else rs.sumOf { it.meanDip * it.handOffs } / n,
                meanArcRatio = if (n == 0) null else rs.sumOf { it.meanArcRatio * it.handOffs } / n
            )
        }
    }

    /** 1行1件の CSV。端末内の保存用。 */
    fun encode(): String = list.joinToString("\n") { r ->
        String.format(Locale.US, "%d,%s,%d,%d,%.4f,%.4f,%s", r.endMillis, r.venue.name, r.handOffs, r.arc,
            r.meanDip, r.meanArcRatio, r.bandRatio?.let { String.format(Locale.US, "%.4f", it) } ?: "")
    }

    companion object {
        const val MAX_RECORDS = 300

        fun weekStart(millis: Long, zone: ZoneId): LocalDate =
            Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

        /** 壊れた行は読み飛ばす。 */
        fun decode(text: String?): GrowthHistory = GrowthHistory(text.orEmpty().lines().mapNotNull { line ->
            val f = line.split(',')
            if (f.size != 7) return@mapNotNull null
            val venue = Venue.values().firstOrNull { it.name == f[1] } ?: return@mapNotNull null
            val end = f[0].toLongOrNull() ?: return@mapNotNull null
            val handOffs = f[2].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val arc = f[3].toIntOrNull()?.coerceIn(0, handOffs) ?: return@mapNotNull null
            val dip = f[4].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
            val arcRatio = f[5].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
            DriveRecord(end, venue, handOffs, arc, dip.coerceIn(0.0, 1.0), arcRatio.coerceIn(0.0, 1.0),
                f[6].toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0))
        })
    }
}
