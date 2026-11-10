package jp.yogilab.marug

/**
 * レッスン Lv1〜6（docs/learning-update-2026-11-06.html の「学びの段取り」）。
 * 中身はドリルで、回数だけレッスン用に変える。前のレッスンをクリアすると次が開く。
 * 練習の場所（なぞり練習・シミュレーター・実車）ごとに、別々に進み具合を持つ。
 */
enum class Lesson(val level: Int, val title: String, val drill: Drill, val reps: Int) {
    L1(1, "Gの地図を読む", Drill.MAP, 4),
    L2(2, "一定に保つ", Drill.HOLD, 3),
    L3(3, "まっすぐブレーキ", Drill.BRAKE, 3),
    L4(4, "進入で転がす", Drill.ENTRY, 5),
    L5(5, "立ち上がりで転がす", Drill.EXIT, 5),
    L6(6, "1本を通して", Drill.RUN, 1);

    val next: Lesson? get() = values().getOrNull(ordinal + 1)

    fun coach(venue: Venue) = DrillCoach(drill, venue, reps, "レッスン Lv$level")

    companion object {
        fun of(level: Int): Lesson? = values().firstOrNull { it.level == level }
    }
}

/** 場所ごとの「クリアした最高レベル」。Android に依存しない（保存は LearningStore）。 */
class LessonProgress(cleared: Map<Venue, Int> = emptyMap()) {
    private val best = HashMap<Venue, Int>().apply {
        for ((v, n) in cleared) put(v, n.coerceIn(0, Lesson.values().size))
    }

    fun cleared(v: Venue): Int = best[v] ?: 0
    fun isCleared(v: Venue, l: Lesson) = l.level <= cleared(v)
    /** 前のレッスンまでクリアしていれば開いている。 */
    fun isUnlocked(v: Venue, l: Lesson) = l.level <= cleared(v) + 1
    /** いま挑戦するレッスン。全部クリアしていれば null。 */
    fun current(v: Venue): Lesson? = Lesson.of(cleared(v) + 1)

    /** 合格を記録する。初めてクリアしたときだけ true。開いていないレッスンは記録しない。 */
    fun record(v: Venue, l: Lesson): Boolean {
        if (!isUnlocked(v, l) || isCleared(v, l)) return false
        best[v] = l.level
        return true
    }

    /** "TOUCH=2;SIM=0;CAR=1" の形。 */
    fun encode(): String = Venue.values().joinToString(";") { "${it.name}=${cleared(it)}" }

    companion object {
        fun decode(text: String?): LessonProgress {
            val map = HashMap<Venue, Int>()
            for (part in text.orEmpty().split(';')) {
                val kv = part.split('=')
                if (kv.size != 2) continue
                val v = Venue.values().firstOrNull { it.name == kv[0].trim() } ?: continue
                val n = kv[1].trim().toIntOrNull() ?: continue
                map[v] = n
            }
            return LessonProgress(map)
        }
    }
}
