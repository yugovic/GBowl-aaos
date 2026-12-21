package jp.yogilab.marug

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.CharacterCodingException
import jp.yogilab.marug.vehicle.SonnetVehicleSource
import jp.yogilab.marug.vehicle.VehicleSource

/**
 * ネットワーク入力の約束ごと（UDP・テキスト・1行1メッセージ・1パケットに複数行可）。
 *
 *   G <横G> <前後G>        … Gの1サンプル（単位 G。右旋回で横G正、加速で前後G正）
 *   DRILL <名前>            … ドリル開始（MAP HOLD BRAKE ENTRY EXIT SWITCH RUN）
 *   DRILL STOP              … ドリル・レッスンを終える
 *   LESSON <1-6>            … レッスン開始（開いているものだけ）
 *   VENUE <SIM|CAR|TOUCH>   … 練習の場所
 *   FINISH                  … 走行終了（振り返りを開く）
 *
 * 送る側の例は integrations/godot/addons/gflow_link（Godot）と docs/network-input.md。
 */
object NetProtocol {
    const val PORT = 47474
    const val MAX_G = 3.0f

    sealed class Msg {
        data class G(val gx: Float, val gy: Float) : Msg()
        data class StartDrill(val drill: Drill) : Msg()
        object StopDrill : Msg()
        data class StartLesson(val lesson: Lesson) : Msg()
        data class SetVenue(val venue: Venue) : Msg()
        object Finish : Msg()
    }

    /** 1行を読む。知らない行・壊れた行は null（無視する）。 */
    fun parse(line: String): Msg? {
        val f = line.trim().split(Regex("\\s+"))
        if (f.isEmpty() || f[0].isEmpty()) return null
        return when (f[0].uppercase()) {
            "G" -> {
                if (f.size < 3) return null
                val gx = f[1].toFloatOrNull() ?: return null
                val gy = f[2].toFloatOrNull() ?: return null
                if (!gx.isFinite() || !gy.isFinite() || kotlin.math.abs(gx) > MAX_G || kotlin.math.abs(gy) > MAX_G) null
                else Msg.G(gx, gy)
            }
            "DRILL" -> {
                val name = f.getOrNull(1)?.uppercase() ?: return null
                if (name == "STOP") Msg.StopDrill
                else Drill.values().firstOrNull { it.name == name }?.let { Msg.StartDrill(it) }
            }
            "LESSON" -> f.getOrNull(1)?.toIntOrNull()?.let { Lesson.of(it) }?.let { Msg.StartLesson(it) }
            "VENUE" -> f.getOrNull(1)?.uppercase()?.let { n -> Venue.values().firstOrNull { it.name == n } }?.let { Msg.SetVenue(it) }
            "FINISH" -> Msg.Finish
            else -> null
        }
    }

    fun parsePacket(text: String): List<Msg> = text.lineSequence().mapNotNull { parse(it) }.toList()
}

/** One listener and two disjoint consumers. A JSON datagram can never emit a scoring event. */
internal class NetworkPackets {
    val vehicle = SonnetVehicleSource()

    fun read(packet: DatagramPacket, nowMs: Long): List<NetProtocol.Msg> {
        if (packet.length !in 1..LIMIT) return emptyList()
        val text = try {
            packet.data.decodeToString(packet.offset, packet.offset + packet.length, throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return emptyList()
        }
        val first = text.firstOrNull { !it.isWhitespace() && it != '\uFEFF' }
        if (first == '{' || first == '[') {
            // Even unknown, broken and multiline JSON stays off the text command path.
            if (first == '{') vehicle.receive(text, packet.socketAddress, nowMs)
            return emptyList()
        }
        return NetProtocol.parsePacket(text)
    }

    companion object {
        // Receive one extra byte so a truncated datagram is never accepted as a complete command.
        const val LIMIT = 2048
    }
}

/**
 * ネットワーク入力ソース。UDP 47474 で待ち受け、G はサンプルとして、命令は onCommand へ渡す（どちらもメインスレッド）。
 * 実機のヘッドユニットでも、同じネットワークの PC（Godot など）から G を受け取れる。
 */
class NetGSource(private val listenPort: Int = NetProtocol.PORT) : GSource {
    override val name = "ネットワーク（UDP $listenPort）"
    var onCommand: ((NetProtocol.Msg) -> Unit)? = null
    /** 待ち受けの状態が変わったとき（開けなかったときなど）。メインスレッド。 */
    var onStatus: (() -> Unit)? = null
    /** 最後に受け取った送り主（表示用）。 */
    @Volatile var lastSender: String? = null
        private set
    @Volatile var error: String? = null
        private set

    @Volatile private var packets = NetworkPackets()
    internal val vehicle: VehicleSource get() = packets.vehicle

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    override fun start(listener: (GSample) -> Unit) {
        stop()
        val session = NetworkPackets()
        packets = session
        running = true
        error = null
        thread = Thread {
            val s = try {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    soTimeout = 500
                    bind(InetSocketAddress(listenPort))
                }
            } catch (e: Exception) {
                error = "UDP $listenPort を開けません: ${e.message}"
                Log.w("GFlow", "net bind failed", e)
                main.post { if (running && packets === session) onStatus?.invoke() }
                return@Thread
            }
            Log.i("GFlow", "net listening on UDP $listenPort")
            socket = s
            val buf = ByteArray(NetworkPackets.LIMIT + 1)
            while (running && packets === session) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    s.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (e: Exception) {
                    if (running) Log.w("GFlow", "net receive stopped", e)
                    break
                }
                val now = SystemClock.elapsedRealtimeNanos()
                lastSender = packet.address?.hostAddress
                val msgs = session.read(packet, now / 1_000_000L)
                if (msgs.isEmpty()) continue
                main.post {
                    for (m in msgs) {
                        if (!running || packets !== session) return@post
                        if (m is NetProtocol.Msg.G) listener(GSample(m.gx, m.gy, now)) else onCommand?.invoke(m)
                    }
                }
            }
            s.close()
        }.apply { name = "gflow-net"; isDaemon = true; start() }
    }

    override fun stop() {
        running = false
        socket?.close()
        socket = null
        thread?.join(700)
        thread = null
        packets.vehicle.clear()
        lastSender = null
    }

    companion object {
        /** この端末の IPv4 アドレス（送る側に教える用）。 */
        fun localAddresses(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
