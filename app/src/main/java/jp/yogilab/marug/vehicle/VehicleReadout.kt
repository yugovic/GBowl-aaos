package jp.yogilab.marug.vehicle

import java.util.Locale

/** Format once per refresh, not on each canvas frame. No raw network strings reach the UI. */
internal class VehicleReadout(val snapshot: VehicleSnapshot) {
    private val s = snapshot.signals
    private val missing = "—"
    private fun Double?.n(pattern: String): String = this?.let { String.format(Locale.US, pattern, it) } ?: missing
    private fun Boolean?.state(on: String, off: String) = when (this) { true -> on; false -> off; null -> missing }
    val origin = snapshot.origin.name
    val connected = snapshot.reception == Reception.LIVE || snapshot.reception == Reception.PARTIAL
    val status = when (snapshot.reception) {
        Reception.WAITING -> "車両信号を待機中"
        Reception.LIVE -> "受信中"
        Reception.PARTIAL -> "一部欠損"
        Reception.TIMEOUT -> "車両信号なし"
        Reception.UNSUPPORTED -> "座標・仕様を確認"
    }
    val coverage = "${s.available} / 20"
    val speed = s.speedMps?.times(3.6).n("%.1f km/h")
    val gear = s.gear?.name ?: missing
    val fuel = s.fuelFraction?.times(100.0).n("%.1f%%")
    val range = s.rangeM?.div(1_000.0).n("%.0f km")
    val gpsNote = when (snapshot.gpsPlaceholder) {
        true -> "基準点は仮置き"
        false -> "基準点を指定"
        null -> "基準点は未確認"
    }
    val primary = listOf("車速" to speed, "ギア" to gear, "燃料" to fuel, "航続距離" to range)
    val vehicle = listOf(
        "イグニッション" to (s.ignition?.name ?: missing),
        "駐車ブレーキ" to s.parkingBrake.state("ON", "OFF"),
        "給油口" to s.fuelDoorOpen.state("開", "閉"),
        "夜間モード" to s.nightMode.state("ON", "OFF"),
        "外気温" to s.outsideTempC.n("%.1f °C"),
    )
    val motion = listOf(
        "X   横加速度" to s.accelXMps2.n("%+.2f m/s²"),
        "Y   前後加速度" to s.accelYMps2.n("%+.2f m/s²"),
        "Z   上下・重力込" to s.accelZMps2.n("%+.2f m/s²"),
        "X   ピッチ" to s.pitchXRadS.n("%+.3f rad/s"),
        "Y   ロール" to s.rollYRadS.n("%+.3f rad/s"),
        "Z   ヨー" to s.yawZRadS.n("%+.3f rad/s"),
    )
    val gps = listOf(
        "緯度" to s.latitudeDeg.n("%.7f°"),
        "経度" to s.longitudeDeg.n("%.7f°"),
        "高度" to s.altitudeM.n("%.1f m"),
        "車体方位" to s.headingDeg.n("%.1f°"),
        "GPS速度" to s.gpsSpeedMps.n("%.2f m/s"),
    )
    val summary = "$origin、$status、$coverage。車速 $speed、ギア $gear、燃料 $fuel、航続距離 $range。"
    val description = summary + (vehicle + motion + gps).joinToString("、") { "${it.first} ${it.second}" } + "。$gpsNote。"
}
