package com.jarvis.assistant.security

/**
 * Parsing and matching helpers for pinned release signing certificates.
 *
 * A pin may be provided as a single SHA-256 fingerprint (with or without colons,
 * any case) or as multiple comma/semicolon/newline separated fingerprints.
 * Anything that is not exactly 64 hexadecimal characters is ignored so a
 * malformed or empty pin can never accidentally match a signer.
 */
internal fun parsePinnedCertSha256(raw: String): Set<String> =
    raw.split(',', ';', '\n', '\r')
        .map { it.filter(Char::isLetterOrDigit).uppercase() }
        .filter { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'A'..'F' } }
        .toSet()

internal fun isSignerTrusted(signerSha256: Collection<String>, pinnedSha256Raw: String): Boolean {
    val expected = parsePinnedCertSha256(pinnedSha256Raw)
    if (expected.isEmpty()) return false
    return signerSha256.any { signer ->
        val normalized = signer.filter(Char::isLetterOrDigit).uppercase()
        normalized in expected
    }
}
