package app.blinkengraphs.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

// Reading JSON without a class for every shape: a key that is missing or of another type reads as null.
fun parseJson(text: String): JsonElement = Json.parseToJsonElement(text)
fun parseJsonOrNull(text: String): JsonElement? = runCatching { parseJson(text) }.getOrNull()

operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)?.takeUnless { it is JsonNull }
val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray).orEmpty()
val JsonElement?.fields: Map<String, JsonElement> get() = (this as? JsonObject).orEmpty()
val JsonElement?.string: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
val JsonElement?.double: Double? get() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
val JsonElement?.int: Int? get() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
val JsonElement?.bool: Boolean? get() = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
val JsonElement?.strings: List<String> get() = items.mapNotNull { it.string }
