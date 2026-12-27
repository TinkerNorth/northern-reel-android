import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

// Firebase plugins only apply when google-services.json is present so local builds without Firebase still work.
val googleServicesJson = file("google-services.json")
val firebaseEnabled = googleServicesJson.exists()
if (firebaseEnabled) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
}

// Config-cache safe: git runs inside a ValueSource and env vars come from providers, so the version is
// not read via process/exec state at configuration time the way System.getenv/ProcessBuilder would be.
abstract class GitDescribeValueSource : ValueSource<String, ValueSourceParameters.None> {
    @get:Inject abstract val execOps: ExecOperations

    override fun obtain(): String {
        val stdout = ByteArrayOutputStream()
        val ran =
            runCatching {
                execOps.exec {
                    commandLine("git", "describe", "--tags", "--match", "[0-9]*.[0-9]*.[0-9]*", "--abbrev=0")
                    standardOutput = stdout
                    errorOutput = ByteArrayOutputStream()
                    isIgnoreExitValue = true
                }
            }
        return if (ran.isSuccess) stdout.toString().trim() else ""
    }
}

data class ResolvedVersion(
    val code: Int,
    val name: String,
)

fun resolveVersion(): ResolvedVersion {
    val envCode = providers.environmentVariable("TRIVIA_VERSION_CODE").orNull?.toIntOrNull()
    val envName = providers.environmentVariable("TRIVIA_VERSION_NAME").orNull?.takeIf { it.isNotBlank() }
    if (envCode != null && envName != null) return ResolvedVersion(envCode, envName)

    val describe = providers.of(GitDescribeValueSource::class.java) {}.get()
    val match =
        Regex("^(\\d+)\\.(\\d+)\\.(\\d+)").find(describe) ?: return ResolvedVersion(1, "0.0.0")
    val (major, minor, patch) = match.destructured
    return ResolvedVersion(
        code = (major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()).coerceAtLeast(1),
        name = describe,
    )
}

val resolvedVersion = resolveVersion()

@CacheableTask
abstract class CopyProjectLicenses : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val lgpl: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val gpl: RegularFileProperty

    @get:OutputDirectory
    abstract val destination: DirectoryProperty

    @TaskAction
    fun copyTexts() {
        val folder = destination.get().dir("licenses/trivia").asFile
        folder.mkdirs()
        lgpl.get().asFile.copyTo(folder.resolve("LGPL-3.0.txt"), overwrite = true)
        gpl.get().asFile.copyTo(folder.resolve("GPL-3.0.txt"), overwrite = true)
    }
}

androidComponents.onVariants { variant ->
    val licenseAssets =
        tasks.register<CopyProjectLicenses>("copy${variant.name.replaceFirstChar(Char::titlecase)}ProjectLicenses") {
            lgpl.set(rootProject.layout.projectDirectory.file("LICENSE"))
            gpl.set(rootProject.layout.projectDirectory.file("COPYING.GPL3"))
        }
    variant.sources.assets?.addGeneratedSourceDirectory(licenseAssets, CopyProjectLicenses::destination)
}

android {
    namespace = "com.tinkernorth.trivia"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.tinkernorth.northernreel"
        minSdk = 24
        targetSdk = 37
        versionCode = resolvedVersion.code
        versionName = resolvedVersion.name

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Orchestrator wipes app data (prefs, stores) between tests.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"

        ndk {
            // The on-device segmentation runtime is native code, and many TV devices run a 32-bit
            // (armeabi-v7a) userspace.
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }

    // Distribution channel decides how the donate screen takes money and who delivers updates.
    // Both flavors ship the same touchpoints from src/main and their own implementations: github
    // links out to external payment rails and checks GitHub Releases for updates, play sells tips
    // through Play Billing, which Google Play's Payments policy requires of Play-distributed apps,
    // and leaves updates to the store. External payment links never compile into the Play artifact.
    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            isDefault = true
        }
        create("play") {
            dimension = "distribution"
        }
    }

    signingConfigs {
        val keystoreFile = providers.environmentVariable("TRIVIA_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = providers.environmentVariable("TRIVIA_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("TRIVIA_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("TRIVIA_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            // Every Kotlin warning (deprecations, unchecked casts, redundant code) fails the build:
            // the tree carries none, and the few deprecated platform calls that have no
            // replacement below their API gate are each marked in place with the reason.
            allWarningsAsErrors.set(true)
        }
    }
    buildFeatures {
        compose = true
        viewBinding = true
        // BuildConfig.DEBUG gates cleartext to a local server and Settings reads BuildConfig.VERSION_*;
        // AGP 8 makes BuildConfig opt-in.
        buildConfig = true
    }
    androidResources {
        // The segmentation model is memory-mapped straight out of the APK, which only works when
        // it is stored uncompressed.
        noCompress += "tflite"
    }
    packaging {
        jniLibs {
            // Map the 16KB-aligned .so straight from the APK instead of extracting to disk on install.
            useLegacyPackaging = false
            // Only LiteRT's newer CompiledModel API loads liblitert_jni.so; the classic interpreter used
            // here loads libLiteRt.so alone, so the other library would be dead weight in every ABI.
            excludes += "**/liblitert_jni.so"
        }
    }

    lint {
        error += "MissingTranslation"
        abortOnError = true
        checkReleaseBuilds = true
        // Lint warnings fail the build like errors do: the tree carries zero, and a new one
        // is fixed at its cause rather than tolerated.
        warningsAsErrors = true
        // The three upstream-availability checks are the exception, because they are not
        // statements about this code: they fire when someone else publishes a release, so a
        // pull request that was green turns red with nothing changed here and no cause to
        // fix. Gating on them leaves only two answers, a marker in the catalog or an
        // unplanned bump inside an unrelated change, and both are worse than the finding.
        // They stay on and stay in the report CI uploads, so the signal is still on every
        // run; .github/dependabot.yml is what acts on it, weekly, as a pull request that
        // carries the diff and its own verification.
        informational +=
            listOf(
                "AndroidGradlePluginVersion",
                "GradleDependency",
                "NewerVersionAvailable",
            )
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            // The API contract tests read the schemas, fixtures and sample server under api/
            // at the repository root. The folder is a declared input as well as a system
            // property, so editing a fixture reruns them instead of leaving them up to date.
            val apiDirectory = rootProject.layout.projectDirectory.dir("api")
            all { test ->
                test.inputs
                    .dir(apiDirectory)
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                    .withPropertyName("apiContract")
                test.systemProperty("trivia.apiDir", apiDirectory.asFile.absolutePath)
                // Other tests read the tree itself: the guards sweep every source set's code, manifests and
                // resources (both flavors', so a flavor's run checks files its own build never compiles),
                // the theme tests read the bundled theme documents and the defaults table of docs/api.md,
                // and the Play build's product ids are pinned to play/products.json. Each is an input, so
                // a change to any of them, in either flavor, reruns both flavors' tests.
                test.inputs
                    .dir(layout.projectDirectory.dir("src"))
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                    .withPropertyName("appSources")
                test.inputs
                    .file(rootProject.layout.projectDirectory.file("docs/api.md"))
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                    .withPropertyName("apiDocument")
                test.inputs
                    .file(rootProject.layout.projectDirectory.file("play/products.json"))
                    .withPathSensitivity(PathSensitivity.RELATIVE)
                    .withPropertyName("playProducts")
            }
        }
        // Run each instrumented test in its own process via Android Test Orchestrator,
        // clearing app state between them, so one test's session and stores never leak
        // into the next.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }

    sourceSets {
        getByName("androidTest") {
            // The instrumented segmentation test cuts a real photo out: the space sample's public domain
            // portraits under api/, carried in the test APK only.
            val samplePortraits = rootProject.layout.projectDirectory.dir("api/sample/v1/media/space")
            assets.directories += samplePortraits.asFile.path
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.navigation.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    // The music that loops under the slides; only Media3's stable API is used.
    implementation(libs.androidx.media3.exoplayer)
    // QR codes for web addresses: most TVs have no browser, so a link shows as a code a phone can scan.
    // The tests decode every code with the same library.
    implementation(libs.zxing.core)
    // On-device image segmentation: cuts a mystery star out of an ordinary photo while a pack is
    // prepared, with the selfie segmentation model bundled in assets/models. CPU only; its native
    // libraries are the reason for the ABI filters above.
    implementation(libs.litert) {
        // Google Play's model delivery library fetches models through the Play Store and brings
        // WorkManager, Room, a wake lock and boot receivers with it. The model ships inside the app, and
        // the classic interpreter used here never reaches that code.
        exclude(group = "com.google.android.play", module = "ai-delivery")
    }
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Firebase SDKs always on classpath; controller no-ops when google-services.json is absent.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.crashlytics)
    // Firebase Analytics is deliberately omitted: it would auto-inject AD_ID permission and break the zero-analytics privacy posture.
    // Google Play's Payments policy requires Play-distributed apps to sell digital goods through
    // Play Billing, so the client (and the BILLING permission its manifest merges in) rides the
    // `play` flavor only; the github flavor keeps its external donation links.
    "playImplementation"(libs.billing)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    // An in-process HTTP server (and certificates for its HTTPS side) to hold the HTTP client to
    // the contract's transport rules; never on the app's classpath.
    testImplementation(libs.okhttp.mockwebserver3)
    testImplementation(libs.okhttp.tls)
    // Validates api/fixtures and api/sample against api/schema; never on the app's classpath.
    testImplementation(libs.json.schema.validator)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    // The same in-process server, run on the device so the client is checked against Android's own
    // HttpURLConnection rather than the JDK's.
    androidTestImplementation(libs.okhttp.mockwebserver3)
    androidTestUtil(libs.androidx.test.orchestrator)
    constraints {
        // Firebase brings okio 3.4.0, older than the in-process test server needs (OkHttp 5 uses okio
        // 3.16's Socket), and an instrumented test runs on the okio the app ships: a test APK cannot carry
        // its own copy of a library the app has. Debug builds, the ones instrumented, take the okio OkHttp
        // asks for; release builds keep Firebase's.
        add("debugImplementation", libs.okio)
        // LiteRT asks for Guava 33.5.0, which has GHSA-xxph-c9ww-hj94: its collections can be made to
        // allocate gigabytes while Java-deserializing. Nothing here deserializes Java objects and R8 drops
        // Guava from both release builds, but the licences lists, which the vulnerability scans read, name
        // the version on the classpath, so the classpath takes the fixed release.
        implementation(libs.guava)
    }
}

ktlint {
    android.set(true)
    verbose.set(true)
}

detekt {
    config.setFrom(files("detekt.yml"))
    buildUponDefaultConfig = true
    allRules = false
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "1g"
    val configuredMaxParallelForks =
        providers
            .gradleProperty("trivia.testMaxParallelForks")
            .orNull
            ?.toIntOrNull()
            ?.coerceAtLeast(1)
    maxParallelForks =
        configuredMaxParallelForks ?: (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    // An OOM in a test worker must kill the worker loudly, not wedge the
    // JVM mid-instrumentation and hang the build until a CI timeout.
    jvmArgs("-XX:+ExitOnOutOfMemoryError")
}

tasks.configureEach {
    if (name.startsWith("lintAnalyze")) {
        // With both variants linted in one run, lint's analysis of one has read the other's generated
        // sources (KSP's output, and the components Hilt writes) while they were still being rewritten, and
        // the half-written or missing file crashed lint. Analysis waits for any code generation in the same
        // run instead.
        mustRunAfter(tasks.matching { it.name.startsWith("ksp") || it.name.startsWith("hiltJavaCompile") })
    }
}

// ── Open source licences ────────────────────────────────────────────────────────────────────────────────
// Each flavor's licences screen lists the libraries that flavor's release build ships, read from the POMs of
// its own release runtime classpath (Play Billing is in the play build only). The lists are committed as
// src/<flavor>/assets/licenses/licenses.json and written by generateLicenseManifests when the dependencies
// change; checkLicenseManifests, which scripts/ci_local.sh runs, fails while a committed list no longer
// matches its classpath. No ordinary build writes into src/.

val licenseFlavors = listOf("github", "play")

fun licenseManifestFile(flavor: String): File = file("src/$flavor/assets/licenses/licenses.json")

// The facts a POM states about its project; parentId points at the POM it inherits from.
data class PomFacts(
    val name: String?,
    val url: String?,
    val licenses: List<Map<String, String?>>,
    val parentId: String?,
)

fun pomFactsOf(pom: File): PomFacts {
    val factory =
        javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            // A POM never needs a DTD, and refusing one rules out external entities altogether.
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
    val root = factory.newDocumentBuilder().parse(pom).documentElement

    fun org.w3c.dom.Element.child(tag: String): org.w3c.dom.Element? =
        (0 until childNodes.length).map(childNodes::item).filterIsInstance<org.w3c.dom.Element>().firstOrNull { it.tagName == tag }

    fun org.w3c.dom.Element.text(tag: String): String? = child(tag)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    val licenses =
        root
            .child("licenses")
            ?.let { list ->
                (0 until list.childNodes.length)
                    .map(list.childNodes::item)
                    .filterIsInstance<org.w3c.dom.Element>()
                    .filter { it.tagName == "license" }
                    .map { mapOf("name" to it.text("name"), "url" to it.text("url")) }
            }.orEmpty()
    val parentId = root.child("parent")?.let { "${it.text("groupId")}:${it.text("artifactId")}:${it.text("version")}" }
    return PomFacts(root.text("name"), root.text("url"), licenses, parentId)
}

// Licences for libraries whose POM states none, in itself or in a parent, each checked against the project
// by hand, by "group:artifact". None is needed today; LicenseManifestsTest fails on a library without one.
val knownLicenseOverrides: Map<String, List<Map<String, String?>>> = emptyMap()

fun licenseManifestOf(flavor: String): String {
    val components =
        configurations
            .getByName("${flavor}ReleaseRuntimeClasspath")
            .incoming
            .resolutionResult
            .allComponents
            .filter { component -> component.variants.none { isPlatform(it.attributes) } }
            .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            .distinctBy { it.displayName }
    val poms = mutableMapOf<String, PomFacts?>()

    fun factsOf(id: String): PomFacts? =
        poms.getOrPut(id) {
            val pom = configurations.detachedConfiguration(dependencies.create("$id@pom")).apply { isTransitive = false }
            pom.resolve().singleOrNull()?.let(::pomFactsOf)
        }

    // A POM without licences inherits its parent's, as Maven does: zxing's core, for one, names its licence
    // only in zxing-parent.
    fun licensesOf(id: String): List<Map<String, String?>> =
        generateSequence(factsOf(id)) { facts -> facts.parentId?.let(::factsOf) }
            .take(maxParentDepth)
            .map { it.licenses }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

    val libraries =
        components
            .sortedBy { "${it.group}:${it.module}" }
            .map { id ->
                val facts = factsOf(id.displayName)
                val key = "${id.group}:${id.module}"
                mapOf(
                    "group" to id.group,
                    "artifact" to id.module,
                    "version" to id.version,
                    "name" to (facts?.name ?: key),
                    "url" to facts?.url,
                    "licenses" to licensesOf(id.displayName).ifEmpty { knownLicenseOverrides[key].orEmpty() },
                )
            }
    return renderJson(mapOf("generatedBy" to "generateLicenseManifests", "flavor" to flavor, "libraries" to libraries))
}

// How far up a chain of parent POMs a licence is looked for; real chains are two or three long.
val maxParentDepth = 8

// A platform (a BOM) only aligns versions; it ships no code.
fun isPlatform(attributes: AttributeContainer): Boolean {
    val category = attributes.keySet().firstOrNull { it.name == Category.CATEGORY_ATTRIBUTE.name } ?: return false
    return attributes.getAttribute(category).toString() in setOf(Category.REGULAR_PLATFORM, Category.ENFORCED_PLATFORM)
}

licenseFlavors.forEach { flavor ->
    tasks.register("generate${flavor.replaceFirstChar(Char::titlecase)}LicenseManifest") {
        group = "licences"
        description = "Writes src/$flavor/assets/licenses/licenses.json from the $flavor release runtime classpath."
        notCompatibleWithConfigurationCache("Resolves the dependencies' POMs while it runs.")
        doLast {
            val manifest = licenseManifestFile(flavor)
            manifest.parentFile.mkdirs()
            manifest.writeText(licenseManifestOf(flavor))
        }
    }
}

tasks.register("generateLicenseManifests") {
    group = "licences"
    description = "Writes every flavor's licences list from its release runtime classpath."
    dependsOn(licenseFlavors.map { "generate${it.replaceFirstChar(Char::titlecase)}LicenseManifest" })
}

tasks.register("checkLicenseManifests") {
    group = "verification"
    description = "Fails when a committed licences list no longer matches its flavor's release runtime classpath."
    notCompatibleWithConfigurationCache("Resolves the dependencies' POMs while it runs.")
    doLast {
        val stale =
            licenseFlavors.filter { flavor ->
                licenseManifestFile(flavor).let {
                    !it.isFile ||
                        it.readText() != licenseManifestOf(flavor)
                }
            }
        if (stale.isNotEmpty()) {
            throw GradleException(
                "The licences list of ${stale.joinToString()} no longer matches the dependencies: run " +
                    "./gradlew :app:generateLicenseManifests and commit the result.",
            )
        }
    }
}

fun renderJson(value: Any?): String = StringBuilder().also { renderJsonTo(it, value, 0) }.append('\n').toString()

fun renderJsonTo(
    sb: StringBuilder,
    value: Any?,
    indent: Int,
) {
    when (value) {
        null -> sb.append("null")
        is String -> appendJsonString(sb, value)
        is Map<*, *> ->
            renderJsonContainer(sb, value.entries.toList(), indent, '{', '}') { entry ->
                appendJsonString(sb, entry.key.toString())
                sb.append(": ")
                renderJsonTo(sb, entry.value, indent + 1)
            }
        is Iterable<*> -> renderJsonContainer(sb, value.toList(), indent, '[', ']') { renderJsonTo(sb, it, indent + 1) }
        else -> appendJsonString(sb, value.toString())
    }
}

fun <T> renderJsonContainer(
    sb: StringBuilder,
    items: List<T>,
    indent: Int,
    open: Char,
    close: Char,
    renderItem: (T) -> Unit,
) {
    if (items.isEmpty()) {
        sb.append(open).append(close)
        return
    }
    sb.append(open).append('\n')
    items.forEachIndexed { index, item ->
        repeat(indent + 1) { sb.append("  ") }
        renderItem(item)
        if (index < items.size - 1) sb.append(',')
        sb.append('\n')
    }
    repeat(indent) { sb.append("  ") }
    sb.append(close)
}

fun appendJsonString(
    sb: StringBuilder,
    s: String,
) {
    sb.append('"')
    for (c in s) {
        when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
    }
    sb.append('"')
}
