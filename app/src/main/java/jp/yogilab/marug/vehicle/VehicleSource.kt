package jp.yogilab.marug.vehicle

/** Read-only app boundary. Use elapsedRealtime (not UTC or the sender's boot clock). */
internal fun interface VehicleSource {
    fun snapshot(nowMs: Long): VehicleSnapshot
}

// The only implementation in this app is SIM. A future vehicle adapter owns its
// permissions, availability and coordinate conversion; it must not fall back to SIM.
internal enum class Origin { SIM, VEHICLE }
internal enum class Reception { WAITING, LIVE, PARTIAL, TIMEOUT, UNSUPPORTED }
internal enum class Gear { P, R, N, D }
internal enum class Ignition { OFF, ACC, ON, START }

/**
 * Nullable = unavailable, invalid or expired. Speed is magnitude even in R.
 * Level vehicle coordinates X right, Y forward, Z up (including gravity).
 * Rates are right handed: positive pitch nose up, roll right down, yaw left.
 * WGS84 heading describes the nose, clockwise from north, not travel direction.
 */
internal data class VehicleSignals(
    val speedMps: Double? = null,
    val gear: Gear? = null,
    val parkingBrake: Boolean? = null,
    val ignition: Ignition? = null,
    val fuelFraction: Double? = null,
    val rangeM: Double? = null,
    val outsideTempC: Double? = null,
    val nightMode: Boolean? = null,
    val fuelDoorOpen: Boolean? = null,
    val accelXMps2: Double? = null,
    val accelYMps2: Double? = null,
    val accelZMps2: Double? = null,
    val pitchXRadS: Double? = null,
    val rollYRadS: Double? = null,
    val yawZRadS: Double? = null,
    val latitudeDeg: Double? = null,
    val longitudeDeg: Double? = null,
    val altitudeM: Double? = null,
    val headingDeg: Double? = null,
    val gpsSpeedMps: Double? = null,
) {
    val available = listOfNotNull(
        speedMps, gear, parkingBrake, ignition, fuelFraction, rangeM, outsideTempC, nightMode,
        fuelDoorOpen, accelXMps2, accelYMps2, accelZMps2, pitchXRadS, rollYRadS, yawZRadS,
        latitudeDeg, longitudeDeg, altitudeM, headingDeg, gpsSpeedMps,
    ).size
}

internal data class VehicleSnapshot(
    val origin: Origin,
    val reception: Reception,
    val signals: VehicleSignals = VehicleSignals(),
    val gpsPlaceholder: Boolean? = null,
)
