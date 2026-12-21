package jp.yogilab.marug

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.SystemClock
import jp.yogilab.marug.vehicle.VehicleReadout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var bowl: GBowlView
    private lateinit var btnMode: Button
    private lateinit var btnCalib: Button
    private lateinit var sensorSource: SensorGSource
    private lateinit var demoSource: DemoGSource
    private val touchSource = TouchGSource()
    private val netSource = NetGSource()
    private var current: GSource? = null
    private val engine = ScoreEngine(targetG = 0.30f)
    private val roll = RollAnalyzer()
    private val band = TargetBand(engine.targetG.toDouble())
    private val valley = GValley()
    private var drill: DrillCoach? = null
    /** いまのドリルがレッスンなら、そのレッスン。 */
    private var lesson: Lesson? = null
    /** 実センサーでのドリルの場所。Godot 連携もエミュレーターのセンサー経由なので、ここで選ぶ。 */
    private var sensorVenue = Venue.CAR
    /** ネットワーク入力の場所。ふつうは Godot などのシミュレーター。 */
    private var netVenue = Venue.SIM
    private val venue: Venue get() = when (mode) {
        Mode.SENSOR -> sensorVenue
        Mode.NETWORK -> netVenue
        else -> Venue.TOUCH
    }
    private lateinit var learningStore: LearningStore
    private var lessons = LessonProgress()
    private var growth = GrowthHistory()
    private val sound = SoundFx()
    private enum class Mode { DEMO, SENSOR, NETWORK, TRACE }
    private var mode = Mode.DEMO
    /** 実センサー以外（デモ・ネットワーク・なぞり練習）は実走行の点数履歴に入れない。 */
    private val demoMode: Boolean get() = mode != Mode.SENSOR
    private var soundOn = true
    private lateinit var historyStore: CoachHistoryStore
    private var realProgress = CoachProgress()
    private val demoProgress = CoachProgress()
    private var coach = DriveCoach()
    private var resumed = false
    private var summaryOpen = false
    private val progress: CoachProgress get() = if (demoMode) demoProgress else realProgress

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE

        bowl = GBowlView(this)
        bowl.band = band
        historyStore = CoachHistoryStore(this)
        realProgress = historyStore.load()
        learningStore = LearningStore(this)
        lessons = learningStore.loadLessons()
        growth = learningStore.loadHistory()
        netSource.onCommand = { onNetCommand(it) }
        netSource.onStatus = { if (mode == Mode.NETWORK && drill == null) updateCaption() }
        newSession()
        sensorSource = SensorGSource(this)
        demoSource = DemoGSource()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 10, 13))
        }
        root.addView(bowl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val controls = HorizontalScrollView(this).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.rgb(10, 14, 18))
            addView(bar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(80)))

        btnMode = makeButton("デモ走行\n入力モード")
        btnCalib = makeButton("水平補正\nセンサー用")
        val btnDrill = makeButton("ドリル\n課題で練習")
        val btnSound = makeButton("サウンド ON\n音で感じる")
        val btnStyle = makeButton("ボール\n表示スタイル")
        val btnReset = makeButton("走行終了\n評価・振り返り")
        val btnRecords = makeButton("記録\n成長グラフ")
        val btnGuide = makeButton("使い方\nGの読み方")
        val btnHome = makeButton("ホーム\nアプリを離れる")
        styleButton(btnMode, true)
        styleButton(btnSound, true)
        btnCalib.isEnabled = false

        btnMode.setOnClickListener {
            // デモ → 実センサー → ネットワーク → なぞり練習 → デモ。センサーがなければ実センサーを飛ばす。
            setMode(when (mode) {
                Mode.DEMO -> if (sensorSource.isAvailable) Mode.SENSOR else Mode.NETWORK
                Mode.SENSOR -> Mode.NETWORK
                Mode.NETWORK -> Mode.TRACE
                Mode.TRACE -> Mode.DEMO
            })
        }
        btnDrill.setOnClickListener { showDrillPicker() }
        bowl.onTouchG = { target ->
            if (mode == Mode.TRACE) {
                if (target == null) touchSource.release() else touchSource.setTarget(target.first, target.second)
            }
        }
        btnCalib.setOnClickListener {
            if (mode == Mode.NETWORK) {
                showVehicleDetails(!bowl.showVehicleDetails)
            } else if (mode == Mode.SENSOR) {
                sensorSource.calibrate()
                newSession()
                bowl.showMessage("静止状態の次の入力をゼロ点に設定")
            }
        }
        btnSound.setOnClickListener {
            soundOn = !soundOn
            sound.enabled = soundOn
            setButtonLabel(btnSound, if (soundOn) "サウンド ON\n音で感じる" else "サウンド OFF\nミュート")
            styleButton(btnSound, soundOn)
        }
        btnStyle.setOnClickListener {
            bowl.rippleMode = !bowl.rippleMode
            sound.calmMode = bowl.rippleMode
            setButtonLabel(btnStyle, if (bowl.rippleMode) "波紋\n表示スタイル" else "ボール\n表示スタイル")
            styleButton(btnStyle, bowl.rippleMode)
        }
        btnReset.setOnClickListener { finishDrive() }
        btnRecords.setOnClickListener { showRecords() }
        btnGuide.setOnClickListener { showGuide() }
        btnHome.setOnClickListener {
            startActivity(Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }
        for (button in listOf(btnMode, btnDrill, btnCalib, btnSound, btnStyle, btnReset, btnRecords, btnGuide, btnHome)) {
            bar.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
        // Preserve readable 64dp touch controls on narrower automotive displays.
        bar.minimumWidth = dp(1112)
        setContentView(root)
    }

    private fun setMode(next: Mode) {
        mode = next
        bowl.demoMode = demoMode
        bowl.traceMode = mode == Mode.TRACE
        bowl.netMode = mode == Mode.NETWORK
        setButtonLabel(btnMode, when (mode) {
            Mode.DEMO -> "デモ走行\n入力モード"
            Mode.SENSOR -> "実センサー\n入力モード"
            Mode.NETWORK -> "ネットワーク\nUDP ${NetProtocol.PORT}"
            Mode.TRACE -> "なぞり練習\n停車中に"
        })
        styleButton(btnMode, mode != Mode.SENSOR)
        // ドリル・レッスンは場所が変わるので作り直す。デモでは使わない。
        restartPractice()
        newSession()
        startSource()
        bowl.showMessage(when (mode) {
            Mode.DEMO -> "デモ走行  /  新しいセッション"
            Mode.SENSOR -> "実センサー  /  新しいセッション"
            Mode.NETWORK -> "ネットワーク入力  /  UDP ${NetProtocol.PORT} で待ち受け"
            Mode.TRACE -> "なぞり練習  /  停車中に使ってください"
        })
    }

    /** 場所が変わったときに、いまのドリル・レッスンを新しい場所で始め直す。 */
    private fun restartPractice() {
        val l = lesson
        when {
            mode == Mode.DEMO -> startDrill(null)
            l != null && lessons.isUnlocked(venue, l) -> startLesson(l)
            l != null -> startDrill(null)
            else -> startDrill(drill?.drill)
        }
    }

    /** レッスンを始める。開いていなければ始めない。 */
    private fun startLesson(l: Lesson): Boolean {
        if (mode == Mode.DEMO || !lessons.isUnlocked(venue, l)) return false
        setPractice(l.coach(venue), l)
        return true
    }

    /** ドリルを始める（null で終える）。目標の帯はドリルの目標Gに合わせる。 */
    private fun startDrill(d: Drill?) = setPractice(d?.let { DrillCoach(it, venue) }, null)

    private fun setPractice(coach: DrillCoach?, asLesson: Lesson?) {
        drill = coach
        lesson = if (coach == null) null else asLesson
        val target = drill?.target ?: engine.targetG.toDouble()
        // 帯の保持率は、目標Gが変わったときだけ数え直す（ドリルが次へ進んでも同じ帯なら続ける）。
        if (abs(band.target - target) > 1e-9) { band.target = target; band.reset() }
        updateCaption()
    }

    private fun updateCaption() {
        bowl.caption = drill?.status ?: when (mode) {
            Mode.TRACE -> TRACE_HINT
            Mode.DEMO -> demoSource.caption
            Mode.SENSOR -> null
            Mode.NETWORK -> netSource.error ?: ("UDP ${NetProtocol.PORT} で待ち受け中  /  この端末 " +
                (NetGSource.localAddresses().joinToString(", ").ifEmpty { "IP不明" }))
        }
    }

    private fun onDrillAttempt(d: DrillCoach, a: DrillCoach.Attempt) {
        Log.i(TAG, "${d.label} ${d.drill} ${if (a.passed) "pass" else "fail"} ${d.passes}/${d.reps}: ${a.note}")
        // 転がしのドリルは、受け渡しの速報で鳴らしたチャイムと重ねない。
        if (a.passed && d.drill != Drill.ENTRY && d.drill != Drill.EXIT) sound.chime()
        val l = lesson
        if (d.done && l != null) {
            // レッスンのクリアは場所ごとに保存する（デモではレッスンを使わない）。
            if (lessons.record(d.venue, l)) learningStore.saveLessons(lessons)
            val next = l.next
            if (next != null) startLesson(next) else startDrill(null)
            bowl.showMessage(if (next != null) "クリア  Lv${l.level} ${l.title}  /  次は Lv${next.level} ${next.title}"
                else "クリア  Lv${l.level} ${l.title}  /  全レッスン修了（${d.venue.title}）")
        } else if (d.done) {
            val next = d.drill.next
            startDrill(next)
            bowl.showMessage(if (next != null) "合格  ${d.drill.title}  /  次は ${next.title}" else "合格  ${d.drill.title}  /  全ドリル合格")
        } else {
            updateCaption()
            bowl.showMessage("${if (a.passed) "○" else "×"}  ${d.drill.title} ${d.passes}/${d.reps}  ${a.note}")
        }
    }

    /** ネットワークから来た命令（Godot の練習コースの開始合図など）。 */
    private fun onNetCommand(m: NetProtocol.Msg) {
        Log.i(TAG, "net command $m")
        if (summaryOpen && m !is NetProtocol.Msg.SetVenue) return
        when (m) {
            is NetProtocol.Msg.StartDrill -> { startDrill(m.drill); bowl.showMessage("ドリル開始（ネットワーク）  /  ${m.drill.title}") }
            is NetProtocol.Msg.StartLesson -> bowl.showMessage(
                if (startLesson(m.lesson)) "レッスン開始（ネットワーク）  /  Lv${m.lesson.level} ${m.lesson.title}"
                else "Lv${m.lesson.level} はまだ開いていません（${venue.title}）", isWarning = !lessons.isUnlocked(venue, m.lesson))
            NetProtocol.Msg.StopDrill -> { startDrill(null); bowl.showMessage("ドリルを終了（ネットワーク）") }
            is NetProtocol.Msg.SetVenue -> {
                if (m.venue != Venue.TOUCH) netVenue = m.venue
                if (mode == Mode.NETWORK) restartPractice()
            }
            NetProtocol.Msg.Finish -> finishDrive()
            is NetProtocol.Msg.G -> Unit
        }
    }

    private fun showDrillPicker() {
        if (summaryOpen) return
        if (mode == Mode.DEMO) setMode(Mode.TRACE) // デモではドリルを使わないので、なぞり練習に切り替える
        val drills = Drill.values()
        val lessonList = Lesson.values()
        val items = ArrayList<CharSequence>()
        // 1行目に課題名、2行目に小さく合格条件。
        fun row(title: String, sub: String) = SpannableString("$title\n$sub").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(0.72f), title.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(Color.rgb(151, 165, 170)), title.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // レッスン（場所ごとに進み具合を保存。前のレッスンをクリアすると次が開く）
        for (l in lessonList) {
            val mark = when {
                lesson == l -> "▶ "
                lessons.isCleared(venue, l) -> "✓ "
                lessons.isUnlocked(venue, l) -> "・"
                else -> "🔒 "
            }
            items.add(row("${mark}レッスン Lv${l.level}  ${l.title}",
                if (lessons.isUnlocked(venue, l)) "${l.drill.goal(venue)}・${l.reps}回" else "Lv${l.level - 1} をクリアすると開きます"))
        }
        val drillFrom = items.size
        for (d in drills) items.add(row("${if (lesson == null && drill?.drill == d) "▶ " else ""}ドリル  ${d.title}", "${d.goal(venue)}・${d.reps}回"))
        val switchable = mode == Mode.SENSOR || mode == Mode.NETWORK
        val venueRow = if (switchable) items.size else -1
        if (switchable) {
            val other = if (venue == Venue.CAR) Venue.SIM else Venue.CAR
            items.add(row("場所を${other.title}に切り替える", "いま: ${venueText(venue)}"))
        }
        val stopRow = if (drill != null) items.size else -1
        drill?.let { items.add(row("${it.label}をやめる", "${it.drill.title}  成功 ${it.passes} / ${it.reps}")) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("レッスンとドリル  /  ${venueText(venue)}")
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which == venueRow -> {
                        val other = if (venue == Venue.CAR) Venue.SIM else Venue.CAR
                        if (mode == Mode.SENSOR) sensorVenue = other else netVenue = other
                        restartPractice()
                        showDrillPicker()
                    }
                    which == stopRow -> { startDrill(null); bowl.showMessage("ドリル・レッスンを終了") }
                    which < drillFrom -> {
                        val l = lessonList[which]
                        if (startLesson(l)) bowl.showMessage("レッスン開始  /  Lv${l.level} ${l.title}")
                        else bowl.showMessage("Lv${l.level} はまだ開いていません。Lv${l.level - 1} をクリアしてください", isWarning = true)
                    }
                    else -> { val d = drills[which - drillFrom]; startDrill(d); bowl.showMessage("ドリル開始  /  ${d.title}") }
                }
            }
            .setPositiveButton("閉じる", null)
            .show()
        styleDialog(dialog)
    }

    private fun venueText(v: Venue) = "${v.title}（目標 ${String.format(Locale.US, "%.2f", v.holdTarget)} G" +
        (v.cap?.let { "・上限 ${String.format(Locale.US, "%.2f", it)} G）" } ?: "）")

    override fun onResume() {
        super.onResume()
        resumed = true
        if (summaryOpen) return
        sound.start()
        sound.enabled = soundOn
        // Keep earned scores, but do not join samples across a background pause.
        engine.resumeInput()
        coach.resumeInput()
        roll.resumeInput()
        band.resumeInput()
        valley.reset()
        drill?.resumeInput()
        bowl.resetSession()
        startSource()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        stopSource()
        sound.stop()
    }

    // Poll the immutable view at 5 Hz, including during radio silence. Never feed a
    // vehicle frame to a coach, a score, a venue, a location provider or a vehicle API.
    private val vehicleRefresh = object : Runnable {
        override fun run() {
            if (!resumed || current !== netSource || summaryOpen) return
            val next = netSource.vehicle.snapshot(SystemClock.elapsedRealtime())
            if (bowl.vehicleReadout?.snapshot != next) bowl.vehicleReadout = VehicleReadout(next)
            bowl.postDelayed(this, 200L)
        }
    }

    private fun showVehicleDetails(open: Boolean) {
        val network = mode == Mode.NETWORK
        bowl.showVehicleDetails = network && open
        btnCalib.isEnabled = network || mode == Mode.SENSOR
        setButtonLabel(btnCalib, when {
            !network -> "水平補正\nセンサー用"
            open -> "Gボウル\n走行画面へ"
            else -> "SIM 車両\n20項目の詳細"
        })
        styleButton(btnCalib, bowl.showVehicleDetails)
    }

    private fun stopSource() {
        bowl.removeCallbacks(vehicleRefresh)
        current?.stop()
        current = null
        bowl.vehicleReadout = null
        showVehicleDetails(false)
    }

    private fun startSource() {
        stopSource()
        current = when (mode) {
            Mode.DEMO -> demoSource
            Mode.SENSOR -> sensorSource
            Mode.NETWORK -> netSource
            Mode.TRACE -> touchSource
        }
        bowl.sourceName = current!!.name
        updateCaption()
        current!!.start { s ->
            if (!s.gx.isFinite() || !s.gy.isFinite() || kotlin.math.abs(s.gx) > 3f || kotlin.math.abs(s.gy) > 3f) {
                engine.resumeInput()
                coach.resumeInput()
                roll.resumeInput()
                band.resumeInput()
                valley.reset()
                drill?.resumeInput()
                return@start
            }
            coach.feed(s)
            val event = engine.feed(s)
            val corner = roll.feed(s)
            band.feed(s)
            val dip = valley.feed(s)
            if (event == ScoreEngine.Event.ODANGO) sound.ding()
            // 転がし成功のチャイム: 受け渡しの速報が円弧なら、その場で1回だけ鳴らす。
            roll.live?.let { h ->
                Log.i(TAG, "live ${h.kind} ${h.grade} dip ${(h.dip * 100).toInt()}%${if (h.grade == RollAnalyzer.Grade.ARC) " chime" else ""}")
                if (h.grade == RollAnalyzer.Grade.ARC) sound.chime()
            }
            sound.feed(hypot(s.gx, s.gy), s.gx, band.target.toFloat(), coach.state, dip)
            if (mode == Mode.DEMO && drill == null) bowl.caption = demoSource.caption
            bowl.update(s, engine, event)
            if (corner != null && event != ScoreEngine.Event.ODANGO) cornerMessage(corner)?.let { bowl.showMessage(it) }
            drill?.let { d -> d.feed(s, corner)?.let { onDrillAttempt(d, it) } }
        }
        if (current === netSource) vehicleRefresh.run()
    }

    /** コーナーを抜けた直後の一言。評価した受け渡しがなければ出さない。 */
    private fun cornerMessage(k: RollAnalyzer.Corner): String? {
        if (k.handOffs.isEmpty()) return null
        return k.handOffs.joinToString("  /  ") { "${it.kind.title} ${it.grade.title}  G抜け ${(it.dip * 100).toInt()}%" }
    }

    private fun newSession() {
        engine.reset()
        roll.reset()
        band.reset()
        valley.reset()
        drill?.resumeInput()
        coach = DriveCoach(progress.stage)
        bowl.coach = coach
        bowl.progress = progress
        bowl.resetSession()
    }

    private fun finishDrive() {
        if (summaryOpen) return
        stopSource()
        sound.stop()
        summaryOpen = true
        val summary = coach.summary()
        val oldStage = progress.stage
        val recorded = progress.record(summary)
        if (recorded && !demoMode) historyStore.save(progress)
        val rolls = roll.summary()
        // 成長グラフ用に、受け渡しのあった走行を場所ごとに1件ずつ記録する（デモは記録しない）。
        val record = if (mode == Mode.DEMO) null
            else DriveRecord.of(roll.corners.toList(), venue, System.currentTimeMillis(), band.ratio)
        if (record != null) { growth.add(record); learningStore.saveHistory(growth) }
        val detail = buildString {
            append(when (mode) {
                Mode.DEMO -> "デモ走行の評価（実走行の履歴には保存しません）\n\n"
                Mode.TRACE -> "なぞり練習の評価（点数の履歴には保存しません）\n\n"
                Mode.SENSOR -> "実センサーの評価\n\n"
                Mode.NETWORK -> "ネットワーク入力の評価（${netVenue.title}・点数の履歴には保存しません）\n\n"
            })
            append("今回  ${scoreText(summary.score)} / 5.0\n")
            append("評価した操作  ${summary.evaluatedSeconds.toInt()}秒\n\n")
            for ((operation, value) in summary.operationScores) append("${operation.title}  ${scoreText(value)}\n")
            append("\n${summary.advice}\n\n")
            append("青の評価 ${summary.smartSeconds.toInt()}秒 / 白の評価 ${summary.roughSeconds.toInt()}秒\n")
            append("短時間の操作繰り返し ${summary.frequentChanges}回\n\n")
            append("Gのつながり（転がし）\n")
            if (rolls.handOffs == 0) {
                append("評価した受け渡しはありません（コーナー ${rolls.corners}）\n\n")
            } else {
                append("コーナー ${rolls.corners}・受け渡し ${rolls.handOffs}回\n")
                append("円弧 ${rolls.arc} / 近道 ${rolls.shortcut} / L字 ${rolls.dropped}\n")
                append("平均のG抜け ${((rolls.meanDip ?: 0.0) * 100).toInt()}%\n")
                if (rolls.measuredHolds > 0) append("旋回中のGが一定 ${rolls.steadyHolds} / ${rolls.measuredHolds}コーナー\n")
                append("\n")
            }
            append("目標の帯（${String.format(Locale.US, "%.2f", band.target)} ± ${String.format(Locale.US, "%.2f", band.halfWidth)} G）\n")
            append(band.ratio?.let { "Gを使っていた ${band.activeSeconds.toInt()}秒のうち、帯の中 ${(it * 100).toInt()}%\n\n" }
                ?: "Gを使っていた時間が短く、評価なし\n\n")
            drill?.let { append("${it.label} ${it.drill.title}（${it.venue.title}）  成功 ${it.passes} / ${it.reps}・試技 ${it.attempts}回\n\n") }
            if (record != null) append("成長グラフに記録しました（${record.venue.title}・円弧 ${record.arc}/${record.handOffs}）。「記録」で見られます。\n\n")
            if (recorded) {
                append(if (oldStage != progress.stage) "STAGE ${progress.stage}へ進みました。新しい基準で評価します。\n" else
                    "直近${progress.scores.size}回の平均 ${scoreText(progress.average)} / 5.0\n" +
                        if (progress.stage == 3) "最終ステージです。\n" else "昇格まで ${progress.streak} / 5\n")
            } else {
                append("履歴への記録は、評価30秒以上・G変化2回以上からです。\n")
            }
            append("\ni-DMの公開技術を参考にしたG FLOW独自の評価です。純正i-DMのスコアとは異なります。" +
                "転がしの評価はGだけから推定しており、Gの大きさでは点を上げません。")
        }
        showReview(detail, roll.corners.toList())
    }

    /** 走行の振り返り: 左に点数と所見、右にコーナーカード。全画面で開き、閉じると次の走行へ。 */
    private fun showReview(detail: String, corners: List<RollAnalyzer.Corner>) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val ink = Color.rgb(229, 236, 236)
        val muted = Color.rgb(151, 165, 170)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 10, 13))
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = "走行の振り返り"
            textSize = 22f
            setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val btnNext = makeButton("次の走行へ\n振り返りを閉じる")
        styleButton(btnNext, true)
        btnNext.setOnClickListener { dialog.dismiss() }
        head.addView(btnNext, LinearLayout.LayoutParams(dp(170), dp(56)))
        root.addView(head)

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val text = TextView(this).apply {
            this.text = detail
            textSize = 15f
            setLineSpacing(0f, 1.15f)
            setTextColor(ink)
            setPadding(0, dp(8), dp(16), dp(8))
        }
        body.addView(ScrollView(this).apply { addView(text) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.85f))

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val card = CornerCardView(this)
        right.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnPrev = makeButton("◀ 前へ\nコーナー")
        val btnFwd = makeButton("次へ ▶\nコーナー")
        val btnGhost = makeButton("ゴースト\nお手本")
        styleButton(btnGhost, true)
        btnGhost.setOnClickListener {
            val g = card.cycleGhost()
            setButtonLabel(btnGhost, "ゴースト\n${g.title}")
            styleButton(btnGhost, g != CornerCardView.Ghost.NONE)
        }
        val counter = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(muted)
        }
        btnPrev.setOnClickListener { card.prev() }
        btnFwd.setOnClickListener { card.next() }
        nav.addView(btnPrev, LinearLayout.LayoutParams(dp(130), dp(56)))
        nav.addView(counter, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        nav.addView(btnGhost, LinearLayout.LayoutParams(dp(120), dp(56)).apply { marginEnd = dp(8) })
        nav.addView(btnFwd, LinearLayout.LayoutParams(dp(130), dp(56)))
        right.addView(nav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        card.onPageChanged = { i, n ->
            counter.text = if (n == 0) "コーナーなし" else "コーナー ${i + 1} / $n\n青 円弧・黄 近道・赤 L字"
            btnPrev.isEnabled = i > 0
            btnFwd.isEnabled = i < n - 1
        }
        card.model = DemoGSource.modelCorners.firstOrNull()
        card.setCorners(corners)
        body.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.45f))
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })

        dialog.setContentView(root)
        dialog.setOnDismissListener {
            summaryOpen = false
            newSession()
            if (resumed) {
                sound.start()
                sound.enabled = soundOn
                startSource()
            }
        }
        dialog.show()
    }

    /** 記録: 週ごとの成長グラフ・レッスンの進み具合・直近の走行。場所をタブで切り替える。 */
    private fun showRecords() {
        if (summaryOpen) return
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 10, 13))
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply {
            text = "記録と成長"
            textSize = 22f
            setTextColor(Color.rgb(229, 236, 236))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val graph = GrowthView(this)
        val tabs = Venue.values().map { v -> v to makeButton("${v.title}\n${growth.forVenue(v).size}件") }
        fun show(v: Venue) {
            graph.setData(growth.weekly(System.currentTimeMillis(), java.time.ZoneId.systemDefault(), v),
                growth.forVenue(v), lessons, v)
            for ((tv, b) in tabs) styleButton(b, tv == v)
        }
        for ((v, b) in tabs) {
            b.setOnClickListener { show(v) }
            head.addView(b, LinearLayout.LayoutParams(dp(130), dp(56)).apply { marginEnd = dp(8) })
        }
        val close = makeButton("閉じる\n走行に戻る")
        close.setOnClickListener { dialog.dismiss() }
        head.addView(close, LinearLayout.LayoutParams(dp(140), dp(56)))
        root.addView(head)
        root.addView(graph, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        show(if (mode == Mode.DEMO) Venue.TOUCH else venue)
        dialog.setContentView(root)
        dialog.show()
    }

    private fun scoreText(value: Double?) = value?.let { String.format(Locale.US, "%.1f", it) } ?: "—"

    private fun showGuide() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("${getString(R.string.app_name)}の楽しみ方")
            .setMessage(
                "Gを読む\nボールは慣性方向へ動きます。制動で上、加速で下、右旋回で左へ。中央の数値は横Gと前後Gを合わせた大きさです。\n\n" +
                "i-DMを参考にした評価\n緑はやさしい操作、青は滑らかなGの変化や一定Gの維持、白は体の揺れが大きい操作を示します。Gの大きさだけでは減点しません。\n\n" +
                "5点満点とステージ\n有効な操作時間をもとに採点し、短時間に繰り返すG変化も反映します。「走行終了」で評価を確定。評価30秒以上・G変化2回以上の走行を直近10回まで記録します。10回分の平均4.8以上を5回続けると昇格します（全3段階）。\n\n" +
                "G FLOW独自の推定\nMazdaの公開技報にある体の揺れモデルを参考にしています。係数・閾値・採点式は独自設定で、純正i-DMの再現ではありません。Gセンサー入力のため路面や取付角度にも影響されます。加速・減速・旋回はGから推定し、ペダルや舵角を直接測っていません。\n\n" +
                "Gを転がす\nブレーキから旋回、旋回から加速へ移るとき、合成Gを保ったまま向きだけを回すことを「転がす」と呼びます。ボールが外側の円に沿って回れば円弧、内側へ近道すれば近道、いったん中心まで戻ればL字（G抜け）。コーナーごとの結果は「走行終了」の振り返りにコーナーカードで出ます。\n\n" +
                "なぞり練習\n入力モードを「なぞり練習」にすると、ボウルを指でなぞった位置がGになります。停車中に、上（制動）から外側の円に沿って横へ、横から下（加速）へと転がしてみてください。指を離すとGが抜けます。\n\n" +
                "音でGのつながりを聞く\n音は横Gで左右へ動きます。受け渡しでGが抜けると、音量がいったん沈みます（音の谷）。ブレーキから旋回、旋回から加速へ、Gを保ったまま転がせたときだけ、上がる2音のチャイムが鳴ります。\n\n" +
                "目標の帯\nボウルの金色の環は、目標G ±0.03 G の帯です。|G| が帯に入っている間だけ光ります。右のパネルの「保持」は、Gを使っていた時間のうち帯の中にいた割合です。\n\n" +
                "ドリル\n「ドリル」から課題を選ぶと、試技ごとに自動で判定し、3回成功すると次の課題へ進みます（一定ホールド → まっすぐブレーキ → 進入で転がす → 立ち上がりで転がす → 切り返し）。実センサーでは場所を選べます。実車は目標 0.20 G・上限 0.25 G で、それを超えたGでは合格になりません。シミュレーター（Godot 連携）は目標 0.40 G です。デモ中に選ぶと、なぞり練習に切り替わります。\n\n" +
                "レッスン\n「ドリル」の上半分はレッスン Lv1〜6 です（Gの地図を読む → 一定に保つ → まっすぐブレーキ → 進入で転がす → 立ち上がりで転がす → 1本を通して）。前のレッスンをクリアすると次が開き、進み具合は場所（なぞり練習・シミュレーター・実車）ごとに端末に保存されます。\n\n" +
                "記録と成長グラフ\n「走行終了」のたびに、受け渡しのあった走行を1件ずつ記録します（デモは記録しません）。「記録」で、週ごとの円弧の割合と平均G抜け、レッスンの進み具合、直近の走行を見られます。\n\n" +
                "ネットワーク入力\n入力モードを「ネットワーク」にすると、UDP ${NetProtocol.PORT} で G を受け取ります。同じネットワークの PC で Godot のゲームを動かせば、実機のヘッドユニットでも走りが届きます。ゲーム側からドリルやレッスンの開始、走行終了の合図も送れます。Sonnet Drive の模擬信号は「SIM 車両」で停車中に確認してください。Gの採点や車両のシステムには使いません。3秒途絶えると「車両信号なし」になります。\n\n" +
                "ゴースト\n振り返りのコーナーカードには、お手本または自己ベストのコーナーを薄く重ねられます。大きさ（ピーク横G）をそろえて、形だけを比べます。\n\n" +
                "Gボウル課題\n金色の0.30 Gリングとおだんごは、5点満点の評価とは別の課題です。軌跡は2.6秒、グラフは12秒。実際の操作は道路状況を優先してください。\n\n" +
                "音と波紋\n青の評価では澄んだ音、白では濁りを加えます。波紋表示では穏やかな音になりますが、左の評価ランプは継続します。\n\n" +
                "センサーと履歴\n端末を水平に置き、上端を進行方向に。静止して「水平補正」を押します。モード切替・補正では未完了の評価を破棄します。実走行の完了履歴は端末に保存し、デモは別の一時履歴で練習します。アプリ復帰時は進行中の評価を保ちますが、アプリのプロセス終了後は完了履歴のみ残ります。\n\n" +
                "走行中は音を中心に。詳しい表示や使い方は停車中に確認できます。"
            )
            .setPositiveButton("閉じる", null)
            .show()
        styleDialog(dialog)
    }

    private fun styleDialog(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor(Color.rgb(17, 23, 28))
            setStroke(dp(1), Color.rgb(57, 68, 74))
        })
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(Color.rgb(190, 242, 100))
    }

    private fun makeButton(title: String) = Button(this).apply {
        setButtonLabel(this, title)
        isAllCaps = false
        setSingleLine(false)
        maxLines = 2
        textSize = 14f
        letterSpacing = 0.025f
        gravity = Gravity.CENTER
        minWidth = dp(112)
        minimumWidth = dp(112)
        minHeight = dp(64)
        setPadding(dp(6), dp(4), dp(6), dp(4))
        styleButton(this, false)
    }

    private fun setButtonLabel(button: Button, value: String) {
        val split = value.indexOf('\n')
        button.text = SpannableString(value).apply {
            if (split > 0) {
                setSpan(StyleSpan(Typeface.BOLD), 0, split, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.78f), split + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun styleButton(button: Button, active: Boolean) {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor(if (active) Color.rgb(190, 242, 100) else Color.rgb(19, 26, 32))
            setStroke(dp(1), if (active) Color.rgb(213, 255, 147) else Color.rgb(51, 63, 71))
        }
        button.setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.rgb(95, 107, 113), if (active) Color.rgb(16, 27, 12) else Color.rgb(229, 236, 236))
        ))
        button.background = RippleDrawable(ColorStateList.valueOf(Color.argb(55, 190, 242, 100)), shape, null)
        button.isSelected = active
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val TAG = "GFlow"
        const val TRACE_HINT = "上（制動）から外側の円に沿って横へ、横から下（加速）へ転がす"
    }
}
