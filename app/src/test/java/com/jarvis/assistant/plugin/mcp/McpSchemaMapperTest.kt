package com.jarvis.assistant.plugin.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSchemaMapperTest {

    @Test
    fun mapsSimpleObjectSchema() {
        val schema = JSONObject(
            """{"type":"object","properties":{"query":{"type":"string","description":"Search query"}},
               "required":["query"]}"""
        )
        val result = McpSchemaMapper.mapToGeminiParameters(schema)

        assertTrue(result.errors.toString(), result.ok)
        val parameters = result.parameters!!
        assertEquals("OBJECT", parameters.getString("type"))
        val query = parameters.getJSONObject("properties").getJSONObject("query")
        assertEquals("STRING", query.getString("type"))
        assertEquals("Search query", query.getString("description"))
        assertEquals("query", parameters.getJSONArray("required").getString(0))
    }

    @Test
    fun mapsNestedObjectsAndArrays() {
        val schema = JSONObject(
            """{"type":"object",
               "properties":{
                 "filters":{"type":"object","properties":{"tag":{"type":"string"}},"required":["tag"]},
                 "ids":{"type":"array","items":{"type":"integer"}}
               },
               "required":["filters"]}"""
        )
        val result = McpSchemaMapper.mapToGeminiParameters(schema)

        assertTrue(result.errors.toString(), result.ok)
        val properties = result.parameters!!.getJSONObject("properties")

        val filters = properties.getJSONObject("filters")
        assertEquals("OBJECT", filters.getString("type"))
        assertEquals("STRING", filters.getJSONObject("properties").getJSONObject("tag").getString("type"))
        assertEquals("tag", filters.getJSONArray("required").getString(0))

        val ids = properties.getJSONObject("ids")
        assertEquals("ARRAY", ids.getString("type"))
        assertEquals("INTEGER", ids.getJSONObject("items").getString("type"))
    }

    @Test
    fun mapsEnumAndBooleanAdditionalProperties() {
        val schema = JSONObject(
            """{"type":"object",
               "properties":{"mode":{"type":"string","enum":["fast","slow"]}},
               "additionalProperties":false}"""
        )
        val result = McpSchemaMapper.mapToGeminiParameters(schema)

        assertTrue(result.errors.toString(), result.ok)
        val parameters = result.parameters!!
        val mode = parameters.getJSONObject("properties").getJSONObject("mode")
        val enumValues = mode.getJSONArray("enum")
        assertEquals(2, enumValues.length())
        assertEquals("fast", enumValues.getString(0))
        assertEquals("slow", enumValues.getString(1))
        assertFalse(parameters.getBoolean("additionalProperties"))
    }

    @Test
    fun missingSchemaMapsToEmptyObjectParameters() {
        val fromNull = McpSchemaMapper.mapToGeminiParameters(null as String?)
        val fromBlank = McpSchemaMapper.mapToGeminiParameters("   ")
        val fromEmptyObject = McpSchemaMapper.mapToGeminiParameters("{}")

        for (result in listOf(fromNull, fromBlank, fromEmptyObject)) {
            assertTrue(result.ok)
            assertEquals("OBJECT", result.parameters!!.getString("type"))
            assertEquals(0, result.parameters!!.getJSONObject("properties").length())
            assertTrue(result.ignoredKeywords.isNotEmpty())
        }
    }

    @Test
    fun invalidJsonFailsWithReason() {
        val result = McpSchemaMapper.mapToGeminiParameters("not-json{")
        assertFalse(result.ok)
        assertTrue(result.errors.first(), result.errors.first().contains("not valid JSON"))
    }

    @Test
    fun unsupportedKeywordFailsInsteadOfSilentlyDropping() {
        val schema = JSONObject(
            """{"type":"object","properties":{"a":{"type":"string"}},"anyOf":[{"type":"string"}]}"""
        )
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("anyOf") })
    }

    @Test
    fun schemaValuedAdditionalPropertiesFails() {
        val schema = JSONObject("""{"type":"object","additionalProperties":{"type":"string"}}""")
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("additionalProperties") })
    }

    @Test
    fun refPropertyFailsInsteadOfBeingDropped() {
        val schema = JSONObject("""{"type":"object","properties":{"a":{"${'$'}ref":"#"}}}""")
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("\$ref") })
    }

    @Test
    fun constraintKeywordsAreReportedNotSilent() {
        val schema = JSONObject(
            """{"type":"object","properties":{"q":{"type":"string","minLength":3,"format":"email"}}}"""
        )
        val result = McpSchemaMapper.mapToGeminiParameters(schema)

        assertTrue(result.errors.toString(), result.ok)
        val mapped = result.parameters!!.getJSONObject("properties").getJSONObject("q")
        assertEquals("STRING", mapped.getString("type"))
        assertFalse(mapped.has("minLength"))
        assertTrue(result.ignoredKeywords.any { it.contains("minLength") })
        assertTrue(result.ignoredKeywords.any { it.contains("format") })
    }

    @Test
    fun nonStringTypeFails() {
        val schema = JSONObject("""{"type":["string","null"]}""")
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertFalse(result.ok)
    }

    @Test
    fun topLevelNonObjectFails() {
        val result = McpSchemaMapper.mapToGeminiParameters("""{"type":"string"}""")
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("object schema") })
    }

    @Test
    fun enumTypeMismatchFails() {
        val schema = JSONObject("""{"type":"string","enum":["a",1]}""")
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("enum value") })
    }

    @Test
    fun missingTypeWithPropertiesIsInferredAsObject() {
        val schema = JSONObject("""{"properties":{"q":{"type":"string"}}}""")
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertTrue(result.errors.toString(), result.ok)
        assertEquals("OBJECT", result.parameters!!.getString("type"))
    }

    @Test
    fun schemaWithoutTypeFails() {
        val result = McpSchemaMapper.mapToGeminiParameters("""{"description":"nothing here"}""")
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("no 'type'") })
    }

    @Test
    fun excessiveNestingFails() {
        var schema: JSONObject = JSONObject().put("type", "string")
        repeat(10) { index ->
            schema = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject().put("level$index", schema))
        }
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("nests deeper") })
    }

    @Test
    fun propertyOrderIsDeterministic() {
        val first = JSONObject("""{"type":"object","properties":{"b":{"type":"string"},"a":{"type":"integer"}}}""")
        val props = JSONObject()
        props.put("a", JSONObject().put("type", "integer"))
        props.put("b", JSONObject().put("type", "string"))
        val second = JSONObject().put("type", "object").put("properties", props)

        val firstMapped = McpSchemaMapper.mapToGeminiParameters(first).parameters!!.toString()
        val secondMapped = McpSchemaMapper.mapToGeminiParameters(second).parameters!!.toString()
        assertEquals(firstMapped, secondMapped)
        assertTrue(firstMapped.indexOf("\"a\"") < firstMapped.indexOf("\"b\""))
    }

    @Test
    fun controlCharactersInDescriptionAreSanitized() {
        val schema = JSONObject().put("type", "object").put(
            "properties",
            JSONObject().put(
                "q",
                JSONObject().put("type", "string").put("description", "hi there\nplease")
            )
        )
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertTrue(result.errors.toString(), result.ok)
        val description = result.parameters!!.getJSONObject("properties").getJSONObject("q").getString("description")
        assertFalse(description.any { it.isISOControl() })
        assertEquals("hi there please", description)
    }

    @Test
    fun controlPropertyNameFails() {
        val schema = JSONObject().put("type", "object").put(
            "properties",
            JSONObject().put("bad" + 0.toChar() + "name", JSONObject().put("type", "string"))
        )
        val result = McpSchemaMapper.mapToGeminiParameters(schema)
        assertFalse(result.ok)
        assertTrue(result.errors.toString(), result.errors.any { it.contains("property name") })
    }

    @Test
    fun topLevelArraySchemaFailsBecauseParametersMustBeObject() {
        val result = McpSchemaMapper.mapToGeminiParameters("""{"type":"array","items":{"type":"string"}}""")
        assertFalse(result.ok)
        assertTrue(result.errors.isNotEmpty())
    }
}
