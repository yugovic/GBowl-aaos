package jp.yogilab.marug

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * 1サンプル分のG。
 * gx: 横G（右旋回で正） / gy: 前後G（加速で正・制動で負） 単位はG。
 */
data class GSample(val gx: Float, val gy: Float, val tNanos: Long)

interface GSource {
    val name: String
    fun start(listener: (GSample) -> Unit)
    fun stop()
}

/**
 * 実センサー（加速度計）ソース。
 * 想定マウント: 端末を水平（画面上向き）、端末上端を進行方向に。
 * キャリブレーションで静置時の重力＋取付オフセットをゼロ点として差し引く。
 */
class SensorGSource(context: Context) : GSource, SensorEventListener {

    override val name = "実センサー"

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val isAvailable: Boolean get() = accel != null
    private var listener: ((GSample) -> Unit)? = null

    private var offX = 0f
    private var offY = 0f
    private var fx = 0f
    private var fy = 0f
    private var pendingCalib = true // 起動直後に自動キャリブレーション

    override fun start(listener: (GSample) -> Unit) {
        this.listener = listener
        accel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun stop() {
        sm.unregisterListener(this)
        listener = null
    }

    fun calibrate() {
        pendingCalib = true
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (pendingCalib) {
            offX = e.values[0]
            offY = e.values[1]
            fx = 0f
            fy = 0f
            pendingCalib = false
        }
        val rawGx = (e.values[0] - offX) / 9.80665f
        val rawGy = (e.values[1] - offY) / 9.80665f
        // ローパスで路面ノイズを軽く落とす
        val a = 0.15f
        fx += a * (rawGx - fx)
        fy += a * (rawGy - fy)
        listener?.invoke(GSample(fx, fy, e.timestamp))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/**
 * デモ走行ソース。約34秒の「お手本ラップ」をループ再生する。
 * 発進 → 巡航 → 制動 → トレイルブレーキで右コーナー（G一定）→ 立ち上がり
 * → 左コーナー → S字 → 加速、という構成。
 * エミュレーターにセンサー入力がなくても、起動した瞬間から動きが見える。
 */
class DemoGSource : GSource {

    override val name = "デモ走行（お手本）"

    private val handler = Handler(Looper.getMainLooper())
    private var listener: ((GSample) -> Unit)? = null
    private var startMs = 0L
    /** いま再生しているラップ内の時刻（字幕用）。 */
    var lapTime = 0.0
        private set
    val caption: String get() = captionAt(lapTime)

    private val tick = object : Runnable {
        override fun run() {
            val l = listener ?: return
            val t = ((SystemClock.uptimeMillis() - startMs) / 1000.0) % LAP_T
            lapTime = t
            val (gx, gy) = sampleCourse(t)
            l(GSample(gx, gy, SystemClock.elapsedRealtimeNanos()))
            handler.postDelayed(this, 16)
        }
    }

    override fun start(listener: (GSample) -> Unit) {
        this.listener = listener
        startMs = SystemClock.uptimeMillis()
        handler.post(tick)
    }

    override fun stop() {
        listener = null
        handler.removeCallbacks(tick)
    }

    companion object {
        const val LAP_T = 34.0

        // キーフレーム: [時刻s, 横G, 前後G, 補間]。補間 1 = 前のキーフレームから極座標で補間する
        // （|G| を保ったまま向きを回す＝Gを転がす）。0 = 横G・前後Gをそれぞれ smoothstep。
        private val K = arrayOf(
            doubleArrayOf(0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(1.2, 0.0, 0.30, 0.0),   // 発進加速
            doubleArrayOf(4.0, 0.0, 0.28, 0.0),
            doubleArrayOf(5.2, 0.0, 0.0, 0.0),    // 巡航
            doubleArrayOf(7.0, 0.0, 0.0, 0.0),
            doubleArrayOf(8.4, 0.0, -0.36, 0.0),  // 制動
            doubleArrayOf(11.0, 0.34, 0.0, 1.0),  // トレイルブレーキで右へ転がす
            doubleArrayOf(14.2, 0.34, 0.0, 0.0),  // 右コーナー定常（G一定）
            doubleArrayOf(16.6, 0.0, 0.30, 1.0),  // 立ち上がり加速へ転がす
            doubleArrayOf(18.4, 0.0, 0.02, 0.0),
            doubleArrayOf(20.0, -0.04, -0.32, 0.0), // 左コーナーへ制動
            doubleArrayOf(22.4, -0.33, 0.0, 1.0), // 左へ転がす
            doubleArrayOf(25.0, -0.33, 0.0, 0.0), // 左コーナー定常
            doubleArrayOf(26.6, 0.30, 0.0, 0.0),  // S字の切り返し（真ん中で止まらず1回でまたぐ）
            doubleArrayOf(29.2, 0.30, 0.0, 0.0),
            doubleArrayOf(31.4, 0.0, 0.30, 1.0),  // 加速へ転がす
            doubleArrayOf(32.0, 0.0, 0.30, 0.0),  // ストレート加速
            doubleArrayOf(33.2, 0.0, 0.0, 0.0),
            doubleArrayOf(34.0, 0.0, 0.0, 0.0)
        )

        // 字幕: [開始時刻s] → いまの場面。教えたいこと（一定・転がす）を言葉にする。
        private val CAPTIONS = listOf(
            0.0 to "発進。加速のGでボールは下へ",
            1.2 to "加速のGを一定に保つ",
            4.0 to "アクセルをゆっくり戻す",
            5.2 to "巡航。Gはほぼゼロ",
            7.0 to "まっすぐブレーキ。制動のGを滑らかに立ち上げる",
            8.4 to "ブレーキを残したまま曲がり始める ― Gを転がす",
            11.0 to "右コーナー。横Gを一定に保つ",
            14.2 to "舵を戻しながら加速へ ― 外側の円に沿って転がす",
            16.6 to "立ち上がり。加速のGをゆっくり抜く",
            18.4 to "左コーナーへ向けてブレーキ",
            20.0 to "制動から左旋回へ ― Gを転がす",
            22.4 to "左コーナー。横Gを一定に保つ",
            25.0 to "S字の切り返し。左から右へ、一定のテンポでまたぐ",
            26.6 to "右コーナー。横Gを一定に保つ",
            29.2 to "旋回から加速へ ― Gを転がす",
            31.4 to "加速して、ゆっくりGを抜く"
        )

        /**
         * お手本ラップを解析したコーナー（ゴースト表示用）。制動 → 旋回 → 加速がそろったコーナーを先頭にする。
         */
        val modelCorners: List<RollAnalyzer.Corner> by lazy {
            val a = RollAnalyzer()
            val hz = 60
            for (i in 0..((LAP_T + 3.0) * hz).toInt()) {
                val (x, y) = sampleCourse(i.toDouble() / hz)
                a.feed(GSample(x, y, 1_000_000_000L + i * 1_000_000_000L / hz))
            }
            a.corners.sortedByDescending { it.handOffs.size }
        }

        fun captionAt(t: Double): String {
            val u = ((t % LAP_T) + LAP_T) % LAP_T
            return CAPTIONS.last { it.first <= u }.second
        }

        fun sampleCourse(t: Double): Pair<Float, Float> {
            var i = 0
            while (i < K.size - 2 && t >= K[i + 1][0]) i++
            val a = K[i]
            val b = K[min(i + 1, K.size - 1)]
            val span = (b[0] - a[0]).coerceAtLeast(1e-3)
            val s = ((t - a[0]) / span).coerceIn(0.0, 1.0)
            val e = s * s * (3.0 - 2.0 * s) // smoothstep
            var gx: Double
            var gy: Double
            if (b[3] > 0.5) {
                // 向き θ = atan2(横G, −前後G)。半径と向きを一緒に補間する。
                val ra = hypot(a[1], a[2]); val rb = hypot(b[1], b[2])
                val ta = atan2(a[1], -a[2]); var tb = atan2(b[1], -b[2])
                while (tb - ta > PI) tb -= 2 * PI
                while (tb - ta < -PI) tb += 2 * PI
                val r = ra + (rb - ra) * e
                val th = ta + (tb - ta) * e
                gx = r * sin(th)
                gy = -r * cos(th)
            } else {
                gx = a[1] + (b[1] - a[1]) * e
                gy = a[2] + (b[2] - a[2]) * e
            }
            // 路面の微振動
            gx += 0.012 * sin(t * 7.3) + 0.007 * sin(t * 13.1)
            gy += 0.010 * sin(t * 6.1 + 1.7)
            return Pair(gx.toFloat(), gy.toFloat())
        }
    }
}

/**
 * なぞり練習ソース。画面のボウルを指でなぞった位置を「目標のG」として、
 * 0.12秒の一次遅れで追いかけるGを60 Hzで流す。指を離すとGは抜けていく。
 * 停車中に、L字・近道・円弧の違いを手で覚えるためのもの。
 */
class TouchGSource : GSource {

    override val name = "なぞり練習"

    private val handler = Handler(Looper.getMainLooper())
    private var listener: ((GSample) -> Unit)? = null
    private var lastNanos = 0L
    private var gx = 0.0
    private var gy = 0.0
    @Volatile private var targetX = 0.0
    @Volatile private var targetY = 0.0

    private val tick = object : Runnable {
        override fun run() {
            val l = listener ?: return
            val now = SystemClock.elapsedRealtimeNanos()
            val dt = ((now - lastNanos) / 1e9).coerceIn(0.0, 0.1)
            lastNanos = now
            val k = 1.0 - kotlin.math.exp(-dt / LAG_TAU)
            gx += (targetX - gx) * k
            gy += (targetY - gy) * k
            l(GSample(gx.toFloat(), gy.toFloat(), now))
            handler.postDelayed(this, 16)
        }
    }

    /** 目標のG（横G・前後G）。0.5 G の円の内側に収める。 */
    fun setTarget(lateral: Double, longitudinal: Double) {
        val m = hypot(lateral, longitudinal)
        val f = if (m > MAX_G) MAX_G / m else 1.0
        targetX = lateral * f
        targetY = longitudinal * f
    }

    fun release() = setTarget(0.0, 0.0)

    override fun start(listener: (GSample) -> Unit) {
        this.listener = listener
        lastNanos = SystemClock.elapsedRealtimeNanos()
        gx = 0.0; gy = 0.0; targetX = 0.0; targetY = 0.0
        handler.post(tick)
    }

    override fun stop() {
        listener = null
        handler.removeCallbacks(tick)
    }

    companion object {
        const val LAG_TAU = 0.12
        const val MAX_G = 0.5
    }
}
