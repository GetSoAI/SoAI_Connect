// Complete JSON documents for network/JsonDocument.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.network

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal fun parseJsonObject(text: String): JSONObject =
    parseJsonDocument(text) as? JSONObject ?: throw JSONException("Expected an object")

internal fun parseJsonArray(text: String): JSONArray =
    parseJsonDocument(text) as? JSONArray ?: throw JSONException("Expected an array")

private fun parseJsonDocument(text: String): Any {
    JsonSyntax(text).checkDocument()
    val tokens = JSONTokener(text)
    val document = tokens.nextValue()
    if (tokens.nextClean() != '\u0000') throw JSONException("Unexpected trailing data")
    return document
}

internal class JsonSyntax(private val text: String) {
    private var position = 0
    private var limit = text.length

    fun checkDocument() {
        value(0)
        whitespace()
        if (position != text.length) invalid()
    }

    fun forEachObjectInArray(name: String, maximumRecordChars: Int, consume: (JSONObject) -> Unit) {
        var found = false
        limit = maximumRecordChars
        members { key ->
            if (key == name) {
                found = true
                elements {
                    whitespace()
                    val start = position
                    limit = start + maximumRecordChars
                    value(2)
                    if (position > limit) invalid()
                    consume(JSONTokener(text.substring(start, position)).nextValue() as? JSONObject ?: invalid())
                }
                limit = position + maximumRecordChars
            } else {
                value(1)
                if (position > limit) invalid()
            }
        }
        whitespace()
        if (!found || position != text.length) invalid()
    }

    private fun members(consume: (String) -> Unit) {
        if (!take('{')) invalid()
        if (take('}')) return
        val keys = mutableSetOf<String>()
        do {
            whitespace()
            val start = position
            string()
            if (position > limit) invalid()
            val key = JSONTokener(text.substring(start, position)).nextValue() as? String ?: invalid()
            if (!keys.add(key) || !take(':')) invalid()
            consume(key)
        } while (take(','))
        if (!take('}')) invalid()
    }

    private fun elements(consume: () -> Unit) {
        if (!take('[')) invalid()
        if (take(']')) return
        do {
            consume()
        } while (take(','))
        if (!take(']')) invalid()
    }

    private fun value(depth: Int) {
        if (depth > 128 || position > limit) invalid()
        whitespace()
        when (text.getOrNull(position)) {
            '{' -> members { value(depth + 1) }
            '[' -> elements { value(depth + 1) }
            '"' -> string()
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            else -> number()
        }
    }

    private fun literal(expected: String) {
        if (!text.startsWith(expected, position)) invalid()
        position += expected.length
    }

    private fun number() {
        if (text.getOrNull(position) == '-') position++
        if (text.getOrNull(position) == '0') position++ else digits()
        if (text.getOrNull(position) == '.') {
            position++
            digits()
        }
        if (text.getOrNull(position) == 'e' || text.getOrNull(position) == 'E') {
            position++
            if (text.getOrNull(position) == '+' || text.getOrNull(position) == '-') position++
            digits()
        }
    }

    private fun digits() {
        val start = position
        while (position < text.length && text[position] in '0'..'9') position++
        if (start == position) invalid()
    }

    private fun string() {
        if (!take('"')) invalid()
        while (position < text.length) {
            when (val character = text[position++]) {
                '"' -> return
                '\\' -> {
                    when (text.getOrNull(position++)) {
                        'u' -> repeat(4) {
                            if ((text.getOrNull(position++) ?: invalid()) !in "0123456789ABCDEFabcdef") invalid()
                        }
                        '"', '/', '\\', 'b', 'f', 'n', 'r', 't' -> Unit
                        else -> invalid()
                    }
                }
                else -> if (character < ' ') invalid()
            }
        }
        invalid()
    }

    private fun whitespace() {
        while (position < text.length && text[position] in " \r\n\t") position++
    }

    private fun take(character: Char): Boolean {
        whitespace()
        if (text.getOrNull(position) != character) return false
        position++
        return true
    }

    private fun invalid(): Nothing = throw JSONException("Invalid JSON document")
}
