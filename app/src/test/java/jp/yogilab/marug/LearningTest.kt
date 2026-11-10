package jp.yogilab.marug

import jp.yogilab.marug.TestWaves.Shape
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class LearningTest {
    // ---- レッスン ----

    @Test fun lessonsUnlockOneAfterAnotherPerVenue() {
        val p = LessonProgress()
        assertEquals(Lesson.L1, p.current(Venue.CAR))
        assertTrue(p.isUnlocked(Venue.CAR, Lesson.L1))
        assertFalse(p.isUnlocked(Venue.CAR, Lesson.L2))
        assertFalse("locked lessons are not recorded", p.record(Venue.CAR, Lesson.L3))
        assertTrue(p.record(Venue.CAR, Lesson.L1))
        assertFalse("clearing twice is not new", p.record(Venue.CAR, Lesson.L1))
        assertTrue(p.isUnlocked(Venue.CAR, Lesson.L2))
        assertEquals(1, p.cleared(Venue.CAR))
        assertEquals("other venues are separate", 0, p.cleared(Venue.SIM))
    }

    @Test fun lessonProgressRoundTripsAndToleratesJunk() {
        val p = LessonProgress()
        p.record(Venue.SIM, Lesson.L1); p.record(Venue.SIM, Lesson.L2); p.record(Venue.TOUCH, Lesson.L1)
        val q = LessonProgress.decode(p.encode())
        assertEquals(2, q.cleared(Venue.SIM))
        assertEquals(1, q.cleared(Venue.TOUCH))
        assertEquals(0, q.cleared(Venue.CAR))
        val junk = LessonProgress.decode("SIM=9;CAR=x;MOON=3;;TOUCH")
        assertEquals(6, junk.cleared(Venue.SIM))
        assertEquals(0, junk.cleared(Venue.CAR))
        assertNull(junk.current(Venue.SIM))
        assertEquals(0, LessonProgress.decode(null).cleared(Venue.TOUCH))
    }

    @Test fun lessonsFollowTheCurriculum() {
        assertEquals(listOf(Drill.MAP, Drill.HOLD, Drill.BRAKE, Drill.ENTRY, Drill.EXIT, Drill.RUN), Lesson.values().map { it.drill })
        assertEquals(listOf(4, 3, 3, 5, 5, 1), Lesson.values().map { it.reps })
        assertEquals(Lesson.L6, Lesson.of(6))
        assertNull(Lesson.L6.next)
    }

    // ---- 成長の記録 ----

    private val zone = ZoneId.of("Asia/Tokyo")
    private fun millis(date: String, hour: Int = 12) =
        LocalDate.parse(date).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun cornersOf(vararg shapes: Shape): List<RollAnalyzer.Corner> {
        val a = RollAnalyzer()
        var offset = 0.0
        for (shape in shapes) {
            TestWaves.play(11.0, startT = offset, curve = TestWaves.corner(shape)) { _, s -> a.feed(s) }
            offset += 11.0 + 1.0 / 60
        }
        return a.corners.toList()
    }

    @Test fun driveRecordSummarisesTheHandOffs() {
        val r = DriveRecord.of(cornersOf(Shape.ARC, Shape.L), Venue.SIM, 1L, 0.8)!!
        assertEquals(4, r.handOffs)
        assertEquals(2, r.arc)
        assertTrue("dip ${r.meanDip}", r.meanDip in 0.4..0.6)
        assertNull(DriveRecord.of(emptyList(), Venue.SIM, 1L, null))
    }

    @Test fun weeklyStatsAreWeightedAndKeepEmptyWeeks() {
        val h = GrowthHistory()
        // 2026-11-02(月)の週に2件、11-09(月)の週に1件。11-10 を「今」とする。
        h.add(DriveRecord(millis("2026-11-03"), Venue.SIM, 4, 2, 0.40, 0.5, null))
        h.add(DriveRecord(millis("2026-11-05"), Venue.SIM, 1, 1, 0.00, 1.0, null))
        h.add(DriveRecord(millis("2026-11-10", 9), Venue.SIM, 5, 5, 0.04, 0.9, 0.7))
        h.add(DriveRecord(millis("2026-11-10", 10), Venue.CAR, 2, 0, 0.90, 0.1, null))
        val w = h.weekly(millis("2026-11-10", 20), zone, Venue.SIM, weeks = 3)
        assertEquals(listOf("2026-10-26", "2026-11-02", "2026-11-09"), w.map { it.weekStart.toString() })
        assertEquals(0, w[0].drives)
        assertNull(w[0].meanDip)
        assertEquals(2, w[1].drives)
        assertEquals(5, w[1].handOffs)
        assertEquals(0.6, w[1].arcShare!!, 1e-9)              // 3 / 5
        assertEquals(0.32, w[1].meanDip!!, 1e-9)              // (0.40*4 + 0*1) / 5
        assertEquals(1.0, w[2].arcShare!!, 1e-9)
        assertEquals("CAR records are filtered out", 1, w[2].drives)
        assertEquals(2, h.weekly(millis("2026-11-10", 20), zone, null, weeks = 1).single().drives)
    }

    @Test fun historyRoundTripsDropsCorruptLinesAndIsCapped() {
        val h = GrowthHistory()
        h.add(DriveRecord(2000L, Venue.CAR, 3, 2, 0.1234, 0.8, 0.55))
        h.add(DriveRecord(1000L, Venue.TOUCH, 2, 2, 0.02, 0.95, null))
        val text = h.encode() + "\nbroken,line\n3000,MOON,1,1,0,1,\n4000,SIM,0,0,0,0,"
        val back = GrowthHistory.decode(text)
        assertEquals(listOf(1000L, 2000L), back.records.map { it.endMillis })
        assertEquals(0.1234, back.records[1].meanDip, 1e-4)
        assertEquals(0.55, back.records[1].bandRatio!!, 1e-4)
        assertNull(back.records[0].bandRatio)
        val big = GrowthHistory()
        repeat(GrowthHistory.MAX_RECORDS + 20) { big.add(DriveRecord(it.toLong(), Venue.SIM, 1, 1, 0.0, 1.0, null)) }
        assertEquals(GrowthHistory.MAX_RECORDS, big.records.size)
        assertEquals(20L, big.records.first().endMillis)
    }

    // ---- ネットワーク入力 ----

    @Test fun protocolParsesSamplesAndCommands() {
        assertEquals(NetProtocol.Msg.G(0.25f, -0.3f), NetProtocol.parse("G 0.25 -0.30"))
        assertEquals(NetProtocol.Msg.G(0.1f, 0.2f), NetProtocol.parse("  g\t0.1   0.2  "))
        assertEquals(NetProtocol.Msg.StartDrill(Drill.HOLD), NetProtocol.parse("DRILL hold"))
        assertEquals(NetProtocol.Msg.StopDrill, NetProtocol.parse("DRILL STOP"))
        assertEquals(NetProtocol.Msg.StartLesson(Lesson.L4), NetProtocol.parse("LESSON 4"))
        assertEquals(NetProtocol.Msg.SetVenue(Venue.SIM), NetProtocol.parse("VENUE sim"))
        assertEquals(NetProtocol.Msg.Finish, NetProtocol.parse("FINISH"))
    }

    @Test fun protocolIgnoresJunkAndImplausibleG() {
        for (line in listOf("", "   ", "G", "G 0.1", "G x y", "G NaN 0", "G 0 Infinity", "G 3.5 0", "DRILL FLY", "LESSON 9", "LESSON", "VENUE MOON", "HELLO"))
            assertNull("'$line'", NetProtocol.parse(line))
        val msgs = NetProtocol.parsePacket("G 0.1 0.2\njunk\nDRILL ENTRY\r\nG 0.2 0.3")
        assertEquals(listOf(NetProtocol.Msg.G(0.1f, 0.2f), NetProtocol.Msg.StartDrill(Drill.ENTRY), NetProtocol.Msg.G(0.2f, 0.3f)), msgs)
    }
}
