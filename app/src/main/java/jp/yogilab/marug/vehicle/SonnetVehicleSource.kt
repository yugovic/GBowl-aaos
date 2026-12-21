package jp.yogilab.marug.vehicle

import java.net.SocketAddress

/** Sonnet Drive v1 is display-only. This package has no dependency on GSource or the scorer. */
internal class SonnetVehicleSource : VehicleSource {
    private var peer: SocketAddress? = null
    private var lastSeq = 0L
    private var lastSenderMs = -1L
    private var lastValidMs: Long? = null
    private var hello: SonnetMessage.Hello? = null
    private var helloMs = 0L
    private val fields = Channels()

    fun receive(json: String, sender: SocketAddress, nowMs: Long) {
        val msg = SonnetMessage.decode(json) ?: return
        synchronized(this) {
            val expired = lastValidMs?.let { nowMs - it >= TIMEOUT_MS } == true
            // G and veh use different sockets. Only veh competes for this stream.
            if (sender != peer) {
                if (lastValidMs != null && !expired) return
                clear()
                peer = sender
            }
            when (msg) {
                is SonnetMessage.Hello -> {
                    if (!msg.compatible) fields.clear()
                    else if (hello != null && hello?.gpsPlaceholder != msg.gpsPlaceholder) fields.clearGps()
                    hello = msg
                    helloMs = nowMs
                    // Neither a hello nor a legacy G packet is evidence of fresh telemetry.
                }
                is SonnetMessage.Frame -> {
                    if (hello?.compatible == false) return
                    if (expired) {
                        // Restart after silence. Never reuse previous low-frequency values.
                        if (lastSeq == msg.seq && lastSenderMs == msg.ms) return
                        fields.clear()
                        lastSeq = 0
                        lastSenderMs = -1
                        if (helloMs <= (lastValidMs ?: -1)) hello = null
                    }
                    // Allow gaps (UDP loss) and equal ms, but never roll a live stream back.
                    if (msg.seq <= lastSeq || msg.ms < lastSenderMs) return
                    if (msg.full) fields.clear()
                    // A malformed or extension-only datagram must not lock out subsequent v1 frames.
                    if (fields.merge(msg.signals, nowMs)) {
                        lastSeq = msg.seq
                        lastSenderMs = msg.ms
                        lastValidMs = nowMs
                    }
                }
            }
        }
    }

    @Synchronized
    fun clear() {
        peer = null
        lastSeq = 0
        lastSenderMs = -1
        lastValidMs = null
        hello = null
        helloMs = 0
        fields.clear()
    }

    @Synchronized
    override fun snapshot(nowMs: Long): VehicleSnapshot {
        if (hello?.compatible == false) return VehicleSnapshot(Origin.SIM, Reception.UNSUPPORTED)
        val last = lastValidMs ?: return VehicleSnapshot(Origin.SIM, Reception.WAITING)
        if (nowMs - last >= TIMEOUT_MS) return VehicleSnapshot(Origin.SIM, Reception.TIMEOUT)
        val signals = fields.read(nowMs)
        val state = if (signals.available == 20) Reception.LIVE else Reception.PARTIAL
        return VehicleSnapshot(Origin.SIM, state, signals, hello?.gpsPlaceholder)
    }

    companion object {
        const val TIMEOUT_MS = 3_000L
    }
}

private class Channel<T : Any>(private val ttlMs: Long, private val decode: (Any?) -> T?) {
    private var value: T? = null
    private var receivedMs = 0L

    fun update(raw: Any?, nowMs: Long): Boolean {
        value = decode(raw) // explicit null, wrong type or out of range invalidates just this key
        receivedMs = nowMs
        return value != null
    }

    fun clear() { value = null }
    fun at(nowMs: Long): T? = if (nowMs - receivedMs < ttlMs) value else null
}

/** Wire ranges from vehicle_signals.json. Silence of a single key expires independently. */
private class Channels {
    private val byName = mutableMapOf<String, Channel<*>>()
    private fun <T : Any> field(name: String, ttl: Long, convert: (Any?) -> T?): Channel<T> =
        Channel(ttl, convert).also { byName[name] = it }

    private fun number(name: String, min: Double, max: Double, ttl: Long = 500L) =
        field(name, ttl) { raw -> (raw as? Double)?.takeIf { it in min..max } }

    // IMU 30 Hz and speed/gear/GPS 10 Hz: 0.5 s. Switches 1–2 Hz: 2.5 s.
    // Temperature 0.2 Hz: 7.5 s while the rest of the stream is still alive.
    private val speed = number("speed_kmh", 0.0, 400.0)
    private val gear = field("gear", 500) { raw -> Gear.entries.find { it.name == raw } }
    private val brake = field("parking_brake", 2_500) { it as? Boolean }
    private val ignition = field("ignition", 2_500) { raw -> Ignition.entries.find { it.name == raw } }
    private val fuel = number("fuel_level_pct", 0.0, 100.0, 2_500)
    private val range = number("range_km", 0.0, 2_000.0, 2_500)
    private val temp = number("outside_temp_c", -40.0, 60.0, 7_500)
    private val night = field("night_mode", 2_500) { it as? Boolean }
    private val door = field("fuel_door_open", 2_500) { it as? Boolean }
    private val x = number("accel_lat_mps2", -60.0, 60.0)
    private val y = number("accel_long_mps2", -60.0, 60.0)
    private val z = number("accel_vert_mps2", -60.0, 80.0)
    private val pitch = number("pitch_rate_rps", -20.0, 20.0)
    private val roll = number("roll_rate_rps", -20.0, 20.0)
    private val yaw = number("yaw_rate_rps", -20.0, 20.0)
    private val lat = number("gps_lat_deg", -90.0, 90.0)
    private val lon = number("gps_lon_deg", -180.0, 180.0)
    private val alt = number("gps_alt_m", -500.0, 9_000.0)
    private val heading = number("gps_heading_deg", 0.0, 360.0)
    private val gpsSpeed = number("gps_speed_mps", 0.0, 120.0)

    fun clear() = byName.values.forEach { it.clear() }

    fun clearGps() {
        lat.clear()
        lon.clear()
        alt.clear()
        heading.clear()
        gpsSpeed.clear()
    }

    fun merge(delta: Map<String, Any?>, now: Long): Boolean {
        var valid = false
        for ((key, raw) in delta) {
            if (byName[key]?.update(raw, now) == true) valid = true
        }
        return valid
    }

    fun read(now: Long) = VehicleSignals(
        speedMps = speed.at(now)?.div(3.6),
        gear = gear.at(now),
        parkingBrake = brake.at(now),
        ignition = ignition.at(now),
        fuelFraction = fuel.at(now)?.div(100.0),
        rangeM = range.at(now)?.times(1_000.0),
        outsideTempC = temp.at(now),
        nightMode = night.at(now),
        fuelDoorOpen = door.at(now),
        accelXMps2 = x.at(now), accelYMps2 = y.at(now), accelZMps2 = z.at(now),
        pitchXRadS = pitch.at(now), rollYRadS = roll.at(now), yawZRadS = yaw.at(now),
        latitudeDeg = lat.at(now), longitudeDeg = lon.at(now), altitudeM = alt.at(now),
        headingDeg = heading.at(now)?.rem(360.0), // 359.99 may round to 360.0 on the wire.
        gpsSpeedMps = gpsSpeed.at(now),
    )
}
