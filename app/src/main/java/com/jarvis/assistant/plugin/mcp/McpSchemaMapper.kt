package com.jarvis.assistant.plugin.mcp

import org.json.JSONArray
import org.json.JSONObject

/**
 * Result of mapping one MCP tool JSON Schema to a Gemini function `parameters` schema.
 *
 * [parameters] is null when the source schema cannot be represented faithfully. Callers must
 * then omit the tool instead of declaring a schema that does not match the real inputs.
 * [ignoredKeywords] lists schema features that were dropped (constraint-only keywords, or
 * notes such as "no input schema declared") so nothing is dropped silently.
 */
data class McpSchemaMappingResult(
    val parameters: JSONObject?,
    val errors: List<String> = emptyList(),
    val ignoredKeywords: List<String> = emptyList()
) {
    val ok: Boolean get() = parameters != null
}

/**
 * Converts MCP tool input schemas (JSON Schema draft-07 subset) into the Gemini
 * function-declaration `parameters` shape used by the built-in JARVIS tools.
 *
 * Supported: object, string, number, integer, boolean, array, nested properties, required
 * fields, enum, descriptions and boolean `additionalProperties`.
 *
 * Anything that would change the *shape* of the schema and is not understood (anyOf, oneOf,
 * $ref, const, schema-valued additionalProperties, ...) fails the mapping so the tool is never
 * declared with a misleading schema. Constraint-only keywords (pattern, format, minimum, ...)
 * are dropped but reported in [McpSchemaMappingResult.ignoredKeywords].
 *
 * Pure Kotlin + org.json only: no Android dependencies, so it is unit-testable on the JVM and
 * deterministic (property keys are always emitted in sorted order).
 */
object McpSchemaMapper {

    const val MAX_DEPTH = 8
    const val MAX_PROPERTIES = 128
    const val MAX_ENUM_VALUES = 64
    const val MAX_DESCRIPTION_CHARS = 1024

    /** Keywords this mapper understands and translates. */
    private val MAPPED_KEYS = setOf(
        "type", "properties", "required", "items", "enum", "additionalProperties", "description"
    )

    /** Keywords that only constrain values; dropped and reported, never silently. */
    private val CONSTRAINT_KEYS = setOf(
        "title", "format", "pattern",
        "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf",
        "minLength", "maxLength", "minItems", "maxItems", "uniqueItems", "contains",
        "minProperties", "maxProperties", "propertyNames",
        "default", "examples", "deprecated", "readOnly", "writeOnly",
        "\$comment", "\$schema", "\$id", "id"
    )

    fun mapToGeminiParameters(schemaJson: String?): McpSchemaMappingResult {
        if (schemaJson.isNullOrBlank()) return noParameters()
        val parsed = try {
            JSONObject(schemaJson)
        } catch (e: Exception) {
            return McpSchemaMappingResult(null, listOf("input schema is not valid JSON: ${e.message}"))
        }
        return mapToGeminiParameters(parsed)
    }

    fun mapToGeminiParameters(schema: JSONObject?): McpSchemaMappingResult {
        if (schema == null || schema.length() == 0) return noParameters()
        val errors = mutableListOf<String>()
        val ignored = mutableListOf<String>()
        val mapped = mapNode(schema, 1, "\$", errors, ignored)
            ?: return McpSchemaMappingResult(null, errors.ifEmpty { listOf("unsupported schema at \$") }, ignored)
        if (mapped.optString("type") != "OBJECT") {
            errors.add("\$: function parameters must be an object schema, found '${mapped.optString("type")}'")
            return McpSchemaMappingResult(null, errors, ignored)
        }
        return McpSchemaMappingResult(mapped, errors, ignored)
    }

    /** A tool with no declared inputs maps to an empty object schema, not to a failure. */
    private fun noParameters(): McpSchemaMappingResult = McpSchemaMappingResult(
        parameters = JSONObject().put("type", "OBJECT").put("properties", JSONObject()),
        ignoredKeywords = listOf("no input schema declared")
    )

    private fun mapNode(
        node: JSONObject,
        depth: Int,
        path: String,
        errors: MutableList<String>,
        ignored: MutableList<String>
    ): JSONObject? {
        if (depth > MAX_DEPTH) {
            errors.add("$path: schema nests deeper than $MAX_DEPTH levels")
            return null
        }

        for (key in node.keys().asSequence().toList().sorted()) {
            when {
                key in MAPPED_KEYS -> Unit
                key in CONSTRAINT_KEYS -> ignored.add("$path.$key")
                else -> {
                    errors.add("$path: unsupported schema keyword '$key'")
                    return null
                }
            }
        }

        val type = resolveType(node, path, errors) ?: return null
        val result = JSONObject()
        when (type) {
            "object" -> if (mapObject(node, result, depth, path, errors, ignored) == null) return null
            "array" -> if (mapArray(node, result, depth, path, errors, ignored) == null) return null
            "string", "number", "integer", "boolean" -> if (mapScalar(node, result, type, path, errors) == null) return null
            else -> {
                errors.add("$path: unsupported schema type '$type'")
                return null
            }
        }

        if (node.has("description")) {
            val desc = node.opt("description")
            if (desc !is String) {
                errors.add("$path.description must be a string")
                return null
            }
            result.put("description", sanitizeText(desc, MAX_DESCRIPTION_CHARS))
        }
        return result
    }

    private fun resolveType(node: JSONObject, path: String, errors: MutableList<String>): String? {
        if (!node.has("type")) {
            return when {
                node.has("properties") -> "object"
                node.has("items") -> "array"
                else -> {
                    errors.add("$path: schema has no 'type'")
                    null
                }
            }
        }
        val raw = node.opt("type")
        if (raw !is String) {
            errors.add("$path: 'type' must be a string")
            return null
        }
        return raw
    }

    private fun mapObject(
        node: JSONObject,
        result: JSONObject,
        depth: Int,
        path: String,
        errors: MutableList<String>,
        ignored: MutableList<String>
    ): JSONObject? {
        result.put("type", "OBJECT")

        var properties: JSONObject? = null
        if (node.has("properties")) {
            properties = node.optJSONObject("properties")
            if (properties == null) {
                errors.add("$path.properties must be an object")
                return null
            }
            if (properties.length() > MAX_PROPERTIES) {
                errors.add("$path.properties declares more than $MAX_PROPERTIES properties")
                return null
            }
            val mappedProperties = JSONObject()
            for (key in properties.keys().asSequence().toList().sorted()) {
                if (key.isBlank() || key.any { it.isISOControl() }) {
                    errors.add("$path.properties: property name cannot be blank or contain control characters")
                    return null
                }
                val child = properties.opt(key)
                if (child !is JSONObject) {
                    errors.add("$path.properties.$key must be a schema object")
                    return null
                }
                val mappedChild = mapNode(child, depth + 1, "$path.properties.$key", errors, ignored) ?: return null
                mappedProperties.put(key, mappedChild)
            }
            if (mappedProperties.length() > 0) {
                result.put("properties", mappedProperties)
            }
        }

        if (node.has("required")) {
            val required = node.optJSONArray("required")
            if (required == null) {
                errors.add("$path.required must be an array")
                return null
            }
            val declared: Set<String> = properties?.keys()?.asSequence()?.toHashSet() ?: emptySet()
            val mappedRequired = JSONArray()
            for (i in 0 until required.length()) {
                val name = required.opt(i)
                if (name !is String) {
                    errors.add("$path.required entries must be strings")
                    return null
                }
                if (name in declared) {
                    mappedRequired.put(name)
                } else {
                    ignored.add("$path.required '$name' (property not declared)")
                }
            }
            if (mappedRequired.length() > 0) {
                result.put("required", mappedRequired)
            }
        }

        if (node.has("additionalProperties")) {
            when (val additional = node.opt("additionalProperties")) {
                is Boolean -> result.put("additionalProperties", additional)
                JSONObject.NULL -> Unit
                else -> {
                    errors.add("$path.additionalProperties: only a boolean value is supported")
                    return null
                }
            }
        }
        return result
    }

    private fun mapArray(
        node: JSONObject,
        result: JSONObject,
        depth: Int,
        path: String,
        errors: MutableList<String>,
        ignored: MutableList<String>
    ): JSONObject? {
        result.put("type", "ARRAY")
        if (node.has("items")) {
            val items = node.optJSONObject("items")
            if (items == null) {
                errors.add("$path.items must be a schema object")
                return null
            }
            val mappedItems = mapNode(items, depth + 1, "$path.items", errors, ignored) ?: return null
            result.put("items", mappedItems)
        } else {
            ignored.add("$path.items (array items are unconstrained)")
        }
        return result
    }

    private fun mapScalar(
        node: JSONObject,
        result: JSONObject,
        type: String,
        path: String,
        errors: MutableList<String>
    ): JSONObject? {
        result.put(
            "type",
            when (type) {
                "string" -> "STRING"
                "number" -> "NUMBER"
                "integer" -> "INTEGER"
                else -> "BOOLEAN"
            }
        )
        if (node.has("enum")) {
            val enumValues = node.optJSONArray("enum")
            if (enumValues == null) {
                errors.add("$path.enum must be an array")
                return null
            }
            if (enumValues.length() == 0) {
                errors.add("$path.enum must not be empty")
                return null
            }
            if (enumValues.length() > MAX_ENUM_VALUES) {
                errors.add("$path.enum declares more than $MAX_ENUM_VALUES values")
                return null
            }
            val mappedEnum = JSONArray()
            for (i in 0 until enumValues.length()) {
                val value = enumValues.opt(i)
                if (!isOfJsonType(value, type)) {
                    errors.add("$path.enum value #$i is not a valid '$type'")
                    return null
                }
                mappedEnum.put(value)
            }
            result.put("enum", mappedEnum)
        }
        return result
    }

    private fun isOfJsonType(value: Any?, type: String): Boolean = when (type) {
        "string" -> value is String
        "boolean" -> value is Boolean
        "integer" -> value is Number && value.toDouble().let { !it.isNaN() && !it.isInfinite() && it == Math.floor(it) }
        "number" -> value is Number
        else -> false
    }

    private fun sanitizeText(text: String, maxChars: Int): String {
        val cleaned = text.replace(CONTROL_CHARS, " ").replace(WHITESPACE, " ").trim()
        return if (cleaned.length > maxChars) cleaned.take(maxChars) else cleaned
    }

    private val WHITESPACE = Regex("\\s+")
    private val CONTROL_CHARS = Regex("[\\x00-\\x1F\\x7F]")
}
