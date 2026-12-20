package dm32.core

import java.math.BigDecimal

/**
 * Minimal JSON for the dynamic document model: objects are MutableMap<String, Any?> (insertion
 * ordered), arrays MutableList<Any?>, numbers Int (or Long when too large) / Double, plus String,
 * Boolean and null. Integers always become Int when they fit, so `==` between parsed and decoded
 * values behaves like the Python reference.
 */
object Json {
    class ParseError(msg: String) : Exception(msg)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != text.length) throw ParseError("trailing data at ${p.i}")
        return v
    }

    private class Parser(val s: String) {
        var i = 0
        var depth = 0

        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }

        fun value(): Any? {
            if (i >= s.length) throw ParseError("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else throw ParseError("unexpected '$c' at $i")
            }
        }

        fun lit(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) throw ParseError("bad literal at $i")
            i += w.length
            return v
        }

        fun obj(): Any? {
            if (++depth > 64) throw ParseError("nesting too deep")
            i++
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (s.getOrNull(i) == '}') { i++; depth--; return m }
            while (true) {
                ws()
                if (s.getOrNull(i) != '"') throw ParseError("expected key at $i")
                val k = str()
                ws()
                if (s.getOrNull(i) != ':') throw ParseError("expected ':' at $i")
                i++
                ws()
                m[k] = value()
                ws()
                when (s.getOrNull(i)) {
                    ',' -> i++
                    '}' -> { i++; depth--; return m }
                    else -> throw ParseError("expected ',' or '}' at $i")
                }
            }
        }

        fun arr(): Any? {
            if (++depth > 64) throw ParseError("nesting too deep")
            i++
            val l = ArrayList<Any?>()
            ws()
            if (s.getOrNull(i) == ']') { i++; depth--; return l }
            while (true) {
                ws()
                l.add(value())
                ws()
                when (s.getOrNull(i)) {
                    ',' -> i++
                    ']' -> { i++; depth--; return l }
                    else -> throw ParseError("expected ',' or ']' at $i")
                }
            }
        }

        fun str(): String {
            i++
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw ParseError("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw ParseError("bad escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000c'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseError("bad \\u escape")
                                sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: throw ParseError("bad \\u escape"))
                                i += 4
                            }
                            else -> throw ParseError("bad escape \\$e")
                        }
                    }
                    c < ' ' -> throw ParseError("control character in string")
                    else -> sb.append(c)
                }
            }
        }

        fun num(): Any {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && s[i] in '0'..'9') i++
            var isInt = true
            if (i < s.length && s[i] == '.') { isInt = false; i++; while (i < s.length && s[i] in '0'..'9') i++ }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                isInt = false; i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                while (i < s.length && s[i] in '0'..'9') i++
            }
            val t = s.substring(st, i)
            if (t == "-" || t.isEmpty()) throw ParseError("bad number at $st")
            if (isInt) {
                val l = t.toLongOrNull() ?: return BigDecimal(t).toDouble()
                return if (l in Int.MIN_VALUE..Int.MAX_VALUE) l.toInt() else l
            }
            return t.toDouble()
        }
    }

    /** Compact JSON. `sortKeys` gives the canonical form used for share payloads; ASCII only. */
    fun write(v: Any?, sortKeys: Boolean = false, indent: Int = 0): String {
        val sb = StringBuilder()
        emit(sb, v, sortKeys, indent, 0)
        return sb.toString()
    }

    private fun emit(sb: StringBuilder, v: Any?, sort: Boolean, indent: Int, level: Int) {
        fun nl(l: Int) { if (indent > 0) { sb.append('\n'); repeat(l * indent) { sb.append(' ') } } }
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v)
            is Double -> {
                if (v.isNaN() || v.isInfinite()) throw IllegalArgumentException("not JSON: $v")
                sb.append(if (v == Math.floor(v) && Math.abs(v) < 1e15) "${v.toLong()}.0" else v.toString())
            }
            is String -> quote(sb, v)
            is Map<*, *> -> {
                sb.append('{')
                val keys = v.keys.map { it as String }.let { if (sort) it.sorted() else it }
                keys.forEachIndexed { n, k ->
                    if (n > 0) sb.append(',')
                    nl(level + 1)
                    quote(sb, k)
                    sb.append(if (indent > 0) ": " else ":")
                    emit(sb, v[k], sort, indent, level + 1)
                }
                if (keys.isNotEmpty()) nl(level)
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                v.forEachIndexed { n, x ->
                    if (n > 0) sb.append(',')
                    nl(level + 1)
                    emit(sb, x, sort, indent, level + 1)
                }
                if (v.isNotEmpty()) nl(level)
                sb.append(']')
            }
            else -> throw IllegalArgumentException("not JSON: ${v::class}")
        }
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' || c > '~' -> sb.append("\\u").append(String.format("%04x", c.code))
            else -> sb.append(c)
        }
        sb.append('"')
    }
}

/** Dynamic-document helpers. */
@Suppress("UNCHECKED_CAST")
fun Any?.obj(): MutableMap<String, Any?> = this as? MutableMap<String, Any?> ?: throw PlanError("expected an object")
@Suppress("UNCHECKED_CAST")
fun Any?.arr(): MutableList<Any?> = this as? MutableList<Any?> ?: throw PlanError("expected a list")

/** True for JSON integers (not booleans). */
fun isInt(v: Any?) = v is Int || v is Long
fun asInt(v: Any?): Int? = when (v) { is Int -> v; is Long -> if (v in Int.MIN_VALUE..Int.MAX_VALUE) v.toInt() else null; else -> null }

/** Structural equality in which Int/Long and Double compare numerically only within their own kind. */
fun same(a: Any?, b: Any?): Boolean = when {
    a is Map<*, *> && b is Map<*, *> -> a.size == b.size && a.all { (k, v) -> b.containsKey(k) && same(v, b[k]) }
    a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
    isInt(a) && isInt(b) -> (a as Number).toLong() == (b as Number).toLong()
    else -> a == b
}

/** Like [same], but a JSON integer equals the double of the same value (what Python's == does). */
fun numEq(a: Any?, b: Any?): Boolean =
    if (a is Number && b is Number) a.toDouble() == b.toDouble() else same(a, b)
