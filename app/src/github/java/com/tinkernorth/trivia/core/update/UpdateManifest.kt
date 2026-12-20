// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.core.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

// latest.json (schema 1) parsing and validation: the ONLY reader of update
// metadata, with every rule enforced here once, so the reducer downstream may
// trust a parsed manifest completely. The release workflow publishes the file
// with every tagged release, Dish's shape with `trivia.apk` as its asset.
// Unknown extra fields are ignored (additive-only policy for schema 1).

// The permalink the app fetches (GitHub's Latest pointer; no api.github.com)
// and the only prefix a manifest asset URL may carry.
const val LATEST_MANIFEST_URL = "https://github.com/TinkerNorth/northern-reel-android/releases/latest/download/latest.json"
const val ASSET_URL_PREFIX = "https://github.com/TinkerNorth/northern-reel-android/releases/download/"
const val APK_ASSET_NAME = "trivia.apk"
const val MANIFEST_PRODUCT = "northern-reel-android"
const val MANIFEST_CHANNEL = "stable"

// Caps: the body is size-checked BEFORE the JSON parse (a captive portal's
// HTML splash can be arbitrarily large), and no plausible APK is half a
// gigabyte.
const val MANIFEST_MAX_BYTES = 64 * 1024
const val ASSET_MAX_BYTES = 500L * 1024 * 1024

enum class ManifestError {
    Oversize, // body > 64 KiB before parsing
    BadJson, // unparseable, or the root is not an object (portal HTML)
    UnsupportedSchema, // schema != 1 (greater = newer client required)
    WrongProduct, // product != "northern-reel-android"
    WrongChannel, // channel != "stable"
    BadVersion, // version not strict M.m.p
    BadMinimum, // minimumSupportedVersion malformed or > version
    MissingApkAsset, // no assets["trivia.apk"] object
    BadAssetUrl, // http://, lookalike host, or wrong path prefix
    BadSha, // not 64 lowercase hex
    BadSize, // outside (0, 500 MB)
}

data class UpdateAsset(
    val url: String,
    val sha256: String, // 64 lowercase hex
    val size: Long,
)

data class UpdateManifest(
    val version: String,
    val minimumSupportedVersion: String,
    val publishedAt: String, // display only, NEVER ordering
    val apkAsset: UpdateAsset, // the trivia.apk entry (required)
) {
    val downloadUrl: String get() = "https://github.com/TinkerNorth/northern-reel-android/releases/tag/$version"
}

sealed interface ParsedManifest {
    data class Ok(
        val manifest: UpdateManifest,
    ) : ParsedManifest

    data class Rejected(
        val error: ManifestError,
    ) : ParsedManifest
}

fun parseUpdateManifest(body: ByteArray): ParsedManifest {
    if (body.size > MANIFEST_MAX_BYTES) return ParsedManifest.Rejected(ManifestError.Oversize)
    val root = parseObject(body) ?: return ParsedManifest.Rejected(ManifestError.BadJson)
    val version = stringOf(root["version"]).orEmpty()
    val minimum = stringOf(root["minimumSupportedVersion"]).orEmpty()
    val apk = (root["assets"] as? JsonObject)?.get(APK_ASSET_NAME) as? JsonObject
    val asset =
        UpdateAsset(
            url = stringOf(apk?.get("url")).orEmpty(),
            sha256 = stringOf(apk?.get("sha256")).orEmpty(),
            size = numberOf(apk?.get("size"))?.toLong() ?: 0L,
        )
    val error = envelopeError(root, version, minimum) ?: assetError(apk, asset, version)
    return if (error != null) {
        ParsedManifest.Rejected(error)
    } else {
        ParsedManifest.Ok(
            UpdateManifest(
                version = version,
                minimumSupportedVersion = minimum,
                publishedAt = stringOf(root["publishedAt"]).orEmpty(),
                apkAsset = asset,
            ),
        )
    }
}

private val lenientJson = Json { ignoreUnknownKeys = true }

private fun parseObject(body: ByteArray): JsonObject? =
    runCatching {
        lenientJson.parseToJsonElement(body.decodeToString())
    }.getOrNull() as? JsonObject

// A JSON string, or null for anything else: a number where a string belongs
// fails validation the same way a missing field does.
private fun stringOf(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun numberOf(element: JsonElement?): Double? = (element as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull

private fun envelopeError(
    root: JsonObject,
    version: String,
    minimum: String,
): ManifestError? =
    when {
        numberOf(root["schema"]) != 1.0 -> ManifestError.UnsupportedSchema
        stringOf(root["product"]) != MANIFEST_PRODUCT -> ManifestError.WrongProduct
        stringOf(root["channel"]) != MANIFEST_CHANNEL -> ManifestError.WrongChannel
        !isValidVersion(version) -> ManifestError.BadVersion
        !isValidVersion(minimum) || isStrictlyNewer(minimum, version) -> ManifestError.BadMinimum
        else -> null
    }

private fun assetError(
    apk: JsonObject?,
    asset: UpdateAsset,
    version: String,
): ManifestError? =
    when {
        apk == null -> ManifestError.MissingApkAsset
        asset.url != "$ASSET_URL_PREFIX$version/$APK_ASSET_NAME" -> ManifestError.BadAssetUrl
        !isLowercaseHex64(asset.sha256) -> ManifestError.BadSha
        asset.size <= 0L || asset.size >= ASSET_MAX_BYTES -> ManifestError.BadSize
        else -> null
    }

private fun isLowercaseHex64(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }
