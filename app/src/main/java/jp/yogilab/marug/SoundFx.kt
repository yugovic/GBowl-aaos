package jp.yogilab.marug

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * 音によるGフィードバック。本家G-Bowlの核心思想のリスペクト。
 * 「画面を見なくてもGの大きさが耳でわかる」ことがドライバーディストラクション対策の本丸。
 *
 * - Gの大きさ → ピッチ（180〜660Hz）と音量
 * - コーチの青評価 → 整数次倍音を足した澄んだ音色
 * - コーチの白評価 → デチューンのうなり（波紋モードでは使用しない）
 * - 横G → 等パワーのステレオパン（画面のボール位置と一致）
 * - おだんご獲得 → 澄んだベル音（1318Hz, 減衰・中央定位）
 * - G抜けの谷 → 直近の|G|から落ちた分だけ、音量をさらに沈める（GValley）
 * - 転がし成功 → 受け渡しが円弧だったとき、上がる2音のチャイム（C6→G6）
 */
class SoundFx {

    @Volatile private var targetFreq = 200.0
    @Volatile private var targetAmp = 0.0
    @Volatile private var targetHarmonic = 0.0   // 目標Gゾーンの整数次倍音ミックス量 0..1
    @Volatile private var targetDissonance = 0.0 // オーバーGの不協和パーシャル量 0..1
    @Volatile private var targetPan = 0.0        // 横Gパン -1(左)..+1(右)
    @Volatile private var dingT = -1.0
    @Volatile private var chimeT = -1.0
    @Volatile private var running = false
    @Volatile var enabled = true
    @Volatile var calmMode = false // 波紋（静か）モード: 周波数はGで上げない

    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread {
            val sr = 44100
            val minBuf = AudioTrack.getMinBufferSize(
                sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()

            val frames = 512
            val buf = ShortArray(frames * 2) // ステレオ・インターリーブ [L,R,L,R,...]
            var phase = 0.0        // 基音の位相
            var dissonPhase = 0.0  // デチューン(×1.06)パーシャルの位相
            var dingPhase = 0.0
            var chimePhase1 = 0.0
            var chimePhase2 = 0.0
            var freq = 200.0
            var amp = 0.0
            var harm = 0.0   // 倍音ミックス量（平滑後）
            var disso = 0.0  // 不協和量（平滑後）
            var pan = 0.0    // パン位置（平滑後）-1..+1

            while (running) {
                for (f in 0 until frames) {
                    // 全パラメータを指数平滑（ゾーンをまたいでもプチッと鳴らない）
                    freq += (targetFreq - freq) * 0.0005
                    amp += ((if (enabled) targetAmp else 0.0) - amp) * 0.0008
                    harm += (targetHarmonic - harm) * 0.0008
                    disso += (targetDissonance - disso) * 0.0008
                    pan += (targetPan - pan) * 0.0012

                    // 基音 ＋ 目標ゾーンの整数次倍音(2,3倍音) ＋ オーバーGのデチューンうなり
                    var tone = sin(phase)
                    tone += (sin(2.0 * phase) * 0.35 + sin(3.0 * phase) * 0.18) * harm
                    tone += sin(dissonPhase) * 0.5 * disso
                    tone *= amp

                    // おだんごベル（中央定位）
                    var ding = 0.0
                    if (!enabled) dingT = -1.0
                    val dt = dingT
                    if (dt >= 0) {
                        ding = sin(dingPhase) * exp(-dt * 9.0) * 0.5
                        dingPhase += 2.0 * PI * 1318.5 / sr
                        dingT = dt + 1.0 / sr
                        if (dingT > 0.6) dingT = -1.0
                    }

                    // 転がし成功のチャイム（中央定位）。2音目は0.09秒遅れて重ねる。
                    var chime = 0.0
                    if (!enabled) chimeT = -1.0
                    val ct = chimeT
                    if (ct >= 0) {
                        chime = sin(chimePhase1) * exp(-ct * 8.0) * 0.26
                        chimePhase1 += 2.0 * PI * 1046.5 / sr
                        if (ct >= 0.09) {
                            chime += sin(chimePhase2) * exp(-(ct - 0.09) * 7.0) * 0.30
                            chimePhase2 += 2.0 * PI * 1568.0 / sr
                        }
                        chimeT = ct + 1.0 / sr
                        if (chimeT > 0.75) chimeT = -1.0
                    }

                    phase += 2.0 * PI * freq / sr
                    dissonPhase += 2.0 * PI * (freq * 1.06) / sr

                    // 等パワーパン: p=0(左)..1(右)、cos/sinでゲインを配分
                    val p = (pan + 1.0) * 0.5
                    val theta = p * (PI / 2.0)
                    val left = (tone * cos(theta) + ding + chime).coerceIn(-1.0, 1.0)
                    val right = (tone * sin(theta) + ding + chime).coerceIn(-1.0, 1.0)
                    buf[f * 2] = (left * 32767 * 0.8).toInt().toShort()
                    buf[f * 2 + 1] = (right * 32767 * 0.8).toInt().toShort()
                }
                track.write(buf, 0, buf.size)
            }
            track.stop()
            track.release()
        }.apply { start() }
    }

    /** valley: GValley の谷の深さ 0..1。target: 目標の帯の中心。 */
    fun feed(mag: Float, gx: Float, target: Float, quality: DriveCoach.State, valley: Double = 0.0) {
        val audible = quality != DriveCoach.State.WAITING && mag >= 0.05f
        if (calmMode) {
            // 静かな和風モード: 周波数はGで上げず、低く落ち着いた固定ピッチ。
            // Gの大きさは音量だけにゆるやかに乗せ、耳ざわりな不協和は出さない。
            targetFreq = 174.6
            targetAmp = if (!audible) 0.0 else (min(mag / target, 1.1f) * 0.14f).toDouble()
        } else {
            targetFreq = 180.0 + 480.0 * min(mag / 0.5f, 1f).toDouble()
            targetAmp = if (!audible) 0.0 else (min(mag / target, 1.2f) * 0.22f).toDouble()
        }
        targetAmp *= GValley.gain(valley)
        targetHarmonic = if (quality == DriveCoach.State.SMART) { if (calmMode) 0.7 else 1.0 } else 0.0
        targetDissonance = if (!calmMode && quality == DriveCoach.State.ROUGH) 1.0 else 0.0
        // 横Gで等パワーパン。右旋回 gx>0 → ボールは画面左 → 音も左（targetPan<0）
        targetPan = -(gx / 0.4f).coerceIn(-1f, 1f).toDouble()
    }

    fun ding() {
        if (enabled) dingT = 0.0
    }

    /** 転がし成功（受け渡しが円弧）。 */
    fun chime() {
        if (enabled) chimeT = 0.0
    }

    fun stop() {
        targetAmp = 0.0
        dingT = -1.0
        chimeT = -1.0
        running = false
        thread?.join(300)
        thread = null
    }
}
