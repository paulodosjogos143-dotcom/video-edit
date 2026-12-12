package com.cutly.core.json

/**
 * Minimal, dependency-free JSON value model with parser and writer.
 *
 * Used by the CUTLY project persistence layer so the whole core module stays
 * pure Kotlin (no external dependencies) and fully unit-testable on the JVM.
 */
sealed class JsonValue {

    data object JsonNull : JsonValue()

    data class JsonBool(val value: Boolean) : JsonValue()

    data class JsonNumber(val value: Double) : JsonValue()

    data class JsonString(val value: String) : JsonValue()

    data class JsonArray(val items: List<JsonValue>) : JsonValue()

    data class JsonObject(val fields: Map<String, JsonValue>) : JsonValue()

    fun asObjectOrNull(): JsonObject? = this as? JsonObject

    fun asObject(): JsonObject =
        this as? JsonObject ?: throw JsonException("Expected object but was ${javaClass.simpleName}")

    fun asArray(): JsonArray =
        this as? JsonArray ?: throw JsonException("Expected array but was ${javaClass.simpleName}")

    fun asString(): String =
        (this as? JsonString)?.value
            ?: throw JsonException("Expected string but was ${javaClass.simpleName}")

    fun asDouble(): Double = when (this) {
        is JsonNumber -> value
        is JsonString -> value.toDoubleOrNull()
            ?: throw JsonException("Expected number but was string '$value'")
        else -> throw JsonException("Expected number but was ${javaClass.simpleName}")
    }

    fun asLong(): Long = asDouble().toLong()

    fun asInt(): Int = asDouble().toInt()

    fun asBoolean(): Boolean =
        (this as? JsonBool)?.value
            ?: throw JsonException("Expected boolean but was ${javaClass.simpleName}")

    fun isNull(): Boolean = this is JsonNull
}

class JsonException(message: String, cause: Throwable? = null) : Exception(message, cause)

// ---------------------------------------------------------------------------
// Access helpers
// ---------------------------------------------------------------------------

fun JsonValue.optObject(key: String): JsonValue.JsonObject? =
    (this as? JsonValue.JsonObject)?.fields?.get(key)?.asObjectOrNull()

fun JsonValue.optArray(key: String): List<JsonValue> =
    ((this as? JsonValue.JsonObject)?.fields?.get(key) as? JsonValue.JsonArray)?.items ?: emptyList()

fun JsonValue.asArrayOrNull(): JsonValue.JsonArray? = this as? JsonValue.JsonArray

fun JsonValue.optStr(key: String, default: String = ""): String {
    val v = (this as? JsonValue.JsonObject)?.fields?.get(key) ?: return default
    return (v as? JsonValue.JsonString)?.value ?: default
}

fun JsonValue.optStringOrNull(key: String): String? {
    val v = (this as? JsonValue.JsonObject)?.fields?.get(key) ?: return null
    return (v as? JsonValue.JsonString)?.value
}

fun JsonValue.optLong(key: String, default: Long = 0L): Long {
    val v = (this as? JsonValue.JsonObject)?.fields?.get(key) ?: return default
    return (v as? JsonValue.JsonNumber)?.value?.toLong() ?: default
}

fun JsonValue.optInt(key: String, default: Int = 0): Int = optLong(key, default.toLong()).toInt()

fun JsonValue.optDouble(key: String, default: Double = 0.0): Double {
    val v = (this as? JsonValue.JsonObject)?.fields?.get(key) ?: return default
    return (v as? JsonValue.JsonNumber)?.value ?: default
}

fun JsonValue.optFloat(key: String, default: Float = 0f): Float = optDouble(key, default.toDouble()).toFloat()

fun JsonValue.optBool(key: String, default: Boolean = false): Boolean {
    val v = (this as? JsonValue.JsonObject)?.fields?.get(key) ?: return default
    return (v as? JsonValue.JsonBool)?.value ?: default
}

// ---------------------------------------------------------------------------
// Builder helpers
// ---------------------------------------------------------------------------

class JsonObjectBuilder {
    private val fields = LinkedHashMap<String, JsonValue>()

    fun put(key: String, value: JsonValue) { fields[key] = value }
    fun put(key: String, value: String) { fields[key] = JsonValue.JsonString(value) }
    fun put(key: String, value: Long) { fields[key] = JsonValue.JsonNumber(value.toDouble()) }
    fun put(key: String, value: Int) { fields[key] = JsonValue.JsonNumber(value.toDouble()) }
    fun put(key: String, value: Double) { fields[key] = JsonValue.JsonNumber(value) }
    fun put(key: String, value: Float) { fields[key] = JsonValue.JsonNumber(value.toDouble()) }
    fun put(key: String, value: Boolean) { fields[key] = JsonValue.JsonBool(value) }
    fun putNullable(key: String, value: String?) {
        if (value == null) fields[key] = JsonValue.JsonNull else fields[key] = JsonValue.JsonString(value)
    }
    fun putArray(key: String, items: List<JsonValue>) { fields[key] = JsonValue.JsonArray(items) }
    fun putObject(key: String, obj: JsonValue.JsonObject) { fields[key] = obj }
    fun build(): JsonValue.JsonObject = JsonValue.JsonObject(fields)
}

fun jsonBody(build: JsonObjectBuilder.() -> Unit): JsonValue.JsonObject =
    JsonObjectBuilder().apply(build).build()

// ---------------------------------------------------------------------------
// Parser
// ---------------------------------------------------------------------------

object Json {

    fun parse(text: String): JsonValue {
        val p = Parser(text)
        val value = p.parseValue()
        p.skipWhitespace()
        if (!p.atEnd()) {
            throw JsonException("Unexpected trailing content at position ${p.pos}")
        }
        return value
    }

    fun write(value: JsonValue, pretty: Boolean = false): String {
        val sb = StringBuilder()
        writeValue(value, sb, pretty, 0)
        return sb.toString()
    }

    private class Parser(private val text: String) {
        var pos: Int = 0
            private set

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length) {
                when (text[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        private fun peek(): Char {
            if (atEnd()) throw JsonException("Unexpected end of input at position $pos")
            return text[pos]
        }

        private fun next(): Char {
            val c = peek()
            pos++
            return c
        }

        private fun expect(c: Char) {
            if (atEnd() || text[pos] != c) {
                throw JsonException("Expected '$c' at position $pos")
            }
            pos++
        }

        fun parseValue(): JsonValue {
            skipWhitespace()
            return when (val c = peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonValue.JsonString(parseString())
                't' -> parseLiteral("true", JsonValue.JsonBool(true))
                'f' -> parseLiteral("false", JsonValue.JsonBool(false))
                'n' -> parseLiteral("null", JsonValue.JsonNull)
                '-', in '0'..'9' -> parseNumber()
                else -> throw JsonException("Unexpected character '$c' at position $pos")
            }
        }

        private fun parseLiteral(literal: String, value: JsonValue): JsonValue {
            if (pos + literal.length > text.length || text.substring(pos, pos + literal.length) != literal) {
                throw JsonException("Invalid literal at position $pos")
            }
            pos += literal.length
            return value
        }

        private fun parseObject(): JsonValue.JsonObject {
            expect('{')
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (!atEnd() && peek() == '}') {
                pos++
                return JsonValue.JsonObject(fields)
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                fields[key] = value
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    '}' -> return JsonValue.JsonObject(fields)
                    else -> throw JsonException("Expected ',' or '}' at position ${pos - 1}")
                }
            }
        }

        private fun parseArray(): JsonValue.JsonArray {
            expect('[')
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (!atEnd() && peek() == ']') {
                pos++
                return JsonValue.JsonArray(items)
            }
            while (true) {
                items.add(parseValue())
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    ']' -> return JsonValue.JsonArray(items)
                    else -> throw JsonException("Expected ',' or ']' at position ${pos - 1}")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("Unterminated string")
                when (val c = next()) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        when (val esc = next()) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) throw JsonException("Invalid unicode escape")
                                val hex = text.substring(pos, pos + 4)
                                pos += 4
                                val code = hex.toIntOrNull(16)
                                    ?: throw JsonException("Invalid unicode escape '\\u$hex'")
                                sb.append(code.toChar())
                            }
                            else -> throw JsonException("Invalid escape '\\$esc'")
                        }
                    }
                    else -> {
                        if (c.code < 0x20) throw JsonException("Unescaped control character in string")
                        sb.append(c)
                    }
                }
            }
        }

        private fun parseNumber(): JsonValue.JsonNumber {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            while (!atEnd() && text[pos] in '0'..'9') pos++
            if (!atEnd() && text[pos] == '.') {
                pos++
                while (!atEnd() && text[pos] in '0'..'9') pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                while (!atEnd() && text[pos] in '0'..'9') pos++
            }
            val raw = text.substring(start, pos)
            val value = raw.toDoubleOrNull()
                ?: throw JsonException("Invalid number '$raw' at position $start")
            return JsonValue.JsonNumber(value)
        }
    }

    private fun writeValue(value: JsonValue, sb: StringBuilder, pretty: Boolean, depth: Int) {
        when (value) {
            is JsonValue.JsonNull -> sb.append("null")
            is JsonValue.JsonBool -> sb.append(if (value.value) "true" else "false")
            is JsonValue.JsonNumber -> writeNumber(value.value, sb)
            is JsonValue.JsonString -> writeString(value.value, sb)
            is JsonValue.JsonArray -> {
                if (value.items.isEmpty()) { sb.append("[]"); return }
                sb.append('[')
                value.items.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    if (pretty) { sb.append('\n'); indent(sb, depth + 1) }
                    writeValue(item, sb, pretty, depth + 1)
                }
                if (pretty) { sb.append('\n'); indent(sb, depth) }
                sb.append(']')
            }
            is JsonValue.JsonObject -> {
                if (value.fields.isEmpty()) { sb.append("{}"); return }
                sb.append('{')
                var i = 0
                for ((k, v) in value.fields) {
                    if (i > 0) sb.append(',')
                    if (pretty) { sb.append('\n'); indent(sb, depth + 1) }
                    writeString(k, sb)
                    sb.append(':')
                    if (pretty) sb.append(' ')
                    writeValue(v, sb, pretty, depth + 1)
                    i++
                }
                if (pretty) { sb.append('\n'); indent(sb, depth) }
                sb.append('}')
            }
        }
    }

    private fun indent(sb: StringBuilder, depth: Int) {
        repeat(depth * 2) { sb.append(' ') }
    }

    private fun writeNumber(value: Double, sb: StringBuilder) {
        if (value.isNaN() || value.isInfinite()) {
            sb.append("null")
            return
        }
        if (value == Math.floor(value) && Math.abs(value) <= 9.007199254740992E15) {
            sb.append(value.toLong().toString())
        } else {
            sb.append(value.toString())
        }
    }

    private fun writeString(value: String, sb: StringBuilder) {
        sb.append('"')
        for (c in value) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c.code < 0x20 -> sb.append("\\u").append(String.format("%04x", c.code))
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }
}
