package jp.yogilab.marug

import android.content.Context

/**
 * レッスンの進み具合と、走行ごとの転がしの記録を端末に保存する。
 * デモ走行は保存しない（呼び出し側で除く）。
 */
class LearningStore(context: Context) {
    private val prefs = context.getSharedPreferences("g_flow_learning_v1", Context.MODE_PRIVATE)

    fun loadLessons(): LessonProgress = LessonProgress.decode(prefs.getString("lessons", ""))
    fun saveLessons(p: LessonProgress) { prefs.edit().putString("lessons", p.encode()).apply() }

    fun loadHistory(): GrowthHistory = GrowthHistory.decode(prefs.getString("history", ""))
    fun saveHistory(h: GrowthHistory) { prefs.edit().putString("history", h.encode()).apply() }
}
