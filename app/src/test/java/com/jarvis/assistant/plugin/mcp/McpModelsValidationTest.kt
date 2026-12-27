package com.jarvis.assistant.plugin.mcp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class McpModelsValidationTest {

    @Test
    fun validHttpsServerPassesValidation() {
        val def = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "My MCP",
            endpoint = "https://mcp.example.com/mcp"
        )
        val result = def.validate()
        assertTrue(result.errors.joinToString(), result.ok)
    }

    @Test
    fun httpEndpointRejectedByDefault() {
        val def = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "Local",
            endpoint = "http://127.0.0.1:8080/mcp"
        )
        val result = def.validate()
        assertFalse(result.ok)
    }

    @Test
    fun localhostHttpAllowedOnlyWithExplicitOptIn() {
        val def = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "Local",
            endpoint = "http://localhost:8080/mcp",
            allowLocalhostHttp = true
        )
        assertTrue(def.validate().ok)

        val nonLocal = def.copy(endpoint = "http://example.com/mcp", allowLocalhostHttp = true)
        assertFalse(nonLocal.validate().ok)
    }

    @Test
    fun rejectsCredentialsAndFragmentAndBadScheme() {
        val bads = listOf(
            "https://user:pass@example.com/mcp",
            "https://example.com/mcp#frag",
            "ftp://example.com/mcp",
            "javascript:alert(1)"
        )
        for (endpoint in bads) {
            val result = McpServerDefinition(id = UUID.randomUUID().toString(), name = "X", endpoint = endpoint).validate()
            assertFalse("expected invalid: $endpoint", result.ok)
        }
    }

    @Test
    fun rejectsPrivateAndReservedHosts() {
        val bads = listOf(
            "https://10.0.0.5/mcp",
            "https://192.168.1.2/mcp",
            "https://169.254.169.254/mcp",
            "https://172.16.0.1/mcp"
        )
        for (endpoint in bads) {
            val result = McpServerDefinition(id = UUID.randomUUID().toString(), name = "X", endpoint = endpoint).validate()
            assertFalse("expected invalid: $endpoint", result.ok)
        }
    }

    @Test
    fun rejectsBlockedOrInvalidHeaders() {
        val def = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "X",
            endpoint = "https://mcp.example.com",
            headers = listOf(McpHeader("Host", "evil.example"))
        )
        assertFalse(def.validate().ok)

        val badName = def.copy(headers = listOf(McpHeader("Bad Header", "x")))
        assertFalse(badName.validate().ok)
    }

    @Test
    fun rejectsInvalidEnvNamesAndDuplicateNames() {
        val bad = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "X",
            endpoint = "https://mcp.example.com",
            environment = listOf(McpEnvVar("9BAD", "x"))
        )
        assertFalse(bad.validate().ok)

        val dup = bad.copy(environment = listOf(McpEnvVar("GOOD", "1"), McpEnvVar("GOOD", "2")))
        assertFalse(dup.validate().ok)
    }

    @Test
    fun stdioManagedRequiresCommandAndNoEndpoint() {
        val missingCommand = McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "stdio",
            transport = McpTransportType.STDIO_MANAGED,
            endpoint = null,
            command = null
        )
        assertFalse(missingCommand.validate().ok)

        val ok = missingCommand.copy(command = "/path/to/managed-binary")
        assertTrue(ok.validate().errors.joinToString(), ok.validate().ok)
    }
}
