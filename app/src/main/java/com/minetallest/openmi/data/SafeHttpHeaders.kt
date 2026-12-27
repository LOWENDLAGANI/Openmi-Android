package com.minetallest.openmi.data

import okhttp3.Request

/**
 * Translation-proof ASCII HTTP header names and OkHttp-safe header helpers.
 *
 * Standard header names are built from ASCII code points rather than plain English string
 * literals so third-party APK/DEX string translators cannot rewrite protocol headers (e.g.
 * turning `"Accept"` into `"Kabul Et"`), which otherwise crashes OkHttp's `Headers.checkName`.
 *
 * Dynamic header names and values (such as user-configured MCP headers or auth tokens) are
 * validated/sanitized to match OkHttp's RFC 7230 rules before being added to a request.
 */
object SafeHttpHeaders {
    private fun ascii(vararg codes: Int): String {
        val chars = CharArray(codes.size) { i -> codes[i].toChar() }
        return String(chars)
    }

    // "Accept"
    val ACCEPT: String = ascii(65, 99, 99, 101, 112, 116)

    // "Authorization"
    val AUTHORIZATION: String = ascii(65, 117, 116, 104, 111, 114, 105, 122, 97, 116, 105, 111, 110)

    // "Content-Type"
    val CONTENT_TYPE: String = ascii(67, 111, 110, 116, 101, 110, 116, 45, 84, 121, 112, 101)

    // "User-Agent"
    val USER_AGENT: String = ascii(85, 115, 101, 114, 45, 65, 103, 101, 110, 116)

    // "apikey"
    val APIKEY: String = ascii(97, 112, 105, 107, 101, 121)

    // "Prefer"
    val PREFER: String = ascii(80, 114, 101, 102, 101, 114)

    // "Retry-After"
    val RETRY_AFTER: String = ascii(82, 101, 116, 114, 121, 45, 65, 102, 116, 101, 114)

    // "Location"
    val LOCATION: String = ascii(76, 111, 99, 97, 116, 105, 111, 110)

    // "Mcp-Session-Id"
    val MCP_SESSION_ID: String = ascii(77, 99, 112, 45, 83, 101, 115, 115, 105, 111, 110, 45, 73, 100)

    // "X-Openmi-Queue-Ticket"
    val X_OPENMI_QUEUE_TICKET: String = ascii(
        88, 45, 79, 112, 101, 110, 109, 105, 45, 81, 117, 101, 117, 101, 45, 84, 105, 99, 107, 101, 116,
    )

    // "X-Openmi-Admin-Passphrase"
    val X_OPENMI_ADMIN_PASSPHRASE: String = ascii(
        88, 45, 79, 112, 101, 110, 109, 105, 45, 65, 100, 109, 105, 110, 45, 80, 97, 115, 115, 112, 104, 114, 97, 115, 101,
    )

    // "X-Openmi-Client"
    val X_OPENMI_CLIENT: String = ascii(
        88, 45, 79, 112, 101, 110, 109, 105, 45, 67, 108, 105, 101, 110, 116,
    )

    // "X-Openmi-Version"
    val X_OPENMI_VERSION: String = ascii(
        88, 45, 79, 112, 101, 110, 109, 105, 45, 86, 101, 114, 115, 105, 111, 110,
    )

    /**
     * Returns true iff [name] is non-empty and every character is printable non-whitespace ASCII
     * (`0x21..0x7E`), matching OkHttp's `Headers.checkName` constraint.
     */
    fun isValidHeaderName(name: String): Boolean {
        if (name.isEmpty()) return false
        for (i in name.indices) {
            val code = name[i].code
            if (code !in 0x21..0x7E) return false
        }
        return true
    }

    /**
     * Strips characters rejected by OkHttp's `Headers.checkValue` (anything outside `\t` and
     * `0x20..0x7E`, such as CR/LF or non-ASCII characters).
     */
    fun sanitizeHeaderValue(value: String): String {
        var needsClean = false
        for (i in value.indices) {
            val code = value[i].code
            if (code != 0x09 && code !in 0x20..0x7E) {
                needsClean = true
                break
            }
        }
        if (!needsClean) return value
        return buildString(value.length) {
            for (i in value.indices) {
                val ch = value[i]
                val code = ch.code
                if (code == 0x09 || code in 0x20..0x7E) {
                    append(ch)
                }
            }
        }
    }

}

/**
 * Safely sets a header on this [Request.Builder], skipping invalid header names and
 * sanitizing header values so OkHttp never throws `IllegalArgumentException`.
 */
fun Request.Builder.safeHeader(name: String, value: String): Request.Builder {
    val trimmedName = name.trim()
    if (!SafeHttpHeaders.isValidHeaderName(trimmedName)) return this
    return header(trimmedName, SafeHttpHeaders.sanitizeHeaderValue(value))
}

/**
 * Safely applies all valid headers from [headers] to this [Request.Builder].
 */
fun Request.Builder.safeHeaders(headers: Map<String, String>): Request.Builder {
    for ((k, v) in headers) {
        safeHeader(k, v)
    }
    return this
}
