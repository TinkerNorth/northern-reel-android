// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Trivia contributors.

package com.tinkernorth.trivia.contract

import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import com.tinkernorth.trivia.architecture.testing.appModuleDir
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The API contract's schema side: every fixture and every sample document is checked against the
 * JSON Schemas in api/schema, and the verdict must be the one api/fixtures/expected.json records.
 * Server authors validate their documents against these schemas, so a schema that drifted from the
 * documented outcomes would mislead them; the parser tests pin the app's side of the same files.
 */
class ApiSchemaFixturesTest {
    private val apiDir = System.getProperty(API_DIR_PROPERTY)?.let(::File) ?: File(appModuleDir().parentFile, "api")
    private val schemaDir = File(apiDir, "schema")
    private val expected = Json.parseToJsonElement(File(apiDir, "fixtures/expected.json").readText()).jsonObject

    // The schemas reference each other by relative ids, so the registry serves sibling files of
    // api/schema and nothing else; the draft 2020-12 meta-schemas come bundled with the validator.
    private val registry =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12) { builder ->
            builder.resourceLoaders { loaders -> loaders.resources(::schemaText) }
        }

    private fun schemaText(iri: String): String? {
        val name = iri.substringAfterLast('/')
        return File(schemaDir, name).takeIf { SCHEMA_FILE.matches(name) && it.isFile }?.readText()
    }

    private fun schema(name: String): Schema = registry.getSchema(SchemaLocation.of(File(schemaDir, name).toURI().toString()))

    private fun entries(section: String): List<JsonObject> = expected.getValue(section).jsonArray.map { it.jsonObject }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private fun documentFile(
        section: String,
        entry: JsonObject,
    ): File = File(apiDir, "${if (section == FIXTURES) "fixtures" else "sample"}/${entry.string("file")}")

    /** Schema errors for one document; a document that is not JSON at all fails with one line. */
    private fun schemaErrors(
        kind: String,
        text: String,
    ): List<String> {
        try {
            Json.parseToJsonElement(text)
        } catch (notJson: SerializationException) {
            return listOf("not JSON: ${notJson.message?.lineSequence()?.firstOrNull()}")
        }
        return schema("$kind.schema.json").validate(text, InputFormat.JSON).map { it.toString() }
    }

    private fun listedFiles(section: String): Set<File> = entries(section).map { documentFile(section, it).canonicalFile }.toSet()

    private fun jsonFilesUnder(dir: File): Set<File> =
        dir
            .walkTopDown()
            .filter { it.isFile && it.extension == "json" }
            .map { it.canonicalFile }
            .toSet()

    // ── Sweep ───────────────────────────────────────────────────────────────

    @Test
    fun `the contract files are found, so an empty sweep cannot pass by accident`() {
        assertEquals(
            SCHEMA_NAMES,
            schemaDir
                .list()
                .orEmpty()
                .filter { SCHEMA_FILE.matches(it) }
                .toSet(),
        )
        assertTrue("too few fixtures were read", entries(FIXTURES).size >= MIN_FIXTURES)
        assertTrue("too few sample documents were read", entries(SAMPLE).size >= MIN_SAMPLE_DOCUMENTS)
    }

    @Test
    fun `expected json lists every fixture and every sample document, and nothing else`() {
        val fixtures = jsonFilesUnder(File(apiDir, "fixtures/valid")) + jsonFilesUnder(File(apiDir, "fixtures/invalid"))
        assertEquals(fixtures, listedFiles(FIXTURES))
        assertEquals(jsonFilesUnder(File(apiDir, "sample/v1")), listedFiles(SAMPLE))
    }

    // ── Schemas ─────────────────────────────────────────────────────────────

    @Test
    fun `every schema is valid against the draft 2020-12 meta-schema`() {
        val metaSchema = registry.getSchema(SchemaLocation.of(META_SCHEMA))
        val invalid =
            SCHEMA_NAMES
                .associateWith { name -> metaSchema.validate(File(schemaDir, name).readText(), InputFormat.JSON).map { it.toString() } }
                .filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<String>>(), invalid)
    }

    @Test
    fun `the OpenAPI document takes every schema from api schema and copies none`() {
        val openApi = File(apiDir, "openapi.yaml").readText()
        val refs = REF.findAll(openApi).map { it.groupValues[1] }.toList()
        assertTrue("no \$ref was read", refs.isNotEmpty())
        val schemaRefs = refs.filter { it.startsWith("./schema/") }.map { it.removePrefix("./schema/").substringBefore('#') }
        assertEquals(emptyList<String>(), schemaRefs.filterNot { File(schemaDir, it).isFile })
        assertTrue("a document schema is not referenced", schemaRefs.containsAll(DOCUMENT_SCHEMA_NAMES))
        assertEquals(emptyList<String>(), refs.filterNot { it.startsWith("./schema/") || it.startsWith("#/components/") })
        assertEquals(emptyList<String>(), openApi.lines().filter { INLINE_SCHEMA_KEYWORD.containsMatchIn(it) })
    }

    // ── Fixtures and sample ─────────────────────────────────────────────────

    @Test
    fun `every fixture is valid or invalid against the schemas exactly as expected json says`() {
        val wrong =
            entries(FIXTURES).mapNotNull { entry ->
                val errors = schemaErrors(entry.string("kind"), documentFile(FIXTURES, entry).readText())
                val expectedValid = entry.getValue("schemaValid").jsonPrimitive.boolean
                if (errors.isEmpty() == expectedValid) {
                    null
                } else {
                    "${entry.string("file")}: expected ${if (expectedValid) "valid, got $errors" else "invalid, got valid"}"
                }
            }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `a fixture's folder says whether it is valid against the schemas`() {
        val misplaced =
            entries(FIXTURES)
                .filterNot { entry ->
                    val folder = if (entry.getValue("schemaValid").jsonPrimitive.boolean) "valid/" else "invalid/"
                    entry.string("file").startsWith(folder)
                }.map { it.string("file") }
        assertEquals(emptyList<String>(), misplaced)
    }

    @Test
    fun `the slide themes the app ships are valid against the theme schema`() {
        val themes = File(appModuleDir(), "src/main/res/raw").listFiles().orEmpty().filter { it.name.startsWith("theme_") }
        assertEquals(BUNDLED_THEMES, themes.size)
        val invalid = themes.associate { it.name to schemaErrors("theme", it.readText()) }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<String>>(), invalid)
    }

    @Test
    fun `every sample document is valid against the schemas`() {
        val invalid =
            entries(SAMPLE).mapNotNull { entry ->
                val errors = schemaErrors(entry.string("kind"), documentFile(SAMPLE, entry).readText())
                val recorded = entry.getValue("schemaValid").jsonPrimitive.boolean
                if (errors.isEmpty() && recorded) null else "${entry.string("file")}: recorded $recorded, errors $errors"
            }
        assertEquals(emptyList<String>(), invalid)
    }
}

private const val API_DIR_PROPERTY = "trivia.apiDir"
private const val FIXTURES = "fixtures"
private const val SAMPLE = "sample"
private const val MIN_FIXTURES = 50
private const val MIN_SAMPLE_DOCUMENTS = 3
private const val BUNDLED_THEMES = 5
private const val META_SCHEMA = "https://json-schema.org/draft/2020-12/schema"
private val SCHEMA_FILE = Regex("""[a-z]+\.schema\.json""")
private val DOCUMENT_SCHEMA_NAMES = listOf("catalog", "pack", "question", "portrait", "theme", "audio").map { "$it.schema.json" }
private val SCHEMA_NAMES = (DOCUMENT_SCHEMA_NAMES + "common.schema.json").toSet()
private val REF = Regex("""\${'$'}ref:\s*"([^"]+)"""")

// Keywords that only appear in a schema written out inline, which the OpenAPI document must not
// hold: it refers to api/schema instead, so the two cannot drift apart. A parameter's
// `required: true` is OpenAPI's own field; a schema's `required` is a list.
private val INLINE_SCHEMA_KEYWORD = Regex("""^\s*((properties|items|oneOf|anyOf|allOf|enum|pattern):|required:\s*(\[|$))""")
