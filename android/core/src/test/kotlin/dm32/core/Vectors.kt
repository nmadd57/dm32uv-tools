package dm32.core

import java.io.File

/** Loads the golden vectors written by tools/make_vectors.py (shared with the Python reference). */
object Vectors {
    val dir = File(System.getProperty("dm32.vectors") ?: error("dm32.vectors not set"))

    fun json(name: String): Map<String, Any?> = Json.parse(File(dir, name).readText()).obj()

    fun image(): Image {
        val meta = json("manifest.json").entries.associate { it.key to it.value as? String }
        return Image(File(dir, "synthetic.img").readBytes(), HashMap(meta))
    }

    fun doc(img: Image = image()): Doc = Codeplug(img).export()

    /** Deep equality that treats 146 and 146.0 as equal, like Python's ==. */
    fun deepEq(a: Any?, b: Any?, path: String = "", diffs: MutableList<String> = ArrayList(), limit: Int = 10): List<String> {
        if (diffs.size >= limit) return diffs
        when {
            a is Map<*, *> && b is Map<*, *> -> {
                for (k in (a.keys + b.keys).map { it as String }.toSortedSet()) {
                    if (k !in a) diffs.add("$path.$k missing on left") else if (k !in b) diffs.add("$path.$k missing on right")
                    else deepEq(a[k], b[k], "$path.$k", diffs, limit)
                }
            }
            a is List<*> && b is List<*> -> {
                if (a.size != b.size) diffs.add("$path: size ${a.size} vs ${b.size}")
                else a.indices.forEach { deepEq(a[it], b[it], "$path[$it]", diffs, limit) }
            }
            a is Number && b is Number -> if (a.toDouble() != b.toDouble()) diffs.add("$path: $a vs $b")
            else -> if (a != b) diffs.add("$path: $a vs $b")
        }
        return diffs
    }

    fun changedIds(img: Image) = img.changedPages().map { it.id }

    fun applyScenario(steps: List<Any?>): Image {
        val img = image()
        val cp = Codeplug(img)
        val d = cp.export()
        Scenarios.run(d, steps)
        cp.apply(d)
        return img
    }
}
