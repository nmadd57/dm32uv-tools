package dm32.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CsvListsTest {
    private val v = Vectors.json("csvlists.json").obj()
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()

    @Test
    fun exportsMatchThePythonReferenceCharacterForCharacter() {
        val d = Vectors.doc()
        assertEquals(v["channels_csv"], CsvLists.channelsToCsv(d))
        assertEquals(v["zones_csv"], CsvLists.zonesToCsv(d))
    }

    @Test
    fun aRoundTripChangesNothing() {
        val d = Vectors.doc(); val before = Json.write(d, sortKeys = true)
        val ch = CsvLists.channelsFromCsv(d, CsvLists.channelsToCsv(d))
        val zn = CsvLists.zonesFromCsv(d, CsvLists.zonesToCsv(d))
        assertEquals(v["roundtrip_unchanged"], true)
        assertEquals(before, Json.write(d, sortKeys = true))
        assertEquals(asInt(v["channels_roundtrip"].obj()["unchanged"]), ch["unchanged"])
        assertEquals(asInt(v["zones_roundtrip"].obj()["unchanged"]), zn["unchanged"])
    }

    @Test
    fun aRejectedImportLeavesTheDocumentUntouched() {
        val d = Vectors.doc(); val before = Json.write(d, sortKeys = true)
        assertFailsWith<PlanError> { CsvLists.channelsFromCsv(d, "Channel Name,RX Frequency[MHz]\nGOOD,146.5\nBAD,x\n") }
        assertFailsWith<PlanError> { CsvLists.zonesFromCsv(d, "Zone Name,Channel Members\nZ,NO SUCH CHANNEL\n") }
        assertEquals(before, Json.write(d, sortKeys = true))
    }

    @Test
    fun reportsUnknownColumnsAndAcceptsLooseHeaders() {
        val d = copy(Vectors.doc())
        val rep = CsvLists.channelsFromCsv(d, "\uFEFF  channel  NAME ,rx frequency[mhz], Favourite colour\nREPEATER 01,145.455,red\n")
        assertEquals(1, rep["updated"]); assertEquals(listOf("Favourite colour"), rep["ignored_columns"])
    }

    @Test
    fun spreadsheetFormulasAreDefusedOnExportAndRestoredOnImport() {
        val d = copy(Vectors.doc()); d["channels"].arr()[0].obj()["name"] = "=HYPERLINK"
        val t = CsvLists.channelsToCsv(d)
        assertTrue("'=HYPERLINK" in t)
        CsvLists.channelsFromCsv(d, t)
        assertEquals("=HYPERLINK", d["channels"].arr()[0].obj()["name"])
    }
}
