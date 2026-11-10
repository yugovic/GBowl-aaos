package jp.yogilab.marug

import android.content.Context
import org.json.JSONArray

/** Only real drives are persisted; demo progress has no reference to this store. */
class CoachHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("g_flow_coach_v1", Context.MODE_PRIVATE)

    fun load(): CoachProgress = try {
        val array = JSONArray(prefs.getString("scores", "[]"))
        CoachProgress(prefs.getInt("stage", 1), prefs.getInt("streak", 0),
            (0 until array.length()).map { array.optDouble(it) }, prefs.getString("lastTripId", "") ?: "")
    } catch (_: RuntimeException) {
        CoachProgress()
    } catch (_: org.json.JSONException) {
        CoachProgress()
    }

    fun save(progress: CoachProgress) {
        prefs.edit()
            .putInt("stage", progress.stage)
            .putInt("streak", progress.streak)
            .putString("scores", JSONArray(progress.scores).toString())
            .putString("lastTripId", progress.lastTripId)
            .apply()
    }
}
