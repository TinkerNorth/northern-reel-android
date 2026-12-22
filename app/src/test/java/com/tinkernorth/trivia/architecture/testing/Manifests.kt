// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.architecture.testing

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

// The root elements of the manifests a shipped build merges: main and both distribution flavors'. The
// debug build's own manifest never reaches a store.
internal fun shippedManifests(): List<Element> =
    SHIPPED_SOURCE_SETS
        .map { File(appModuleDir(), "src/$it/AndroidManifest.xml") }
        .filter { it.isFile }
        .map(::rootOf)

internal fun Element.elementsNamed(tag: String): List<Element> {
    val nodes = getElementsByTagName(tag)
    return List(nodes.length) { nodes.item(it) as Element }
}

internal fun Element.androidAttribute(name: String): String = getAttributeNS(ANDROID_NS, name)

private fun rootOf(manifest: File): Element {
    val factory =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(DISALLOW_DOCTYPE, true)
        }
    return factory.newDocumentBuilder().parse(manifest).documentElement
}

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"

private val SHIPPED_SOURCE_SETS = listOf("main", "github", "play")
