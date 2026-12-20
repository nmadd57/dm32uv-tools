package dm32.core

import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ContactsTest {
    private val v = Vectors.json("contacts.json")
    private val inputs: Map<String, ByteArray> = v["inputs"].obj().entries.associate { it.key to Base64.getDecoder().decode(it.value as String) }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun decodesEveryInputLikeThePythonReference() {
        for ((name, expected) in v["decoded"].obj()) {
            val got = Contacts.decode(inputs.getValue(name)).map {
                linkedMapOf<String, Any?>("name" to it.name, "dmr_id" to it.dmrId, "callsign" to it.callsign, "city" to it.city,
                    "state" to it.state, "country" to it.country, "remark" to it.remark, "flag" to it.flag)
            }
            assertEquals(emptyList(), Vectors.deepEq(expected, got, name), name)
        }
    }

    @Test
    fun everyEditCaseProducesTheSameBytes() {
        val cases = v["cases"].arr()
        assertTrue(cases.size >= 8)
        for (c in cases.map { it.obj() }) {
            val name = c["name"] as String
            val old = inputs.getValue(c["input"] as String)
            val new = Contacts.apply(old, Contacts.runSteps(Contacts.decode(old), c["steps"].arr()))
            assertEquals((c["length"] as Number).toInt(), new.size, "$name length")
            assertEquals((c["count"] as Number).toInt(), Contacts.countOf(new), "$name count")
            assertEquals(c["changed_blocks"].arr().map { (it as Number).toInt() }, Contacts.changedBlocks(old, new), "$name changed blocks")
            assertEquals(c["sha256"], sha(new), "$name bytes")
        }
    }

    @Test
    fun everyInvalidEditIsRejected() {
        val errors = v["errors"].arr()
        assertTrue(errors.size >= 8)
        for (c in errors.map { it.obj() }) {
            val old = inputs.getValue(c["input"] as String)
            assertFailsWith<ContactError>(c["name"] as String) { Contacts.apply(old, Contacts.runSteps(Contacts.decode(old), c["steps"].arr())) }
        }
    }

    @Test
    fun anUnchangedListIsByteIdentical() {
        for (b in inputs.values) assertContentEquals(b, Contacts.apply(b, Contacts.decode(b)))
    }

    @Test
    fun csvQuotingAndExportRoundTrip() {
        val rows = Contacts.parseCsv("a,\"b,c\",\"d\"\"e\"\r\n\r\n1,2,3")
        assertEquals(listOf(listOf("a", "b,c", "d\"e"), listOf(""), listOf("1", "2", "3")), rows)
        val (out, rep) = Contacts.importCsv(emptyList(), "Radio ID,Callsign,Name,Remarks\n7,K1ABC,\"Ann, Jr\",\"say \"\"hi\"\"\"\n")
        assertEquals(1, rep.added)
        assertEquals("say \"hi\"", out[0].remark)
        val again = Contacts.importCsv(out, Contacts.exportCsv(out))
        assertEquals(1, again.second.unchanged)
    }

    @Test
    fun csvExportDefusesFormulasAndImportsBackUnchanged() {
        val (cs, _) = Contacts.importCsv(emptyList(), "Radio ID,Name,City,Remarks\n7,'-Dash,'@here,'=1+1\n")
        assertEquals(listOf("-Dash", "@here", "=1+1"), listOf(cs[0].name, cs[0].city, cs[0].remark))
        val text = Contacts.exportCsv(cs)
        assertTrue(text.contains(",'-Dash,") && text.contains(",'@here,") && text.contains(",'=1+1"), text)
        assertEquals(1, Contacts.importCsv(cs, text).second.unchanged)
    }

    @Test
    fun writeChangesOrdersBlockZeroLastAndVerifies() {
        val old = inputs.getValue("hundred")
        val sim = SimSerial(Vectors.image().raw, contacts = old)
        val r = Radio(sim, settle = false)
        r.connect(); r.program()
        val new = Contacts.apply(old, Contacts.remove(Contacts.decode(old), listOf(100000)))
        assertEquals(listOf(1, 2, 0), Contacts.writeChanges(r, 0x278000, old, new))
        assertContentEquals(new, sim.contacts.copyOf(new.size))
    }

    @Test
    fun writeChangesRefusesWhenTheRadioDrifted() {
        val old = inputs.getValue("hundred")
        val drift = old.copyOf(); drift[Contacts.entryOffset(2)] = (drift[Contacts.entryOffset(2)].toInt() xor 0x55).toByte()
        val sim = SimSerial(Vectors.image().raw, contacts = drift)
        val r = Radio(sim, settle = false)
        r.connect(); r.program()
        val new = Contacts.apply(old, Contacts.add(Contacts.decode(old), Contact("X", 99)))
        assertFailsWith<LinkError> { Contacts.writeChanges(r, 0x278000, old, new) }
        assertEquals(0, sim.writes.size)
    }
}

class BlankContactsTest {
    @Test
    fun aRadioWithABlankContactRegionReadsAsNoContacts() {
        val sim = SimSerial(Vectors.image().raw, contacts = ByteArray(Contacts.PAGE) { 0xFF.toByte() })
        val r = Radio(sim, settle = false)
        r.connect(); r.program()
        val (start, data) = Transfer.readContacts(r)
        assertEquals(0x278000, start)
        assertEquals(emptyList(), Contacts.decode(data))
    }
}
