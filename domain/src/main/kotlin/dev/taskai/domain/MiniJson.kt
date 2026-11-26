package dev.taskai.domain

/** Lightweight zero-dependency JSON parser and serializer for offline AI models and encrypted state. */
internal object MiniJson {
    fun parse(input: String): Any? = Parser(input).parseValue()

    fun stringify(value: Any?): String = buildString { write(this, value) }

    private fun write(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> sb.append(value.toString())
            is String -> {
                sb.append('"')
                for (ch in value) {
                    when (ch) {
                        '"' -> sb.append("\\\"")
                        '\\' -> sb.append("\\\\")
                        '\n' -> sb.append("\\n")
                        '\r' -> sb.append("\\r")
                        '\t' -> sb.append("\\t")
                        else -> if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
                    }
                }
                sb.append('"')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, k.toString())
                    sb.append(':')
                    write(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, item)
                }
                sb.append(']')
            }
            is FloatArray -> {
                sb.append('[')
                value.forEachIndexed { idx, f ->
                    if (idx > 0) sb.append(',')
                    sb.append(f)
                }
                sb.append(']')
            }
            is IntArray -> {
                sb.append('[')
                value.forEachIndexed { idx, i ->
                    if (idx > 0) sb.append(',')
                    sb.append(i)
                }
                sb.append(']')
            }
            else -> write(sb, value.toString())
        }
    }

    private class Parser(private val s: String) {
        private var i = 0
        private val n = s.length

        private fun skipWs() {
            while (i < n && s[i].isWhitespace()) i++
        }

        fun parseValue(): Any? {
            skipWs()
            if (i >= n) error("Unexpected end of JSON")
            return when (val ch = s[i]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected JSON char '$ch' at $i")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            i++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (i < n && s[i] == '}') {
                i++
                return map
            }
            while (i < n) {
                skipWs()
                val key = parseString()
                skipWs()
                require(i < n && s[i] == ':') { "Expected ':' at $i" }
                i++
                map[key] = parseValue()
                skipWs()
                if (i < n && s[i] == ',') {
                    i++
                } else {
                    require(i < n && s[i] == '}') { "Expected '}' at $i" }
                    i++
                    break
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            i++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (i < n && s[i] == ']') {
                i++
                return list
            }
            while (i < n) {
                list.add(parseValue())
                skipWs()
                if (i < n && s[i] == ',') {
                    i++
                } else {
                    require(i < n && s[i] == ']') { "Expected ']' at $i" }
                    i++
                    break
                }
            }
            return list
        }

        private fun parseString(): String {
            require(s[i] == '"') { "Expected '\"' at $i" }
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = s[i++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    val esc = s[i++]
                    when (esc) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val code = s.substring(i, i + 4).toInt(16)
                            sb.append(code.toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            error("Unterminated JSON string")
        }

        private fun parseBoolean(): Boolean =
            if (s.startsWith("true", i)) {
                i += 4
                true
            } else if (s.startsWith("false", i)) {
                i += 5
                false
            } else error("Invalid boolean at $i")

        private fun parseNull(): Any? {
            require(s.startsWith("null", i)) { "Invalid null at $i" }
            i += 4
            return null
        }

        private fun parseNumber(): Number {
            val start = i
            if (s[i] == '-') i++
            while (i < n && s[i] in '0'..'9') i++
            var isFloat = false
            if (i < n && s[i] == '.') {
                isFloat = true
                i++
                while (i < n && s[i] in '0'..'9') i++
            }
            if (i < n && (s[i] == 'e' || s[i] == 'E')) {
                isFloat = true
                i++
                if (i < n && (s[i] == '+' || s[i] == '-')) i++
                while (i < n && s[i] in '0'..'9') i++
            }
            val raw = s.substring(start, i)
            return if (isFloat) raw.toDouble() else raw.toLongOrNull() ?: raw.toDouble()
        }
    }
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.asObj(): Map<String, Any?> = this as? Map<String, Any?> ?: emptyMap()
@Suppress("UNCHECKED_CAST")
internal fun Any?.asArr(): List<Any?> = this as? List<Any?> ?: emptyList()
internal fun Any?.asStr(default: String = ""): String = this as? String ?: default
internal fun Any?.asDbl(default: Double = 0.0): Double = (this as? Number)?.toDouble() ?: default
internal fun Any?.asInt(default: Int = 0): Int = (this as? Number)?.toInt() ?: default
internal fun Any?.asLong(default: Long = 0L): Long = (this as? Number)?.toLong() ?: default
