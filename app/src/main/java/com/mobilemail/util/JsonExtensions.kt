package com.mobilemail.util

import org.json.JSONObject

fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
}

fun JSONObject.optIntOrNull(key: String): Int? {
    return if (has(key) && !isNull(key)) {
        optInt(key, 0).takeIf { it != 0 }
    } else {
        null
    }
}

fun JSONObject.optLongOrNull(key: String): Long? {
    return if (has(key) && !isNull(key)) {
        optLong(key, 0L).takeIf { it != 0L }
    } else {
        null
    }
}
