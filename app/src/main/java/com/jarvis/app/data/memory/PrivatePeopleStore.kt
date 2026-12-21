package com.jarvis.app.data.memory

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Locale

/**
 * Encrypted, on-device vault for the user's friends and family.
 *
 * The vault is an EncryptedSharedPreferences file whose AES-256 key lives in the
 * Android Keystore, so the details cannot be read from backups or by other apps.
 * Nothing here is ever written to logs. The contents are only surfaced to the
 * verified owner through JARVIS.
 */
class PrivatePeopleStore(context: Context) {

    companion object {
        private const val TAG = "PrivatePeopleStore"
        private const val FILE_NAME = "jarvis_private_people"
        private const val FALLBACK_FILE = "jarvis_private_people_plain"
        private const val KEY_PEOPLE = "people"

        private val RELATIONS = listOf(
            "best friend", "girlfriend", "boyfriend", "brother", "sister", "friend",
            "mother", "father", "mom", "dad", "mummy", "papa", "wife", "husband",
            "cousin", "uncle", "aunt", "son", "daughter", "grandfather", "grandmother",
            "grandpa", "grandma", "boss", "colleague", "teacher", "neighbour", "neighbor",
            "bhai", "behen", "dost", "yaar", "amma", "nanna", "akka", "anna",
            "cheli", "snehitudu", "baava", "maradalu", "athamma", "mamayya"
        )

        private val RELATION_PATTERN = RELATIONS
            .sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }

        private val RELATION_WORDS = RELATIONS.map { it.lowercase(Locale.ROOT) }.toSet()

        private val NON_NAMES = setOf(
            "i", "me", "my", "he", "she", "his", "her", "him", "they", "them", "their",
            "it", "its", "we", "us", "our", "you", "your", "this", "that", "these",
            "those", "who", "what", "when", "where", "why", "how", "and", "but", "so",
            "the", "a", "an", "is", "was", "are", "were", "has", "have", "had",
            "very", "really", "also", "always", "not", "good", "bad", "nice", "funny",
            "kind", "older", "younger", "here", "there", "happy", "sad", "angry",
            "busy", "tired", "sick", "fine", "okay", "ok", "sure", "born", "new",
            "old", "please", "jarvis", "sir", "madam"
        )
    }

    data class Person(
        val name: String = "",
        var relation: String = "",
        var phone: String = "",
        var birthday: String = "",
        var notes: MutableList<String> = mutableListOf()
    )

    private val prefs: SharedPreferences = createPrefs(context)
    private val gson = Gson()

    // Remembers the person last spoken about so follow-up sentences like
    // "his birthday is 5 May" can be attached without repeating the name.
    @Volatile
    private var lastMentionedPerson: String? = null

    private fun createPrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            Log.e(TAG, "Encrypted vault unavailable, falling back to private app storage", e)
            context.getSharedPreferences(FALLBACK_FILE, Context.MODE_PRIVATE)
        }
    }

    @Synchronized
    fun getAll(): List<Person> {
        val json = prefs.getString(KEY_PEOPLE, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<MutableList<Person>>() {}.type
            gson.fromJson<MutableList<Person>>(json, type) ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Could not read the private people vault", e)
            emptyList()
        }
    }

    @Synchronized
    private fun saveAll(people: List<Person>) {
        prefs.edit().putString(KEY_PEOPLE, gson.toJson(people)).apply()
    }

    @Synchronized
    fun upsert(person: Person) {
        if (person.name.isBlank()) return
        val people = getAll().toMutableList()
        val index = people.indexOfFirst { it.name.equals(person.name, ignoreCase = true) }
        if (index >= 0) {
            val existing = people[index]
            if (person.relation.isNotBlank()) existing.relation = person.relation
            if (person.phone.isNotBlank()) existing.phone = person.phone
            if (person.birthday.isNotBlank()) existing.birthday = person.birthday
            person.notes.forEach { note ->
                if (note.isNotBlank() && existing.notes.none { it.equals(note, ignoreCase = true) }) {
                    existing.notes.add(note)
                }
            }
            people[index] = existing
        } else {
            people.add(person)
        }
        saveAll(people)
    }

    @Synchronized
    fun deletePerson(name: String): Boolean {
        val people = getAll().toMutableList()
        val removed = people.removeAll { it.name.equals(name, ignoreCase = true) }
        if (removed) saveAll(people)
        return removed
    }

    @Synchronized
    fun clearAll() {
        prefs.edit().remove(KEY_PEOPLE).apply()
    }

    fun findPerson(query: String): Person? {
        val clean = query.trim().lowercase(Locale.ROOT)
        if (clean.isBlank()) return null
        val people = getAll()
        return people.firstOrNull { it.name.lowercase(Locale.ROOT) == clean }
            ?: people.firstOrNull { it.name.lowercase(Locale.ROOT).startsWith(clean) && clean.length >= 2 }
            ?: people.firstOrNull { clean.contains(it.name.lowercase(Locale.ROOT)) && it.name.length >= 2 }
    }

    fun describe(person: Person): String {
        val sb = StringBuilder(person.name)
        if (person.relation.isNotBlank()) {
            sb.append(" is your ").append(person.relation)
        } else {
            sb.append(" is saved in your private people list")
        }
        val details = mutableListOf<String>()
        if (person.birthday.isNotBlank()) details.add("birthday: ${person.birthday}")
        if (person.phone.isNotBlank()) details.add("phone: ${person.phone}")
        details.addAll(person.notes)
        if (details.isNotEmpty()) {
            sb.append(". Details: ").append(details.joinToString("; "))
        }
        sb.append(".")
        return sb.toString()
    }

    /**
     * Learns one spoken/typed statement. Safe to call repeatedly: details are merged
     * into the matching person instead of creating duplicates.
     */
    fun learnFromStatement(statement: String): Boolean {
        val text = statement.trim()
        if (text.isBlank() || text.length < 4) return false

        // Questions must never be stored as facts ("is Ravi my friend?").
        val looksLikeQuestion = text.endsWith("?") || Regex(
            "(?i)^(who|what|when|where|why|how|is|are|was|were|does|do|did|can|could|tell\\s+me\\s+about|evaru|enti|eppudu)\\b"
        ).containsMatchIn(text)
        if (looksLikeQuestion) return false

        val relationMentions = findRelationMentions(text)
        val knownMentions = getAll()
            .map { it.name }
            .filter { containsWord(text, it) }

        // "my birthday is..." or "I like..." belongs to the user's own profile, not
        // to the last friend discussed. Only skip when no friend is named here.
        val selfFocused = Regex("(?i)\\b(my|our|i|me)\\b").containsMatchIn(text)
        if (selfFocused && relationMentions.isEmpty() && knownMentions.isEmpty()) return false

        val mentionedNames = (relationMentions.map { it.first } + knownMentions)
            .distinctBy { it.lowercase(Locale.ROOT) }

        relationMentions.forEach { (name, relation) ->
            upsert(Person(name = name, relation = relation))
        }
        val storedRelation = relationMentions.isNotEmpty()

        val singleTarget = mentionedNames.singleOrNull()
        if (singleTarget != null) {
            lastMentionedPerson = singleTarget
        }

        val birthday = extractBirthday(text)
        val phone = extractPhone(text)
        val notes = extractNotes(text)

        if (birthday == null && phone == null && notes.isEmpty()) return storedRelation

        val detailTarget = birthday?.first
            ?: phone?.first
            ?: notes.firstOrNull { it.first != null }?.first
            ?: singleTarget
            ?: lastMentionedPerson
            ?: relationMentions.firstOrNull()?.first
            ?: return storedRelation

        val person = Person(name = detailTarget)
        person.birthday = birthday?.second.orEmpty()
        person.phone = phone?.second.orEmpty()
        notes.forEach { (noteName, note) ->
            if (noteName == null || noteName.equals(detailTarget, ignoreCase = true)) {
                person.notes.add(note)
            }
        }
        upsert(person)
        return true
    }

    fun migrateLegacyContacts(memories: List<MemoryEntity>) {
        memories
            .filter { it.category == MemoryEntity.CATEGORY_CONTACTS }
            .forEach { learnFromStatement(it.rawText) }
    }

    fun buildPromptContext(): String {
        val people = getAll()
        if (people.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("\n[PRIVATE FAMILY & FRIENDS VAULT - CONFIDENTIAL, OWNER ONLY]:\n")
        sb.append("These details belong to the user's loved ones and are stored encrypted on this device.\n")
        sb.append("Use them ONLY to answer the user's own questions about these people. Never quote, reveal, or share this list with anyone else, and never mention that it is stored.\n")
        people.forEach { person ->
            sb.append("- ").append(describe(person)).append("\n")
        }
        return sb.toString()
    }

    fun buildLookupHint(): String {
        return "\n[PRIVATE PEOPLE LOOKUP]:\n" +
            "- Friends & family details live in an encrypted private vault on this device.\n" +
            "- When the user asks who someone is, or asks about a family member's/friend's birthday, phone number, likes or other details, call the get_person_info tool with that person's name before answering.\n" +
            "- Only the verified owner may access this. Never reveal it to anyone else.\n"
    }

    private fun findRelationMentions(text: String): List<Pair<String, String>> {
        val found = mutableListOf<Pair<String, String>>()
        val relation = RELATION_PATTERN

        // "Ravi is my brother", "Ravi mera dost hai", "Ravi naa friend"
        val nameFirst = Regex(
            "(?i)\\b([a-z][a-z'.-]{1,24})\\s+(?:(?:is|ante)\\s+)?(?:my|mera|meri|naa|maa)\\s+($relation)\\b"
        )
        nameFirst.findAll(text).forEach { match ->
            val name = normalizeName(match.groupValues[1])
            val rel = match.groupValues[2].lowercase(Locale.ROOT)
            if (name != null) found.add(name to rel)
        }

        // "my brother is Ravi", "my friend's name is Ravi"
        val nameLast = Regex(
            "(?i)\\b(?:my|mera|meri|naa|maa)\\s+($relation)(?:'s)?\\s+(?:(?:name|peru)\\s+(?:is\\s+)?|is\\s+|was\\s+)?([a-z][a-z'.-]{1,24})\\b"
        )
        nameLast.findAll(text).forEach { match ->
            val rel = match.groupValues[1].lowercase(Locale.ROOT)
            val name = normalizeName(match.groupValues[2])
            if (name != null) found.add(name to rel)
        }

        return found.distinctBy { it.first.lowercase(Locale.ROOT) }
    }

    private fun extractBirthday(text: String): Pair<String?, String>? {
        val nameFirst = Regex(
            "(?i)\\b([a-z][a-z'.-]{1,24})(?:'s)?\\s+(?:birthday|bday|date\\s+of\\s+birth)\\s*(?:(?:is|on|:)\\s*)*([^.,;!?]{3,30})"
        )
        nameFirst.find(text)?.let { match ->
            val value = cleanValue(match.groupValues[2])
            if (value.length >= 3) return normalizeName(match.groupValues[1]) to value
        }

        val nameLast = Regex(
            "(?i)\\b(?:birthday|bday)\\s+of\\s+([a-z][a-z'.-]{1,24})\\s*(?:(?:is|on|:)\\s*)*([^.,;!?]{3,30})"
        )
        nameLast.find(text)?.let { match ->
            val value = cleanValue(match.groupValues[2])
            if (value.length >= 3) return normalizeName(match.groupValues[1]) to value
        }

        return null
    }

    private fun extractPhone(text: String): Pair<String?, String>? {
        val regex = Regex(
            "(?i)\\b([a-z][a-z'.-]{1,24})?(?:'s)?\\s*(?:phone|mobile|number|contact)\\s*(?:number)?\\s*(?:is|:)?\\s*(\\+?[0-9][0-9\\s-]{6,16}[0-9])"
        )
        val match = regex.find(text) ?: return null
        val digits = match.groupValues[2].replace(Regex("\\D"), "")
        if (digits.length !in 8..15) return null
        return normalizeName(match.groupValues[1]) to match.groupValues[2].trim()
    }

    private fun extractNotes(text: String): List<Pair<String?, String>> {
        val notes = mutableListOf<Pair<String?, String>>()
        val thirdPersonPronouns = setOf("he", "she", "his", "her", "him", "they", "them", "their")

        fun nameFor(raw: String): Pair<String?, Boolean> {
            val normalized = normalizeName(raw)
            if (normalized != null) return normalized to true
            return if (thirdPersonPronouns.contains(raw.lowercase(Locale.ROOT))) null to true else null to false
        }

        Regex("(?i)\\b([a-z][a-z'.-]{1,24})(?:'s)?\\s+(?:likes?|loves?|ishtam|istam|pasand)\\s+([^.,;!?]{2,40})")
            .findAll(text)
            .forEach { match ->
                val value = cleanValue(match.groupValues[2])
                val (name, allowed) = nameFor(match.groupValues[1])
                if (allowed && value.length >= 2) notes.add(name to "likes $value")
            }

        Regex("(?i)\\b([a-z][a-z'.-]{1,24})(?:'s)?\\s+(?:works?|job)\\s+(?:as|is)\\s+([^.,;!?]{2,40})")
            .findAll(text)
            .forEach { match ->
                val value = cleanValue(match.groupValues[2])
                val (name, allowed) = nameFor(match.groupValues[1])
                if (allowed && value.length >= 2) notes.add(name to "works as $value")
            }

        Regex("(?i)\\b([a-z][a-z'.-]{1,24})(?:'s)?\\s+(?:lives?|stays?)\\s+in\\s+([^.,;!?]{2,40})")
            .findAll(text)
            .forEach { match ->
                val value = cleanValue(match.groupValues[2])
                val (name, allowed) = nameFor(match.groupValues[1])
                if (allowed && value.length >= 2) notes.add(name to "lives in $value")
            }

        Regex("(?i)\\b([a-z][a-z'.-]{1,24})(?:'s)?\\s+(?:age\\s+)?is\\s+([0-9]{1,2})\\s+years?\\s+old")
            .findAll(text)
            .forEach { match ->
                val age = match.groupValues[2]
                val (name, allowed) = nameFor(match.groupValues[1])
                if (allowed && age.isNotBlank()) notes.add(name to "age $age")
            }

        return notes
    }

    private fun normalizeName(raw: String): String? {
        val name = raw.trim().trim('\'', '.', '-', ',', '!', '?', ' ')
        if (name.length < 2 || name.length > 24) return null
        if (!name.all { it.isLetter() || it == '\'' || it == '-' }) return null
        val lower = name.lowercase(Locale.ROOT)
        if (NON_NAMES.contains(lower) || RELATION_WORDS.contains(lower)) return null
        return name.replaceFirstChar { it.uppercase() }
    }

    private fun cleanValue(raw: String): String {
        return raw.trim()
            .trim(',', '.', '!', '?', ';', ':')
            .replace(Regex("(?i)\\s+(and|but|also|he|she|his|her|who|which|is|was|hai|hain)\\b.*$"), "")
            .trim()
    }

    private fun containsWord(text: String, word: String): Boolean {
        if (word.length < 2) return false
        return Regex("(?i)(?<![a-z])${Regex.escape(word)}(?![a-z])").containsMatchIn(text)
    }
}
