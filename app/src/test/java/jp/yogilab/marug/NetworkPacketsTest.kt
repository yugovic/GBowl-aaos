package jp.yogilab.marug

import jp.yogilab.marug.vehicle.Reception
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos

class NetworkPacketsTest {
    private val address = InetSocketAddress("127.0.0.1", 42101)
    private fun packet(s: String): DatagramPacket {
        val bytes = ("XX" + s + "YY").toByteArray()
        return DatagramPacket(bytes, 2, bytes.size - 4, address)
    }

    @Test fun commandsAndSamplesContinueToUseTheOriginalMultilineParser() {
        val p = NetworkPackets()
        val text = "VENUE SIM\nDRILL HOLD\nG -0.4 0.1\nLESSON 1\nDRILL STOP\nFINISH\n"
        val expected = NetProtocol.parsePacket(text)
        assertEquals(6, expected.size)
        assertEquals(expected, p.read(packet(text), 0))
        assertEquals(Reception.WAITING, p.vehicle.snapshot(0).reception)
        assertTrue(p.read(packet("G NaN 0\nG 4 0\nG -2 Infinity\nMOCK-G 1 2 3"), 1).isEmpty())
    }

    @Test fun jsonIsNeverACommandEvenWhenDamagedOrMultiline() {
        val p = NetworkPackets()
        listOf(
            """{"t":"unknown","v":1}""", """{"t":"veh","v":3}""",
            " {\"t\":\"veh\"\nG 1 1\nFINISH\n", "\uFEFF{broken\nVENUE CAR",
            "[\nDRILL STOP\n]", "G 0 0\n" + " ".repeat(2048),
            """{"t":"veh","v":1,"seq":1,"ms":0,"full":true,"sig":{"cmd":"FINISH\nG 1 2"}}""",
        ).forEach { assertTrue(p.read(packet(it), 10).isEmpty()) }
        val bad = byteArrayOf(0xC3.toByte(), 0x28) + "\nFINISH".toByteArray()
        assertTrue(p.read(DatagramPacket(bad, bad.size, address), 12).isEmpty())
        assertEquals(Reception.WAITING, p.vehicle.snapshot(12).reception)
        assertEquals(listOf(NetProtocol.Msg.Finish), p.read(packet("FINISH"), 15))
    }

    private data class Result(
        val samples: Int, val game: Double, val coach: DriveCoach.Summary, val corners: RollAnalyzer.Summary,
        val attempts: List<DrillCoach.Attempt>, val finished: Int,
    )

    /** Deterministic 30 Hz. Compare every summary field except the random session UUID. */
    private fun drive(mixed: Boolean): Result {
        val input = NetworkPackets()
        val coach = DriveCoach()
        val game = ScoreEngine()
        val roll = RollAnalyzer()
        val attempts = mutableListOf<DrillCoach.Attempt>()
        var drill: DrillCoach? = null
        var venue: Venue? = null
        var samples = 0
        var finished = 0
        fun route(text: String, ms: Long) {
            val messages = if (mixed) input.read(packet(text), ms) else NetProtocol.parsePacket(text)
            for (m in messages) when (m) {
                is NetProtocol.Msg.SetVenue -> venue = m.venue
                is NetProtocol.Msg.StartDrill -> drill = DrillCoach(m.drill, checkNotNull(venue))
                is NetProtocol.Msg.G -> {
                    val s = GSample(m.gx, m.gy, (1_000L + ms) * 1_000_000L)
                    samples++
                    game.feed(s)
                    coach.feed(s)
                    drill?.feed(s, roll.feed(s))?.let { attempts.add(it) }
                }
                NetProtocol.Msg.Finish -> finished++
                else -> error("Unexpected command $m")
            }
        }
        route("VENUE SIM\nDRILL HOLD", 0)
        repeat(740) { i ->
            val ms = i * 1_000L / 30
            val t = (i % 240) / 30.0
            val u = minOf(1.0, t - 1, 7 - t).coerceAtLeast(0.0)
            val x = -0.2 * (1 - cos(PI * u))
            route(String.format(Locale.US, "G %.4f 0.0000", x), ms)
            if (mixed) {
                // Deliberately different acceleration. Feeding this into either coach would diverge.
                route("""{"t":"veh","v":1,"seq":${i+1},"ms":$ms,"full":${i%150 == 0},"sig":{"speed_kmh":72,"accel_lat_mps2":12.2,"accel_long_mps2":-9.8}}""", ms)
            }
        }
        if (mixed) assertEquals(20.0, input.vehicle.snapshot(24_650).signals.speedMps)
        route("FINISH", 24_680)
        return Result(samples, game.score, coach.summary().copy(id = ""), roll.summary(), attempts, finished)
    }

    @Test fun same740GSamplesScoresDrillAndFinishWithAndWithout740VehicleFrames() {
        val baseline = drive(false)
        val mixed = drive(true)
        assertEquals(740, baseline.samples)
        assertEquals(1, baseline.finished)
        assertTrue(baseline.game > 0)
        assertNotNull(baseline.coach.score)
        assertEquals(listOf(true, true, true), baseline.attempts.map { it.passed })
        assertEquals(baseline, mixed)
        println("Legacy vs mixed identical. $mixed")
    }

    @Test fun loopbackTwoSocketsShareOneDestinationWithoutMixingInputs() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val p = NetworkPackets()
        DatagramSocket(0, loopback).use { rx ->
            rx.soTimeout = 2_000
            DatagramSocket(0, loopback).use { legacy ->
                DatagramSocket(0, loopback).use { sim ->
                    fun receive(tx: DatagramSocket, text: String, ms: Long): List<NetProtocol.Msg> {
                        val wire = text.toByteArray()
                        tx.send(DatagramPacket(wire, wire.size, loopback, rx.localPort))
                        val d = DatagramPacket(ByteArray(NetworkPackets.LIMIT + 1), NetworkPackets.LIMIT + 1)
                        rx.receive(d)
                        return p.read(d, ms)
                    }
                    val full = checkNotNull(javaClass.getResource("/sonnet/full.json")).readText()
                    assertTrue(receive(sim, full, 10).isEmpty())
                    assertEquals(Reception.LIVE, p.vehicle.snapshot(10).reception)
                    assertEquals(listOf(NetProtocol.Msg.G(-0.4f, 0f)), receive(legacy, "G -0.4 0", 50))
                    assertEquals(20, p.vehicle.snapshot(50).signals.available)
                    assertEquals(listOf(NetProtocol.Msg.Finish), receive(legacy, "FINISH", 3_010))
                    assertEquals(Reception.TIMEOUT, p.vehicle.snapshot(3_010).reception)
                }
            }
        }
    }
}
