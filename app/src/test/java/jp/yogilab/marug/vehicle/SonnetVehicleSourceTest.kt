package jp.yogilab.marug.vehicle

import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Locale

class SonnetVehicleSourceTest {
    private val sim = SonnetVehicleSource()
    private val peer = InetSocketAddress("127.0.0.1", 40000)
    private val other = InetSocketAddress("127.0.0.1", 40001)
    private fun fixture(name: String) = checkNotNull(javaClass.getResource("/sonnet/$name.json")).readText()
    private fun packet(seq: Int, fields: String, full: Boolean = false, ms: Int = seq * 33) =
        """{"v":1,"t":"veh","seq":$seq,"ms":$ms,"full":$full,"sig":{$fields}}"""
    private fun add(text: String, now: Long = 0L) = sim.receive(text, peer, now)
    private fun signals(now: Long = 0L) = sim.snapshot(now).signals

    @Test fun fullV1MapsEveryUnitAxisFlagAndPrecision() {
        add(fixture("hello").replace("\"sim\"", "\"real\""))
        assertEquals(Reception.WAITING, sim.snapshot(0).reception)
        add(fixture("full"))
        val snapshot = sim.snapshot(0)
        assertEquals(Origin.SIM, snapshot.origin)
        assertEquals(Reception.LIVE, snapshot.reception)
        assertEquals(true, snapshot.gpsPlaceholder)
        assertEquals(20, snapshot.signals.available)
        assertEquals(VehicleSignals(
            speedMps = 20.0, gear = Gear.D, parkingBrake = false, ignition = Ignition.ON,
            fuelFraction = 0.8, rangeM = 540_000.0, outsideTempC = 18.0,
            nightMode = false, fuelDoorOpen = false,
            accelXMps2 = -3.92, accelYMps2 = 0.19, accelZMps2 = 9.81,
            pitchXRadS = 0.012, rollYRadS = -0.02, yawZRadS = 0.196,
            latitudeDeg = 35.0001234, longitudeDeg = 139.0004567,
            altitudeM = 22.5, headingDeg = 301.2, gpsSpeedMps = 20.0,
        ), snapshot.signals)
    }

    @Test fun joinInProgressDeltaAndFullReplacement() {
        add(packet(430, """"gear":"R","gps_heading_deg":360,"future":{"gear":"X"}"""))
        assertEquals(VehicleSignals(gear = Gear.R, headingDeg = 0.0), signals())
        assertNull(sim.snapshot(0).gpsPlaceholder)
        add(packet(435, """"speed_kmh":18,"gps_speed_mps":4.8"""), 20)
        assertEquals(5.0, signals(20).speedMps)
        assertEquals(4.8, signals(20).gpsSpeedMps)
        assertEquals(Gear.R, signals(20).gear)
        add(packet(436, """"accel_vert_mps2":9.81""", full = true), 60)
        assertEquals(VehicleSignals(accelZMps2 = 9.81), signals(60))
        assertEquals(Reception.PARTIAL, sim.snapshot(60).reception)
    }

    @Test fun staleKeysExpireSeparatelyWhileFastDataArrives() {
        add(fixture("full"))
        assertEquals(20, signals(499).available)
        assertNull(signals(500).gear)
        assertNull(signals(500).latitudeDeg)
        assertNull(signals(500).yawZRadS)
        for (i in 1..7) add(packet(i + 1, """"speed_kmh":36"""), i * 1_000L)
        assertEquals(VehicleSignals(speedMps = 10.0, outsideTempC = 18.0), signals(7_000))
        add(packet(9, """"speed_kmh":54"""), 7_450)
        assertEquals(18.0, signals(7_499).outsideTempC)
        assertEquals(VehicleSignals(speedMps = 15.0), signals(7_500))
    }

    @Test fun timeoutAtThreeSecondsEvenWithHelloUnknownKeysAndInvalidPackets() {
        add(fixture("full"), 10)
        add(fixture("hello"), 1_500)
        add(packet(2, """"new_key":14"""), 2_200)
        add(packet(3, """"speed_kmh":"99""""), 2_450)
        assertEquals(18.0, signals(3_009).outsideTempC)
        assertEquals(Reception.TIMEOUT, sim.snapshot(3_010).reception)
        assertEquals(VehicleSignals(), signals(3_010))
        add(packet(50, """"speed_kmh":90"""), 3_011)
        assertEquals(VehicleSignals(speedMps = 25.0), signals(3_011))
    }

    @Test fun duplicateOutOfOrderAndRegressingSenderClockCannotOverwriteLiveData() {
        add(packet(5, """"speed_kmh":36""", ms = 100), 5)
        add(packet(5, """"speed_kmh":72""", ms = 101), 10)
        add(packet(4, """"speed_kmh":90""", full = true), 20)
        add(packet(6, """"speed_kmh":108""", ms = 99), 30)
        assertEquals(10.0, signals(30).speedMps)
        add(packet(8, """"gear":"P"""", ms = 100), 40)
        assertEquals(VehicleSignals(speedMps = 10.0, gear = Gear.P), signals(40))
        add(packet(1, """"gear":"N"""", full = true, ms = 0), 3_100)
        assertEquals(VehicleSignals(gear = Gear.N), signals(3_100))
    }

    @Test fun independentEndpointsNeverMixAndStopClearsSession() {
        add(fixture("hello"))
        add(fixture("full"))
        sim.receive(packet(2, """"gear":"P""""), other, 50)
        sim.receive(fixture("hello").replace("aaos_level_xyz", "other"), other, 51)
        assertEquals(Gear.D, signals(51).gear)
        assertEquals(Reception.LIVE, sim.snapshot(51).reception)
        sim.receive(packet(1, """"gear":"P""""), other, 3_100)
        assertEquals(VehicleSignals(gear = Gear.P), signals(3_100))
        assertNull(sim.snapshot(3_100).gpsPlaceholder)
        sim.clear()
        assertEquals(VehicleSnapshot(Origin.SIM, Reception.WAITING), sim.snapshot(3_101))
        add(fixture("full"), 3_102)
        assertEquals(Reception.LIVE, sim.snapshot(3_102).reception)
    }

    @Test fun incompatibleFrameFailsClosedAndNeverTakesOverTheSystem() {
        add(fixture("hello").replace("aaos_level_xyz", "other"))
        add(fixture("full"))
        assertEquals(Reception.UNSUPPORTED, sim.snapshot(0).reception)
        assertEquals(VehicleSignals(), signals())
        add(fixture("hello").replace("true", "false"), 500)
        add(fixture("full"), 501)
        assertEquals(false, sim.snapshot(501).gpsPlaceholder)
        assertEquals(Origin.SIM, sim.snapshot(501).origin)
    }

    @Test fun invalidTypedValuesClearOnlyAffectedFields() {
        add(fixture("full"))
        add(packet(2, """
            "speed_kmh":"36","gear":"S","ignition":7,"parking_brake":1,
            "night_mode":"true","fuel_door_open":null,"fuel_level_pct":101,
            "range_km":-1,"outside_temp_c":-41,
            "accel_lat_mps2":61,"accel_long_mps2":-61,"accel_vert_mps2":81,
            "roll_rate_rps":1e999,"pitch_rate_rps":[],"yaw_rate_rps":21,
            "gps_lat_deg":90.1,"gps_lon_deg":-181,"gps_alt_m":9001,"gps_heading_deg":-1,
            "gps_speed_mps":0.0
        """))
        assertEquals(VehicleSignals(gpsSpeedMps = 0.0), signals())
    }

    @Test fun validBoundaryZeroAndFalseAreNotMissing() {
        add(packet(1, """
            "gear":"P","ignition":"OFF","speed_kmh":0,"fuel_level_pct":0,
            "parking_brake":true,"night_mode":false,"fuel_door_open":false,
            "gps_lat_deg":-90,"gps_lon_deg":180,"gps_heading_deg":0,
            "accel_lat_mps2":-60,"accel_vert_mps2":80,"yaw_rate_rps":-20
        """))
        assertEquals(13, signals().available)
        assertEquals(false, signals().nightMode)
        assertEquals(0.0, signals().fuelFraction)
        assertEquals(-90.0, signals().latitudeDeg)
        assertEquals(Ignition.OFF, signals().ignition)
    }

    @Test fun strictJsonHeaderRejectsMalformedVersionsDuplicatesAndTrailingData() {
        val valid = packet(1, """"gear":"D"""")
        val bad = listOf(
            "", "{}", "[$valid]", valid.dropLast(1), valid + " FINISH", valid + valid,
            valid.replace("\"v\":1", "\"v\":2"), valid.replace("\"v\":1", "\"v\":\"1\""),
            valid.replace("\"v\":1", "\"v\":1,\"v\":1"), valid.replace("veh", "other"),
            valid.replace("\"seq\":1", "\"seq\":0"), valid.replace("\"ms\":33", "\"ms\":-1"),
            valid.replace("\"ms\":33", "\"ms\":33.5"), valid.replace("\"ms\":33", "\"ms\":1e999"),
            valid.replace("\"seq\":1", "\"seq\":9999999999999999999999999"),
            valid.replace("false", "\"false\""), valid.replace("false", "null"),
            valid.replace("\"D\"", "\"D\",\"gear\":\"N\""), valid.replace("\"D\"", "NaN"),
            valid.replace("\"D\"", "[".repeat(30) + "1" + "]".repeat(30)),
            valid.replace("\"D\"", "\"${"z".repeat(2100)}\""),
        )
        bad.forEach { assertNull(it.take(120), SonnetMessage.decode(it)) }
        assertNotNull(SonnetMessage.decode(valid))
    }

    @Test fun displayFormatsAllTwentyWithoutLeakingStaleNumbers() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            add(fixture("hello"))
            add(fixture("full"))
            val v = VehicleReadout(sim.snapshot(0))
            assertEquals(20, v.primary.size + v.vehicle.size + v.motion.size + v.gps.size)
            assertEquals("72.0 km/h", v.speed)
            assertEquals("80.0%", v.fuel)
            assertEquals("540 km", v.range)
            assertEquals("基準点は仮置き", v.gpsNote)
            assertTrue(v.description.contains("35.0001234°"))
            assertTrue(v.description.contains("-3.92 m/s²"))
            assertTrue(v.description.contains("+0.196 rad/s"))
            val expired = VehicleReadout(sim.snapshot(3_000))
            assertEquals("車両信号なし", expired.status)
            assertTrue((expired.primary + expired.vehicle + expired.motion + expired.gps).all { it.second == "—" })
            assertFalse(expired.description.contains("35.0001234"))
        } finally { Locale.setDefault(old) }
    }

    @Test fun unknownOrInvalidOnlyPacketCannotPinSequenceOrKeepDataAlive() {
        add(packet(900_000, """"new_key":1,"gear":"invalid""""))
        add(fixture("full"), 1)
        assertEquals(20, signals(1).available)
        add(packet(900_000, """"new_key":2"""), 2)
        add(packet(2, """"speed_kmh":108"""), 3)
        assertEquals(30.0, signals(3).speedMps)
        add(packet(3, """"fuel_level_pct":-1"""), 2_900)
        assertEquals(Reception.TIMEOUT, sim.snapshot(3_003).reception)
    }

    @Test fun gpsReferenceChangeCannotRelabelOldCoordinates() {
        add(fixture("hello"))
        add(fixture("full"))
        add(fixture("hello").replace("true", "false"), 20)
        val next = sim.snapshot(20)
        assertEquals(false, next.gpsPlaceholder)
        assertNull(next.signals.latitudeDeg)
        assertNull(next.signals.longitudeDeg)
        assertNull(next.signals.headingDeg)
        assertEquals(15, next.signals.available)
        add(packet(2, """"gps_lat_deg":-12.1234567"""), 30)
        assertEquals(-12.1234567, signals(30).latitudeDeg)
        assertEquals(16, signals(30).available)
    }

    @Test fun validNonDrivingStatesAreDisplayedAsSent() {
        add(packet(1, """"gear":"N","ignition":"ACC","night_mode":true,"fuel_door_open":true"""))
        val s = signals()
        assertEquals(Gear.N, s.gear)
        assertEquals(Ignition.ACC, s.ignition)
        assertEquals(true, s.nightMode)
        assertEquals(true, s.fuelDoorOpen)
        assertNull(s.parkingBrake)
        assertNull(s.speedMps)
    }
}
