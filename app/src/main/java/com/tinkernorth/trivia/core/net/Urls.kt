// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.net

/** The server the app uses until the host picks another. */
const val DEFAULT_SERVER_ADDRESS = "https://northern-reel.tinkernorth.com"

/** A server address the host typed, read the way docs/api.md ("The server address") describes. */
sealed interface ServerAddress {
    /**
     * [address] is what the host typed, trimmed, with `https://` added when it named no scheme and the
     * scheme and host in lower case; [catalogUrl] is where the catalog is fetched from.
     */
    data class Valid(
        val address: String,
        val catalogUrl: String,
    ) : ServerAddress

    data class Invalid(
        val problem: AddressProblem,
    ) : ServerAddress
}

/** Why a typed server address cannot be used, so the server dialog can say what to fix. */
enum class AddressProblem {
    Blank,

    // A port that is not a number from 0 to 65535, or brackets that do not hold a whole IPv6 host.
    NotAWebAddress,
    UnsupportedScheme,

    // http in a build that only allows https.
    CleartextNotAllowed,
    NoHost,
    UserInfo,
    QueryOrFragment,

    // Spaces or other characters a URL cannot hold unencoded.
    InvalidCharacters,
}

/**
 * The catalog URL for a server address: trimmed, given `https://` when it has no `://`, refused unless
 * it is an https URL (or http, when [allowCleartext]) with a host and no user name, password, query or
 * fragment. A path ending in `.json` is the catalog itself; any other path gets `v1/catalog.json`.
 */
fun normaliseServerAddress(
    input: String,
    allowCleartext: Boolean,
): ServerAddress {
    val trimmed = input.trim()
    val text = if (trimmed.isEmpty() || "://" in trimmed) trimmed else "https://$trimmed"
    val problem = addressProblem(text, allowCleartext)
    if (problem != null) return ServerAddress.Invalid(problem)
    val parts = splitUriReference(text)
    val normalised = parts.copy(scheme = parts.scheme?.lowercase(), authority = parts.authority?.lowercase())
    val catalogUrl = catalogUrlOf(normalised)
    return if (requestUrlOf(catalogUrl, allowCleartext) is RequestUrl.Usable) {
        ServerAddress.Valid(address = normalised.toUriString(), catalogUrl = catalogUrl)
    } else {
        ServerAddress.Invalid(AddressProblem.NotAWebAddress)
    }
}

/**
 * A document's URL field resolved against [base], the document's final URL after redirects, as RFC 3986
 * section 5 describes, without its fragment. Null when the field is not usable (docs/api.md, "Usable
 * URLs"): not 1 to 2048 characters of the contract's URL syntax, or not an https URL with a host and no
 * user info once resolved (http also counts when [allowCleartext]).
 */
fun resolveUrl(
    value: String,
    base: String,
    allowCleartext: Boolean,
): String? {
    val isWellFormed = value.length in 1..MAX_URL_LENGTH && isContractUrlSyntax(value, allowCleartext)
    if (!isWellFormed) return null
    val resolved = resolveReference(splitUriReference(base), splitUriReference(value))
    val scheme = resolved.scheme?.lowercase()
    val absolute = resolved.copy(scheme = scheme).toUriString()
    return absolute.takeIf { requestUrlOf(it, allowCleartext) is RequestUrl.Usable }
}

private fun addressProblem(
    text: String,
    allowCleartext: Boolean,
): AddressProblem? {
    val parts = splitUriReference(text)
    val scheme = parts.scheme?.lowercase()
    val authority = parts.authority.orEmpty()
    return when {
        text.isEmpty() -> AddressProblem.Blank
        !isWellFormedAuthority(authority) -> AddressProblem.NotAWebAddress
        scheme != HTTPS && scheme != HTTP -> AddressProblem.UnsupportedScheme
        !isAllowedScheme(scheme, allowCleartext) -> AddressProblem.CleartextNotAllowed
        hostOf(authority) == null -> AddressProblem.NoHost
        '@' in authority -> AddressProblem.UserInfo
        '?' in text || '#' in text -> AddressProblem.QueryOrFragment
        !HTTP_OR_HTTPS_URL.matches(text) -> AddressProblem.InvalidCharacters
        else -> null
    }
}

private fun catalogUrlOf(address: UriParts): String {
    val isCatalog = address.path.lowercase().endsWith(CATALOG_SUFFIX)
    if (isCatalog) return address.toUriString()
    val folder = if (address.path.endsWith('/')) address else address.copy(path = address.path + "/")
    return resolveReference(folder, splitUriReference(CATALOG_PATH)).toUriString()
}

/** Whether a URL with the lower-case [scheme] may be fetched: https, and http too when [allowCleartext]. */
internal fun isAllowedScheme(
    scheme: String?,
    allowCleartext: Boolean,
): Boolean = scheme == HTTPS || (allowCleartext && scheme == HTTP)

/** Whether [value] is written in the contract's URL syntax, the `url` rule of api/schema/common.schema.json. */
internal fun isContractUrlSyntax(
    value: String,
    allowCleartext: Boolean,
): Boolean = (if (allowCleartext) HTTP_OR_HTTPS_URL else HTTPS_URL).matches(value)

private const val HTTPS = "https"
private const val HTTP = "http"
private const val CATALOG_PATH = "v1/catalog.json"
private const val CATALOG_SUFFIX = ".json"

// The contract's URL rule: the `url` pattern of api/schema/common.schema.json (which describes release
// builds), with http allowed when cleartext is. check_trivia_server.py holds the same expression.
private const val URL_CHARACTER = """[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]"""
private const val AUTHORITY = """(?:[A-Za-z0-9\-._~!$&'()*+,;=%]+|\[[A-Za-z0-9\-._~!$&'()*+,;=:%]+\])(?::[0-9]*)?"""

private fun urlPattern(scheme: String): Regex =
    Regex(
        """(?!.*%(?![0-9A-Fa-f]{2}))(?:(?:$scheme:)?//$AUTHORITY(?:[/?#]$URL_CHARACTER*)?""" +
            """|(?![A-Za-z][A-Za-z0-9+.\-]*:)(?!//)$URL_CHARACTER+)""",
        RegexOption.DOT_MATCHES_ALL,
    )

private val HTTPS_URL = urlPattern("[Hh][Tt][Tt][Pp][Ss]")
private val HTTP_OR_HTTPS_URL = urlPattern("[Hh][Tt][Tt][Pp][Ss]?")
