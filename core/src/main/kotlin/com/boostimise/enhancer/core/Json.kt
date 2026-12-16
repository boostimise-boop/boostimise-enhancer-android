package com.boostimise.enhancer.core

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

// Small helpers over org.json (the same classes on Android and on a PC).

/** A string field, or null when it is missing or JSON null (Android's optString would give "null"). */
fun JSONObject.str(key: String): String? = if (!has(key) || isNull(key)) null else get(key).toString()

fun JSONObject.intOrNull(key: String): Int? = if (!has(key) || isNull(key)) null else optInt(key)

fun JSONObject.longOrNull(key: String): Long? = if (!has(key) || isNull(key)) null else optLong(key)

fun JSONObject.doubleOrNull(key: String): Double? = if (!has(key) || isNull(key)) null else optDouble(key)

fun JSONObject.boolOr(key: String, default: Boolean): Boolean = if (!has(key) || isNull(key)) default else optBoolean(key, default)

fun JSONObject.objOrNull(key: String): JSONObject? = if (!has(key) || isNull(key)) null else optJSONObject(key)

fun JSONObject.arrOrNull(key: String): JSONArray? = if (!has(key) || isNull(key)) null else optJSONArray(key)

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

fun JSONArray.strings(): List<String> = (0 until length()).map { get(it).toString() }

fun JSONArray.longs(): LongArray = LongArray(length()) { getLong(it) }

/** JSONObject from pairs; null values become JSON null. */
fun jsonOf(vararg pairs: Pair<String, Any?>): JSONObject {
    val o = JSONObject()
    for ((k, v) in pairs) o.put(k, v ?: JSONObject.NULL)
    return o
}

/** Parses any JSON text: JSONObject, JSONArray, String, Number, Boolean or JSONObject.NULL. */
fun parseJson(text: String): Any? = if (text.isBlank()) null else JSONTokener(text).nextValue()

/** Parses JSON text that must be an object; null when it is not. */
fun parseObject(text: String): JSONObject? = parseJson(text) as? JSONObject
