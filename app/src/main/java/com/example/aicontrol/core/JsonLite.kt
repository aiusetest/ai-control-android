package com.example.aicontrol.core

/**
 * 极简 JSON 读写（零依赖、纯 Kotlin，可在 JVM 单测里跑）。
 * 只覆盖本工程用到的类型：对象/数组/字符串/数字/布尔/null。
 */
object JsonLite {

    fun stringify(value: Any?): String {
        val sb = StringBuilder()
        write(value, sb)
        return sb.toString()
    }

    private fun write(v: Any?, sb: StringBuilder) {
        when (v) {
            null -> sb.append("null")
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, val0) in v) {
                    if (!first) sb.append(',')
                    first = false
                    sb.append('"').append(escape(k?.toString() ?: "")).append('"').append(':')
                    write(val0, sb)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (it in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(it, sb)
                }
                sb.append(']')
            }
            is Boolean -> sb.append(if (v) "true" else "false")
            is Int, is Long, is Float, is Double -> sb.append(v.toString())
            else -> sb.append('"').append(escape(v.toString())).append('"')
        }
    }

    private fun escape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.toString()
    }

    /** @throws JsonParseException */
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val v = p.parseValue()
        p.skipWs()
        if (!p.atEnd()) throw JsonParseException("trailing chars at ${p.pos}")
        return v
    }

    fun parseObject(text: String): Map<String, Any?> {
        val v = parse(text)
        if (v !is Map<*, *>) throw JsonParseException("expected object")
        @Suppress("UNCHECKED_CAST")
        return v as Map<String, Any?>
    }

    fun parseBestEffort(text: String): Map<String, Any?>? {
        return runCatching { parseObject(repair(text)) }.getOrNull()
    }

    /** 容错修复：去围栏、裁到最外层大括号、修尾逗号与单引号。 */
    fun repair(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```")
            s = s.trim()
            if (s.startsWith("json")) s = s.removePrefix("json")
            if (s.endsWith("```")) s = s.removeSuffix("```")
            s = s.trim()
        }
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start >= 0 && end > start) s = s.substring(start, end + 1)
        return stripTrailingCommas(fixSingleQuotes(s))
    }

    internal fun stripTrailingCommas(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        var inStr = false
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                sb.append(c)
                if (c == '\\' && i + 1 < s.length) {
                    sb.append(s[i + 1])
                    i += 2
                    continue
                }
                if (c == '"') inStr = false
                i++
                continue
            }
            if (c == '"') {
                inStr = true
                sb.append(c)
                i++
                continue
            }
            if (c == ',') {
                var j = i + 1
                while (j < s.length && s[j].isWhitespace()) j++
                if (j < s.length && (s[j] == '}' || s[j] == ']')) {
                    i = j
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    internal fun fixSingleQuotes(s: String): String {
        if (!s.contains('\'')) return s
        val sb = StringBuilder(s.length)
        var inDouble = false
        var inSingle = false
        for (c in s) {
            when (c) {
                '"' -> {
                    if (!inSingle) inDouble = !inDouble
                    sb.append(c)
                }
                '\'' -> {
                    if (inDouble) {
                        sb.append('\'')
                    } else if (inSingle) {
                        inSingle = false
                        sb.append('"')
                    } else {
                        inSingle = true
                        sb.append('"')
                    }
                }
                '\\' -> sb.append("\\\\\\\\")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    class JsonParseException(msg: String) : Exception(msg)

    private class Parser(private val s: String) {
        var pos = 0

        fun atEnd() = pos >= s.length

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWs()
            if (atEnd()) throw JsonParseException("unexpected end")
            return when (s[pos]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseString()
                't' -> expectTrue()
                'f' -> expectFalse()
                'n' -> expectNull()
                else -> parseNumber()
            }
        }

        private fun parseObj(): Map<String, Any?> {
            expect('{')
            val out = LinkedHashMap<String, Any?>()
            skipWs()
            if (!atEnd() && s[pos] == '}') { pos++; return out }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue()
                out[key] = value
                skipWs()
                if (atEnd()) throw JsonParseException("unterminated object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return out }
                    else -> throw JsonParseException("expected , or } at $pos")
                }
            }
        }

        private fun parseArr(): List<Any?> {
            expect('[')
            val out = ArrayList<Any?>()
            skipWs()
            if (!atEnd() && s[pos] == ']') { pos++; return out }
            while (true) {
                out.add(parseValue())
                skipWs()
                if (atEnd()) throw JsonParseException("unterminated array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return out }
                    else -> throw JsonParseException("expected , or ] at $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (atEnd()) throw JsonParseException("bad escape")
                    val e = s[pos++]
                    when (e) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('')
                        'u' -> {
                            if (pos + 4 > s.length) throw JsonParseException("bad unicode")
                            val hex = s.substring(pos, pos + 4)
                            pos += 4
                            val code = hex.toIntOrNull(16)
                                ?: throw JsonParseException("bad unicode escape \\u$hex")
                            if (code in 0xD800..0xDBFF) {
                                // 代理对：读取低代理项并合成码点
                                if (pos + 6 <= s.length && s[pos] == '\\' && s[pos + 1] == 'u') {
                                    val lo = s.substring(pos + 2, pos + 6).toIntOrNull(16)
                                    if (lo != null && lo in 0xDC00..0xDFFF) {
                                        pos += 6
                                        sb.appendCodePoint(0x10000 + ((code - 0xD800) shl 10) + (lo - 0xDC00))
                                    } else sb.appendCodePoint(code)
                                } else sb.appendCodePoint(code)
                            } else sb.appendCodePoint(code)
                        }
                        else -> sb.append(e)
                    }
                } else sb.append(c)
            }
            throw JsonParseException("unterminated string")
        }

        private fun expectTrue(): Any {
            expectLit("true")
            return true
        }

        private fun expectFalse(): Any {
            expectLit("false")
            return false
        }

        private fun expectNull(): Any? {
            expectLit("null")
            return null
        }

        private fun expectLit(lit: String) {
            if (pos + lit.length > s.length || s.substring(pos, pos + lit.length) != lit) {
                throw JsonParseException("expected $lit at $pos")
            }
            pos += lit.length
        }

        private fun expect(c: Char) {
            if (atEnd() || s[pos] != c) throw JsonParseException("expected '$c' at $pos")
            pos++
        }

        private fun parseNumber(): Any {
            val start = pos
            if (!atEnd() && (s[pos] == '-' || s[pos] == '+')) pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            val raw = s.substring(start, pos)
            if (raw.isEmpty()) throw JsonParseException("expected value at $start")
            return when {
                raw.contains('.') || raw.contains('e') || raw.contains('E') ->
                    raw.toDoubleOrNull() ?: throw JsonParseException("bad number '$raw' at $start")
                else -> raw.toLongOrNull() ?: raw.toDoubleOrNull()
                ?: throw JsonParseException("bad number '$raw' at $start")
            }
        }
    }
}
