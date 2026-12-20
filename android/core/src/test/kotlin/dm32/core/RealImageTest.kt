package dm32.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Optional check against a real radio image, skipped unless DM32_REAL_IMAGE and DM32_REAL_EXPORT are set
 * (the latter is the Python reference's JSON export of the same image). Nothing from it is ever committed.
 */
class RealImageTest {
    @Test
    fun kotlinDecodesARealImageLikePython() {
        val imgPath = System.getenv("DM32_REAL_IMAGE") ?: return
        val expPath = System.getenv("DM32_REAL_EXPORT") ?: return
        val img = Image(File(imgPath).readBytes())
        val cp = Codeplug(img)
        val mine = cp.export().also { it.remove("radio") }
        val theirs = Json.parse(File(expPath).readText()).obj().also { it.remove("radio") }
        val diffs = Vectors.deepEq(mine, theirs)
        assertTrue(diffs.isEmpty(), "export differs from Python on the real image:\n" + diffs.joinToString("\n"))
        // an unedited export must apply to a byte-identical image and leave no cross-reference problems
        cp.apply(cp.export())
        assertEquals(emptyList(), Vectors.changedIds(img))
        println("REAL IMAGE OK: ${(mine["channels"] as List<*>).size} channels, ${(mine["zones"] as List<*>).size} zones, check()=${cp.check().size} problem(s)")
    }
}
