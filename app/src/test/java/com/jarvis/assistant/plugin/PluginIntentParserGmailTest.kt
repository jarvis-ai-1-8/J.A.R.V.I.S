package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.router.PluginActions
import com.jarvis.assistant.plugin.router.PluginIntentParser
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginIntentParserGmailTest {

    private val parser = PluginIntentParser()

    @Test
    fun findEmailsFromSenderYieldsFromQuery() {
        val intent = parser.parse("Find emails from Boss")!!
        assertEquals(PluginActions.GMAIL_SEARCH, intent.action)
        assertEquals("from:Boss", intent.args["query"])
    }

    @Test
    fun findEmailAboutTopicYieldsTopicQuery() {
        val intent = parser.parse("Find the email about invoice")!!
        assertEquals(PluginActions.GMAIL_SEARCH, intent.action)
        assertEquals("invoice", intent.args["query"])
    }

    @Test
    fun draftAReplyYieldsCreateDraft() {
        val intent = parser.parse("Draft a reply.")!!
        assertEquals(PluginActions.GMAIL_CREATE_DRAFT, intent.action)
    }

    @Test
    fun readMyUnreadEmailsYieldsUnreadQuery() {
        val intent = parser.parse("Read my unread emails.")!!
        assertEquals(PluginActions.GMAIL_SEARCH, intent.action)
        assertEquals("is:unread", intent.args["query"])
    }

    @Test
    fun checkMyLatestEmailsYieldsInbox() {
        val intent = parser.parse("Check my latest emails.")!!
        assertEquals(PluginActions.GMAIL_LIST_INBOX, intent.action)
    }

    @Test
    fun summarizeMyInboxYieldsInbox() {
        val intent = parser.parse("Summarize my inbox.")!!
        assertEquals(PluginActions.GMAIL_LIST_INBOX, intent.action)
    }

    @Test
    fun sendThisEmailRequiresConfirmation() {
        val intent = parser.parse("Send this email.")!!
        assertEquals(PluginActions.GMAIL_SEND_EMAIL, intent.action)
        assertEquals(true, intent.requiresConfirmation)
    }
}
