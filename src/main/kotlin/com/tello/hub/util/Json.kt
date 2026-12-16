package com.tello.hub.util

object Json {
    fun quote(value: String): String {
        val builder = StringBuilder(value.length + 2)
        builder.append('"')

        for (character in value) {
            when (character) {
                '\\' -> builder.append("\\\\")
                '"' -> builder.append("\\\"")
                '\b' -> builder.append("\\b")
                '\u000C' -> builder.append("\\f")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                else -> {
                    if (character.code < 0x20) {
                        builder.append("\\u")
                        builder.append(character.code.toString(16).padStart(4, '0'))
                    } else {
                        builder.append(character)
                    }
                }
            }
        }

        builder.append('"')
        return builder.toString()
    }

    fun obj(vararg fields: Pair<String, String>): String =
        fields.joinToString(separator = ",", prefix = "{", postfix = "}") { (key, value) ->
            quote(key) + ":" + value
        }

    fun arr(values: Iterable<String>): String =
        values.joinToString(separator = ",", prefix = "[", postfix = "]")

    fun string(value: String?): String = value?.let(::quote) ?: "null"

    fun number(value: Number?): String = value?.toString() ?: "null"

    fun bool(value: Boolean): String = value.toString()

    fun nullValue(): String = "null"
}
