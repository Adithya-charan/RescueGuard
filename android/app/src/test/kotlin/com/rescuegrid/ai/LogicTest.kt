package com.rescuegrid.ai

import com.rescuegrid.ai.data.ActiveAlert
import com.rescuegrid.ai.data.Analytics
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.DisasterEvent
import com.rescuegrid.ai.data.Message
import com.rescuegrid.ai.data.MessageRow
import com.rescuegrid.ai.data.Outline
import com.rescuegrid.ai.data.PortalPin
import com.rescuegrid.ai.data.RiskAssessment
import com.rescuegrid.ai.data.RiskLevel
import com.rescuegrid.ai.data.Stage
import com.rescuegrid.ai.data.Warning
import com.rescuegrid.ai.data.inForce
import com.rescuegrid.ai.data.isPrivateHost
import com.rescuegrid.mesh.AlertPayload
import com.rescuegrid.mesh.Channels
import com.rescuegrid.mesh.MsgType
import com.rescuegrid.mesh.PayloadCodec
import com.rescuegrid.mesh.ReceiptPayload
import com.rescuegrid.mesh.Receipts
import com.rescuegrid.mesh.SosPayload
import com.rescuegrid.mesh.StatusPayload
import com.rescuegrid.mesh.TextPayload
import kotlinx.serialization.KSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules behind what the screens claim: delivery, trust, risk, areas, figures and the portal PIN. */
class LogicTest {
    private val now = 1_800_000_000L

    private fun <T> message(
        id: String,
        type: MsgType,
        serializer: KSerializer<T>,
        body: T,
        sender: String = "citizen",
        role: Int = 0,
        name: String? = null,
        createdAt: Long = now,
        ref: String? = null,
        own: Boolean = false,
        encrypted: Boolean = false,
        edit: (MessageRow) -> MessageRow = { it },
    ): Message {
        val row = MessageRow(
            id = id, envelope = ByteArray(0), type = type.code, senderKeyId = sender, recipientKeyId = "",
            hopsLeft = 6, createdAt = createdAt, receivedAt = createdAt, expiresAt = createdAt + 3600, own = own,
            encrypted = encrypted, role = role, verifiedName = name, fromAuthority = false, content = null, ref = ref,
        )
        return Message(edit(row), PayloadCodec.encode(serializer, body))
    }

    private fun sos(id: String = "sos1", edit: (MessageRow) -> MessageRow = { it }) =
        message(id, MsgType.SOS, SosPayload.serializer(), SosPayload("trapped", people = 3), own = true, edit = edit)

    @Test
    fun aMessageIsOnlyAsFarAlongAsItsConfirmations() {
        assertEquals(Stage.PENDING, Derived.stage(sos(), now))
        assertEquals(Stage.RELAYED, Derived.stage(sos { it.copy(custodyPeers = "peerA,peerB") }, now))
        assertEquals(Stage.SYNCED, Derived.stage(sos { it.copy(uploadedAt = now) }, now))
        assertEquals(Stage.REFUSED, Derived.stage(sos { it.copy(uploadedAt = now, uploadNote = "bad") }, now))
        assertEquals(Stage.DELIVERED, Derived.stage(sos { it.copy(destinationAt = now) }, now))
        assertEquals(Stage.EXPIRED, Derived.stage(sos(), now + 7200))
    }

    @Test
    fun strangersCannotCloseSomeoneElsesRequest() {
        val request = sos()
        fun status(id: String, sender: String, role: Int, value: String, at: Long, name: String? = null) =
            message(
                id, MsgType.STATUS, StatusPayload.serializer(), StatusPayload("sos1", value),
                sender = sender, role = role, name = name, createdAt = at, ref = "sos1",
            )

        val forged = status("s1", "stranger", 0, "RESOLVED", now + 10)
        assertNull(Derived.cases(listOf(request, forged)).single().status)

        val accepted = status("s2", "team", 1, "ACCEPTED", now + 20, "Boat 2")
        val case = Derived.cases(listOf(request, forged, accepted)).single()
        assertEquals("ACCEPTED", case.status?.status)
        assertEquals("Boat 2", case.team)
        assertEquals(now + 20, case.acceptedAt)
        assertFalse(case.closed)
    }

    @Test
    fun theHighestAlertRevisionWins() {
        fun alert(id: String, revision: Int, cancelled: Boolean) = message(
            id, MsgType.ALERT, AlertPayload.serializer(),
            AlertPayload("a", revision, cancelled, "Flood", "Move up", "DANGER"), sender = "officer", role = 2,
        )
        val current = Derived.alerts(listOf(alert("2", 2, true), alert("1", 1, false)), now).single()
        assertEquals(2, current.alert.revision)
        assertFalse(current.inForce)
    }

    @Test
    fun onlyTheAuthorCanReplaceANotice() {
        fun notice(id: String, sender: String, revision: Int, text: String, at: Long, role: Int = 1) = message(
            id, MsgType.TEXT, TextPayload.serializer(),
            TextPayload(text, channel = Channels.BROADCAST, ref = "n", revision = revision),
            sender = sender, role = role, createdAt = at,
        )
        val shown = Derived.notices(
            listOf(notice("1", "teamA", 0, "Food at school", now), notice("2", "teamB", 5, "Cancelled", now + 5)), now,
        ).single()
        assertEquals("Food at school", shown.text.text)
        // Without a credential it is ordinary chat, never a notice.
        val unsigned = notice("3", "nobody", 0, "Go away", now, role = 0)
        assertTrue(Derived.notices(listOf(unsigned), now).isEmpty())
        assertEquals(1, Derived.community(listOf(unsigned)).size)
    }

    @Test
    fun teamChatNeedsEncryptionAndACredential() {
        val body = TextPayload("At the bridge", channel = Channels.TEAM)
        fun chat(id: String, role: Int, encrypted: Boolean) = message(
            id, MsgType.TEXT, TextPayload.serializer(), body, sender = id, role = role, encrypted = encrypted,
        )
        val shown = Derived.team(listOf(chat("good", 1, true), chat("open", 1, false), chat("anon", 0, true)))
        assertEquals(listOf("good"), shown.map { it.first.id })
    }

    @Test
    fun onlyRespondersAcknowledge() {
        fun receipt(id: String, sender: String, role: Int, name: String?, kind: String) = message(
            id, MsgType.RECEIPT, ReceiptPayload.serializer(), ReceiptPayload("alert1", kind),
            sender = sender, role = role, name = name, ref = "alert1",
        )
        val all = listOf(
            receipt("1", "t1", 1, "Boat 2", Receipts.DESTINATION),
            receipt("2", "t1", 1, "Boat 2", Receipts.DESTINATION),
            receipt("3", "anon", 0, null, Receipts.DESTINATION),
            receipt("4", "t2", 1, "Boat 9", Receipts.CLOUD),
        )
        assertEquals(listOf("Boat 2"), Derived.acknowledgedBy(all, "alert1"))
    }

    @Test
    fun thereIsNoSafeResult() {
        assertTrue(RiskLevel.entries.none { it.name == "SAFE" })
        val ms = now * 1000
        // No position, or information that is too old, says nothing at all.
        assertEquals(RiskLevel.UNAVAILABLE, RiskAssessment.assess(null, null, emptyList(), emptyList(), ms, ms).level)
        assertEquals(
            RiskLevel.UNAVAILABLE,
            RiskAssessment.assess(16.5, 80.6, emptyList(), emptyList(), ms - 7 * 3600_000L, ms).level,
        )
        assertEquals(
            RiskLevel.NO_KNOWN_ALERT,
            RiskAssessment.assess(16.5, 80.6, emptyList(), emptyList(), ms, ms).level,
        )
    }

    @Test
    fun officialWarningsAndNearbyEventsRaiseTheRisk() {
        val ms = now * 1000
        fun warning(color: String, end: String = "") =
            Warning("w", color = color, end = end, lat = 16.5, lon = 80.6)

        fun level(warnings: List<Warning> = emptyList(), events: List<DisasterEvent> = emptyList()) =
            RiskAssessment.assess(16.5, 80.6, emptyList(), events, ms, ms, warningsHere = warnings).level

        assertEquals(RiskLevel.UNDER_WARNING, level(listOf(warning("orange"))))
        assertEquals(RiskLevel.MAY_BE_AFFECTED, level(listOf(warning("yellow"))))
        assertEquals(RiskLevel.NO_KNOWN_ALERT, level(listOf(warning("red", "2001-01-01T00:00:00+05:30"))))
        val quake = DisasterEvent("e", "USGS", "Earthquake", "M 6", lat = 17.0, lon = 80.6, level = "RED")
        assertEquals(RiskLevel.MAY_BE_AFFECTED, level(events = listOf(quake)))
        assertEquals(RiskLevel.NO_KNOWN_ALERT, level(events = listOf(quake.copy(lat = 30.0))))
        val inside = RiskAssessment.assess(
            16.5, 80.6, emptyList<ActiveAlert>(), emptyList(), ms, ms, eventsHere = listOf(quake.copy(lat = 30.0)),
        )
        assertEquals(RiskLevel.MAY_BE_AFFECTED, inside.level)
    }

    @Test
    fun outlinesRespectHolesAndIgnoreForecasts() {
        val body = """
            {"type":"FeatureCollection","source":"GDACS","fetchedAt":"x","features":[
              {"type":"Feature","properties":{"kind":"affected"},"geometry":{"type":"Polygon","coordinates":[
                [[80,16],[81,16],[81,17],[80,17],[80,16]],
                [[80.4,16.4],[80.6,16.4],[80.6,16.6],[80.4,16.6],[80.4,16.4]]]}},
              {"type":"Feature","properties":{"kind":"forecast"},"geometry":{"type":"MultiPolygon","coordinates":[
                [[[90,10],[91,10],[91,11],[90,11],[90,10]]]]}}
            ]}
        """.trimIndent()
        val outline = assertNotNull(Outline.parse(body)).let { Outline.parse(body)!! }
        assertEquals(2, outline.polygons.size)
        assertTrue(outline.contains(16.2, 80.2))
        assertFalse("inside the hole", outline.contains(16.5, 80.5))
        assertFalse("forecast areas are not current ones", outline.contains(10.5, 90.5))
        assertNull(Outline.parse("not json"))
        assertNull(Outline.parse("{\"detail\":\"not found\"}"))
    }

    @Test
    fun aWarningEndsAtItsOwnTime() {
        val warning = Warning("w", end = "2030-01-01T12:00:00+05:30", lat = 0.0, lon = 0.0)
        val end = java.time.OffsetDateTime.parse(warning.end).toInstant().toEpochMilli()
        assertTrue(warning.inForce(end - 1))
        assertFalse(warning.inForce(end + 1))
        assertTrue(warning.copy(end = "when the rain stops").inForce(end + 1))
    }

    @Test
    fun exportedCellsCannotBecomeFormulas() {
        assertEquals("'=1+1", Analytics.cell("=1+1"))
        assertEquals("'@cmd", Analytics.cell("@cmd"))
        assertEquals("\"a,b\"", Analytics.cell("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", Analytics.cell("say \"hi\""))
        assertEquals("plain", Analytics.cell("plain"))
    }

    @Test
    fun figuresComeFromRecordsAndLeaveOutPeople() {
        val request = message(
            "sos1", MsgType.SOS, SosPayload.serializer(),
            SosPayload("medical", name = "Asha", phone = "5550100", note = "second floor", lat = 16.5, lon = 80.6),
        )
        val done = message(
            "s1", MsgType.STATUS, StatusPayload.serializer(), StatusPayload("sos1", "RESOLVED", rescued = 2),
            sender = "team", role = 1, name = "Boat 2", createdAt = now + 90, ref = "sos1",
        )
        val cases = Derived.cases(listOf(request, done))
        val summary = Analytics.summarise(cases, emptyList())
        assertEquals(2, summary.rescued)
        assertEquals(90L, summary.medianResponseSec)
        assertNull(Analytics.summarise(emptyList(), emptyList()).medianResponseSec)
        val csv = Analytics.csv(cases)
        listOf("Asha", "5550100", "second floor", "16.5", "80.6").forEach { assertFalse(it, csv.contains(it)) }
    }

    @Test
    fun thePortalPinIsCheckedAndSlowsGuessing() {
        val stored = PortalPin.create("2468")
        assertTrue(PortalPin.matches("2468", stored))
        assertFalse(PortalPin.matches("2469", stored))
        assertFalse(PortalPin.valid("12"))
        assertFalse(PortalPin.valid("12ab"))
        assertEquals(0L, PortalPin.waitMs(4))
        assertEquals(60_000L, PortalPin.waitMs(5))
        assertEquals(15 * 60_000L, PortalPin.waitMs(40))
    }

    @Test
    fun onlyPrivateAddressesCountAsPrivate() {
        listOf("localhost", "127.0.0.1", "10.0.2.2", "192.168.1.10", "172.20.0.1", "100.64.0.1").forEach {
            assertTrue(it, isPrivateHost(it))
        }
        listOf("example.com", "8.8.8.8", "172.32.0.1", "192.169.0.1", "100.128.0.1", "999.1.1.1").forEach {
            assertFalse(it, isPrivateHost(it))
        }
    }
}
