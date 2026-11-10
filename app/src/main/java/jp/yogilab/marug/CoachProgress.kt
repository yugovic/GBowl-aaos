package jp.yogilab.marug

/** A separately maintained rolling history for one input source. No Android dependencies. */
class CoachProgress(
    stage: Int = 1,
    streak: Int = 0,
    scores: List<Double> = emptyList(),
    lastTripId: String = ""
) {
    var stage = stage.coerceIn(1, 3)
        private set
    var streak = streak.coerceIn(0, 4)
        private set
    private val history = scores.filter { it.isFinite() && it in 0.0..5.0 }.takeLast(10).toMutableList()
    var lastTripId = lastTripId
        private set
    val scores: List<Double> get() = history.toList()
    val average: Double? get() = history.takeIf { it.isNotEmpty() }?.average()

    fun record(summary: DriveCoach.Summary): Boolean {
        if (!summary.eligible || summary.id == lastTripId || summary.stage != stage) return false
        val score = summary.score ?: return false
        if (!score.isFinite() || score !in 0.0..5.0) return false
        history.add(score)
        if (history.size > 10) history.removeAt(0)
        lastTripId = summary.id
        streak = if (history.size == 10 && history.average() >= 4.8 - 1e-9) streak + 1 else 0
        if (streak >= 5) {
            if (stage < 3) {
                stage++
                history.clear() // Harder stages start a fresh average; G FLOW policy.
            }
            streak = 0
        }
        return true
    }
}
