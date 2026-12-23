package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.GitHubCliCommandBuilder
import com.jarvis.assistant.plugin.github.GitHubCliCommandParser
import com.jarvis.assistant.plugin.github.GitHubCliException
import com.jarvis.assistant.plugin.github.GitHubCliGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCliCommandParserTest {

    private fun parse(vararg pairs: Pair<String, String>) =
        GitHubCliCommandParser.parse(mapOf(*pairs)).getOrThrow()

    @Test
    fun parsesAuthStatusAndRejectsCliLoginBuilder() {
        val status = parse("group" to "auth", "operation" to "status")
        val argv = GitHubCliCommandBuilder.build(status)
        assertEquals(
            listOf("auth", "status", "--hostname", "github.com", "--json", "hosts", "--no-refresh"),
            argv
        )
        assertNull(GitHubCliCommandBuilder.stdin(status))
        assertFalse(status.requiresConfirmation)

        val login = parse("group" to "auth", "operation" to "login")
        val failure = runCatching { GitHubCliCommandBuilder.build(login) }.exceptionOrNull()
        assertTrue(failure is GitHubCliException)
    }

    @Test
    fun parsesRepositoryListAndViewCommands() {
        val list = parse("group" to "repo", "operation" to "list", "owner" to "octocat", "limit" to "5")
        assertEquals(
            listOf("repo", "list", "octocat", "--limit", "5"),
            GitHubCliCommandBuilder.build(list)
        )
        assertFalse(list.requiresConfirmation)

        val listMine = parse("group" to "repo", "operation" to "list")
        assertEquals(listOf("repo", "list", "--limit", "30"), GitHubCliCommandBuilder.build(listMine))

        val view = parse("group" to "repo", "operation" to "view", "owner" to "octocat", "repo" to "hello")
        assertEquals(listOf("repo", "view", "octocat/hello"), GitHubCliCommandBuilder.build(view))

        // Combined owner/repo string is split and validated.
        val combined = parse("group" to "repo", "operation" to "view", "repo" to "octocat/hello")
        assertEquals("octocat", combined.owner)
        assertEquals("hello", combined.repo)
    }

    @Test
    fun parsesIssuePublicOperationsAndBodyStdin() {
        val list = parse(
            "group" to "issue", "operation" to "list",
            "owner" to "octocat", "repo" to "hello", "state" to "closed", "limit" to "10"
        )
        assertEquals(
            listOf("issue", "list", "--repo", "octocat/hello", "--limit", "10", "--state", "closed"),
            GitHubCliCommandBuilder.build(list)
        )
        assertFalse(list.requiresConfirmation)

        val view = parse(
            "group" to "issue", "operation" to "view",
            "owner" to "octocat", "repo" to "hello", "number" to "12"
        )
        assertEquals(
            listOf("issue", "view", "12", "--repo", "octocat/hello"),
            GitHubCliCommandBuilder.build(view)
        )

        val create = parse(
            "group" to "issue", "operation" to "create",
            "owner" to "octocat", "repo" to "hello",
            "title" to "Bug report", "body" to "Details\nsecond line"
        )
        assertTrue(create.requiresConfirmation)
        assertEquals(
            listOf("issue", "create", "--repo", "octocat/hello", "--title", "Bug report", "--body-file", "-"),
            GitHubCliCommandBuilder.build(create)
        )
        assertEquals("Details\nsecond line", GitHubCliCommandBuilder.stdin(create))

        val close = parse(
            "group" to "issue", "operation" to "close",
            "owner" to "octocat", "repo" to "hello", "number" to "12"
        )
        assertTrue(close.requiresConfirmation)
        assertEquals(
            listOf("issue", "close", "12", "--repo", "octocat/hello"),
            GitHubCliCommandBuilder.build(close)
        )
    }

    @Test
    fun parsesPullRequestPublicOperations() {
        val list = parse(
            "group" to "pr", "operation" to "list",
            "owner" to "octocat", "repo" to "hello", "state" to "merged"
        )
        assertEquals(
            listOf("pr", "list", "--repo", "octocat/hello", "--limit", "30", "--state", "merged"),
            GitHubCliCommandBuilder.build(list)
        )

        val create = parse(
            "group" to "pr", "operation" to "create",
            "owner" to "octocat", "repo" to "hello",
            "title" to "Fix bug", "body" to "Patch", "head" to "feature/fix", "base" to "main"
        )
        assertTrue(create.requiresConfirmation)
        assertEquals(
            listOf(
                "pr", "create", "--repo", "octocat/hello",
                "--title", "Fix bug", "--body-file", "-",
                "--head", "feature/fix", "--base", "main"
            ),
            GitHubCliCommandBuilder.build(create)
        )
        assertEquals("Patch", GitHubCliCommandBuilder.stdin(create))

        val merge = parse(
            "group" to "pr", "operation" to "merge",
            "owner" to "octocat", "repo" to "hello", "number" to "4"
        )
        assertTrue(merge.requiresConfirmation)
        assertEquals(
            listOf("pr", "merge", "4", "--repo", "octocat/hello", "--merge"),
            GitHubCliCommandBuilder.build(merge)
        )

        val close = parse(
            "group" to "pr", "operation" to "close",
            "owner" to "octocat", "repo" to "hello", "number" to "4"
        )
        assertTrue(close.requiresConfirmation)
        assertEquals(
            listOf("pr", "close", "4", "--repo", "octocat/hello"),
            GitHubCliCommandBuilder.build(close)
        )
    }

    @Test
    fun parsesWorkflowAndReleaseOperations() {
        val run = parse(
            "group" to "workflow", "operation" to "run",
            "owner" to "octocat", "repo" to "hello", "workflow" to "ci.yml", "ref" to "main"
        )
        assertTrue(run.requiresConfirmation)
        assertEquals(
            listOf("workflow", "run", "ci.yml", "--repo", "octocat/hello", "--ref", "main"),
            GitHubCliCommandBuilder.build(run)
        )

        val list = parse("group" to "workflow", "operation" to "list", "owner" to "octocat", "repo" to "hello")
        assertFalse(list.requiresConfirmation)
        assertEquals(
            listOf("workflow", "list", "--repo", "octocat/hello", "--limit", "30"),
            GitHubCliCommandBuilder.build(list)
        )

        val view = parse(
            "group" to "workflow", "operation" to "view",
            "owner" to "octocat", "repo" to "hello", "workflow" to "ci.yml"
        )
        assertEquals(
            listOf("workflow", "view", "ci.yml", "--repo", "octocat/hello"),
            GitHubCliCommandBuilder.build(view)
        )

        val releaseCreate = parse(
            "group" to "release", "operation" to "create",
            "owner" to "octocat", "repo" to "hello",
            "tag" to "v1.2.3", "title" to "Release 1.2.3", "body" to "Notes"
        )
        assertTrue(releaseCreate.requiresConfirmation)
        assertEquals(
            listOf(
                "release", "create", "v1.2.3", "--repo", "octocat/hello",
                "--title", "Release 1.2.3", "--notes-file", "-"
            ),
            GitHubCliCommandBuilder.build(releaseCreate)
        )
        assertEquals("Notes", GitHubCliCommandBuilder.stdin(releaseCreate))

        val releaseDelete = parse(
            "group" to "release", "operation" to "delete",
            "owner" to "octocat", "repo" to "hello", "tag" to "v1.2.3"
        )
        assertTrue(releaseDelete.requiresConfirmation)
        assertEquals(
            listOf("release", "delete", "v1.2.3", "--repo", "octocat/hello", "--yes"),
            GitHubCliCommandBuilder.build(releaseDelete)
        )

        val releaseList = parse("group" to "release", "operation" to "list", "owner" to "octocat", "repo" to "hello")
        assertFalse(releaseList.requiresConfirmation)
        assertEquals(
            listOf("release", "list", "--repo", "octocat/hello", "--limit", "30"),
            GitHubCliCommandBuilder.build(releaseList)
        )
    }

    @Test
    fun parsesApiMethodsAndRequiresConfirmationForMutations() {
        val get = parse(
            "group" to "api", "operation" to "request", "method" to "GET",
            "endpoint" to "/repos/octocat/hello/issues?state=open"
        )
        assertFalse(get.requiresConfirmation)
        assertEquals(
            listOf("api", "/repos/octocat/hello/issues?state=open", "--method", "GET"),
            GitHubCliCommandBuilder.build(get)
        )
        assertNull(GitHubCliCommandBuilder.stdin(get))

        val post = parse(
            "group" to "api", "operation" to "post",
            "endpoint" to "/repos/octocat/hello/issues",
            "json" to """{"title":"Bug"}"""
        )
        assertTrue(post.requiresConfirmation)
        assertEquals(
            listOf("api", "/repos/octocat/hello/issues", "--method", "POST", "--input", "-"),
            GitHubCliCommandBuilder.build(post)
        )
        assertEquals("""{"title":"Bug"}""", GitHubCliCommandBuilder.stdin(post))

        val del = parse(
            "group" to "api", "operation" to "request", "method" to "DELETE",
            "endpoint" to "/repos/octocat/hello/issues/1"
        )
        assertTrue(del.requiresConfirmation)
        assertEquals(GitHubCliGroup.API, del.group)
        assertEquals("delete", del.operation)
    }

    @Test
    fun rejectsInvalidInjectionAndMalformedArguments() {
        val invalidCases = listOf(
            mapOf("group" to "shell", "operation" to "run"),
            mapOf("group" to "repo", "operation" to "view", "owner" to "--help", "repo" to "hello"),
            mapOf("group" to "repo", "operation" to "view", "owner" to "octocat", "repo" to "hello;rm -rf /"),
            mapOf("group" to "repo", "operation" to "view", "owner" to "octocat", "repo" to "../hello"),
            mapOf("group" to "repo", "operation" to "view", "owner" to "octocat", "repo" to "hello", "owner" to "a", "repo_name" to "b/c"),
            mapOf("group" to "issue", "operation" to "view", "owner" to "octocat", "repo" to "hello"),
            mapOf("group" to "issue", "operation" to "view", "owner" to "octocat", "repo" to "hello", "number" to "0"),
            mapOf("group" to "issue", "operation" to "list", "owner" to "octocat", "repo" to "hello", "state" to "bogus"),
            mapOf("group" to "issue", "operation" to "list", "owner" to "octocat", "repo" to "hello", "limit" to "101"),
            mapOf("group" to "issue", "operation" to "create", "owner" to "octocat", "repo" to "hello"),
            mapOf("group" to "pr", "operation" to "create", "owner" to "octocat", "repo" to "hello", "title" to "Fix"),
            mapOf("group" to "pr", "operation" to "create", "owner" to "octocat", "repo" to "hello", "title" to "Fix", "head" to "--evil"),
            mapOf("group" to "workflow", "operation" to "run", "owner" to "octocat", "repo" to "hello"),
            mapOf("group" to "workflow", "operation" to "view", "owner" to "octocat", "repo" to "hello", "workflow" to "ci.yml", "ref" to "bad..ref"),
            mapOf("group" to "release", "operation" to "delete", "owner" to "octocat", "repo" to "hello", "tag" to "v1..2"),
            mapOf("group" to "api", "operation" to "get", "endpoint" to "https://evil.example/user"),
            mapOf("group" to "api", "operation" to "get", "endpoint" to "/repos/../user"),
            mapOf("group" to "api", "operation" to "get", "endpoint" to "/user", "json" to """{"x":1}"""),
            mapOf("group" to "api", "operation" to "get", "endpoint" to "/user", "json" to "not-json"),
            mapOf("group" to "api", "operation" to "request", "method" to "TRACE", "endpoint" to "/user"),
            mapOf("group" to "api", "operation" to "post", "method" to "GET", "endpoint" to "/user"),
            mapOf("group" to "api", "operation" to "get", "endpoint" to "/user", "body" to "x".repeat(64 * 1024 + 1))
        )
        for (args in invalidCases) {
            assertTrue("Expected rejection for $args", GitHubCliCommandParser.parse(args).isFailure)
        }
    }
}
