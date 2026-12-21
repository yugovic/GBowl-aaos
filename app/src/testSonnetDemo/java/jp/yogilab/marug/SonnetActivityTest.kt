package jp.yogilab.marug

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import jp.yogilab.marug.vehicle.Reception
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.time.Duration

/** Real UDP to MainActivity in an API 33 JVM sandbox. This is not a Mazda AVD test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "ja-rJP-w1200dp-h680dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SonnetActivityTest {
    private fun View.tree(): List<View> = listOf(this) +
        if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).tree() } else emptyList()

    private fun View.button(first: String): Button =
        tree().filterIsInstance<Button>().single { it.text.toString().substringBefore('\n') == first }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun until(message: String, condition: () -> Boolean) {
        repeat(80) {
            if (condition()) return
            Thread.sleep(5) // socket reader is a real background thread
            advance(25)
        }
        fail(message)
    }

    private fun capture(root: View, name: String) {
        val directory = System.getenv("GFLOW_CAPTURE_DIR") ?: return
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dest = File(directory, "$name.png")
        dest.parentFile?.mkdirs()
        dest.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }

    @Test fun launchSelectNetworkReceiveToggleTimeOutFinishAndRestart() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = controller.get()
            // Robolectric does not play real sound. Do not spin its unthrottled AudioTrack shadow.
            ReflectionHelpers.getField<SoundFx>(app, "sound").stop()
            val root = app.findViewById<ViewGroup>(android.R.id.content)
            val bowl = root.tree().filterIsInstance<GBowlView>().single()
            val mode = root.button("デモ走行")
            mode.performClick()
            if (!bowl.netMode) mode.performClick() // optional hardware sensor
            assertTrue(bowl.netMode)
            val net = ReflectionHelpers.getField<NetGSource>(app, "netSource")
            val engine = ReflectionHelpers.getField<ScoreEngine>(app, "engine")
            assertEquals(Reception.WAITING, bowl.vehicleReadout?.snapshot?.reception)
            val local = InetAddress.getByName("127.0.0.1")
            DatagramSocket(0, local).use { sim ->
                DatagramSocket(0, local).use { legacy ->
                    fun DatagramSocket.sendText(text: String) {
                        val bytes = text.toByteArray()
                        send(DatagramPacket(bytes, bytes.size, local, NetProtocol.PORT))
                    }
                    val hello = checkNotNull(javaClass.getResource("/sonnet/hello.json")).readText()
                    val full = checkNotNull(javaClass.getResource("/sonnet/full.json")).readText()
                    until("NETWORK did not receive vehicle UDP") {
                        check(net.error == null) { net.error.orEmpty() }
                        if (bowl.vehicleReadout?.snapshot?.reception == Reception.LIVE) true
                        else { sim.sendText(hello); sim.sendText(full); false }
                    }
                    assertEquals(20, bowl.vehicleReadout?.snapshot?.signals?.available)
                    assertEquals(0f, engine.peakG, 0f)
                    assertNull(bowl.coach.score)
                    assertEquals("72.0 km/h", bowl.vehicleReadout?.speed)
                    legacy.sendText("VENUE SIM\nDRILL HOLD\nG -0.40 0\n")
                    until("legacy G and HOLD lost") {
                        engine.peakG == 0.40f && bowl.caption?.contains("一定ホールド") == true
                    }
                    capture(root, "01-dashboard")
                    root.button("SIM 車両").performClick()
                    assertTrue(bowl.showVehicleDetails)
                    assertTrue(bowl.createAccessibilityNodeInfo().contentDescription.contains("基準点は仮置き"))
                    capture(root, "02-signals")
                    advance(3_250)
                    assertEquals(Reception.TIMEOUT, bowl.vehicleReadout?.snapshot?.reception)
                    assertEquals(0, bowl.vehicleReadout?.snapshot?.signals?.available)
                    capture(root, "03-timeout")
                    assertEquals(0.4f, engine.peakG, 0f)
                    root.button("Gボウル").performClick()
                    assertFalse(bowl.showVehicleDetails)
                    legacy.sendText("FINISH\n")
                    until("FINISH did not open review") { ShadowDialog.getLatestDialog()?.isShowing == true }
                    val review = ShadowDialog.getLatestDialog().window!!.decorView
                    assertTrue(review.tree().filterIsInstance<TextView>().any { it.text.contains("ネットワーク入力の評価") })
                    assertNull(bowl.vehicleReadout)
                    review.button("次の走行へ").performClick()
                    advance(220)
                    ReflectionHelpers.getField<SoundFx>(app, "sound").stop()
                    assertEquals(Reception.WAITING, bowl.vehicleReadout?.snapshot?.reception)
                    assertEquals(0f, engine.peakG, 0f)
                    // A new network session can start at seq=1. A background pause must clear it.
                    until("new session did not accept frame") {
                        if (bowl.vehicleReadout?.snapshot?.reception == Reception.LIVE) true
                        else { sim.sendText(full); false }
                    }
                    root.button("SIM 車両").performClick()
                    controller.pause()
                    assertNull(bowl.vehicleReadout)
                    assertFalse(bowl.showVehicleDetails)
                    controller.resume()
                    ReflectionHelpers.getField<SoundFx>(app, "sound").stop()
                    advance(210)
                    assertEquals(Reception.WAITING, bowl.vehicleReadout?.snapshot?.reception)
                    mode.performClick()
                    advance(350)
                    assertFalse(bowl.netMode)
                    assertNull(bowl.vehicleReadout)
                    assertFalse(root.button("水平補正").isEnabled)
                }
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
