// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import com.google.gson.JsonObject

// Field readers for Gson objects. str/obj/arr live in Hopline (dev.hopline.util); this file keeps
// PermaLAN's extra readers. Two families with different semantics; pick the one that matches the
// call site exactly.
//
// Primitive family (long/bool): null when the field is absent, JSON null, an object or an array.
// A primitive of another type is coerced by Gson: bool() is Boolean.parseBoolean of the text for
// non-boolean primitives, long() truncates fractional numbers and parses strings, throwing
// NumberFormatException when that fails.
//
// Lenient family (strLenient/longLenient/boolLenient): null only when the field is absent or JSON
// null; anything else goes through Gson's coercion, so an object throws, and a one-element array
// yields its element's value.

/** Field [name] as a long if it is a JSON primitive, else null; throws NumberFormatException for non-numeric text. */
fun JsonObject.long(name: String): Long? = get(name)?.takeIf { it.isJsonPrimitive }?.asLong

/** Field [name] as a boolean if it is a JSON primitive, else null. */
fun JsonObject.bool(name: String): Boolean? = get(name)?.takeIf { it.isJsonPrimitive }?.asBoolean

/** Field [name] as a string unless absent or JSON null; Gson coercion (and its exceptions) otherwise. */
fun JsonObject.strLenient(name: String): String? = get(name)?.takeIf { !it.isJsonNull }?.asString

/** Field [name] as a long unless absent or JSON null; Gson coercion (and its exceptions) otherwise. */
fun JsonObject.longLenient(name: String): Long? = get(name)?.takeIf { !it.isJsonNull }?.asLong

/** Field [name] as a boolean unless absent or JSON null; Gson coercion (and its exceptions) otherwise. */
fun JsonObject.boolLenient(name: String): Boolean? = get(name)?.takeIf { !it.isJsonNull }?.asBoolean
