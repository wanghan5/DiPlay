import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Source validation builds never bundle the private runtime identity, even on developer machines.
// Only an explicit standalone build may bundle the runtime identity.
val sourceOnlyBuild = providers.gradleProperty("diplaySourceOnly").map { it.toBooleanStrict() }.getOrElse(true)
val requestedUpdateChannel = providers.gradleProperty("diplayUpdateChannel").orNull
    ?: providers.environmentVariable("DIPLAY_UPDATE_CHANNEL").orNull

/** Upstream release > Camry revision > channel > prerelease sequence. */
data class CamryVersion(val name: String, val channel: String, val code: Int) {
    companion object {
        private const val RADIX = 100L
        private const val MAX_ANDROID_CODE = 2_100_000_000L
        private val pattern = Regex(
            """(0|[1-9]\d*)\.(0|[1-9]\d?)\.(0|[1-9]\d?)-camry-v([1-9]\d?)(?:-(alpha|beta)\.([1-9]\d?))?""",
        )

        fun parse(name: String): CamryVersion {
            val match = requireNotNull(pattern.matchEntire(name)) {
                "Expected x.y.z-camry-vN with optional -alpha.K or -beta.K (N and K from 1 to 99), got $name"
            }
            val (major, minor, patch, revision, stage, sequence) = match.destructured
            val upstream = (major.toInt() * RADIX + minor.toInt()) * RADIX + patch.toInt()
            val build = upstream * RADIX + revision.toInt()
            val channel = stage.ifEmpty { "stable" }
            val rank = when (channel) {
                "alpha" -> 0
                "beta" -> 5
                "stable" -> 9
                else -> error("Unknown release channel: $channel")
            }
            val code = (build * 10 + rank) * RADIX + sequence.ifEmpty { "0" }.toInt()
            require(code in 1..MAX_ANDROID_CODE) { "Android versionCode out of range for $name" }
            return CamryVersion(name, channel, code.toInt())
        }
    }
}

val releaseVersion = CamryVersion.parse(
    providers.gradleProperty("diplayVersionName").orElse(providers.environmentVariable("DIPLAY_VERSION_NAME"))
        .orNull?.trim()?.takeIf { it.isNotEmpty() } ?: providers.gradleProperty("diplayBaseVersion").get(),
)
require(requestedUpdateChannel == null || requestedUpdateChannel == releaseVersion.channel) {
    "diplayUpdateChannel=$requestedUpdateChannel does not match ${releaseVersion.name}"
}

fun updateChannelFor(buildType: String): String =
    requestedUpdateChannel ?: if (buildType == "debug") "beta" else releaseVersion.channel

// Keep runtime authentication files outside Git.
// DIPLAY_AUTH_ASSETS_DIR can explicitly select a different runtime identity directory.
val localAuthenticationAssets = providers.environmentVariable("DIPLAY_AUTH_ASSETS_DIR")
    .getOrElse(rootProject.file(".private/runtime-assets").absolutePath)
    .let { file(it).canonicalFile }

android {
    namespace = "com.shilapi.xcertplay"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.gtmc.app.fengyunyx.b819"
        minSdk = 23
        targetSdk = 37
        versionCode = releaseVersion.code
        versionName = releaseVersion.name
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }


    // PQC attribute tables are never used (MFi needs ECDSA/ECDH only) and cost ~1.2 MB.
    packaging {
        resources {
            excludes += "org/bouncycastle/pqc/**"
        }
    }


    if (!sourceOnlyBuild) sourceSets.getByName("main").assets.directories.add(localAuthenticationAssets.absolutePath)

    signingConfigs {
        create("release") {
            val props = Properties()
            val signingFile = rootProject.file(".signing/signing.properties")
            if (signingFile.isFile) signingFile.inputStream().use { props.load(it) }
            storeFile = rootProject.file(props.getProperty("storeFile") ?: System.getenv("ANDROID_KEYSTORE_PATH") ?: ".signing/repack.keystore")
            storePassword = props.getProperty("storePassword") ?: System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = props.getProperty("keyAlias") ?: System.getenv("ANDROID_KEY_ALIAS")
            keyPassword = props.getProperty("keyPassword") ?: System.getenv("ANDROID_KEY_PASSWORD")
        }
    }
    buildTypes {
        debug {
            manifestPlaceholders["updateChannel"] = updateChannelFor("debug")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            manifestPlaceholders["updateChannel"] = updateChannelFor("release")
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(platform(libs.androidx.compose.bom))
    implementation(project(":common"))
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.app.projected)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// Only the two expected files from the selected runtime identity directory are allowed.
val credentialAssets = files(android.sourceSets.flatMap { source ->
    source.assets.directories.map { directory ->
        fileTree(directory) {
            include("**/offline-mfi/**", "**/*.pk8", "**/*.p7b", "**/*.key",
                "**/*.pem", "**/*.p12", "**/*.pfx", "**/*.jks", "**/*.keystore")
        }
    }
})
val rejectBundledCredentials by tasks.registering {
    group = "verification"
    description = "Reject unexpected credential files in APK assets."
    val filesToCheck = credentialAssets
    val sourceOnly = sourceOnlyBuild
    val allowed = localAuthenticationAssets.let { dir ->
        listOf("identity.pk8", "certificate.p7b").map { dir.resolve("offline-mfi/$it").canonicalFile }.toSet()
    }
    inputs.files(filesToCheck)
    inputs.property("sourceOnlyBuild", sourceOnly)
    doLast {
        check(sourceOnly || allowed.all { it.isFile && it.length() > 0 }) {
            "CarPlay authentication assets are missing or empty. Provision .private/runtime-assets/offline-mfi " +
                "or set DIPLAY_AUTH_ASSETS_DIR."
        }
        val unexpected = filesToCheck.files.filter { sourceOnly || it.canonicalFile !in allowed }
        check(unexpected.isEmpty()) { "Unexpected credential files in APK assets" }
    }
}
tasks.named("preBuild") { dependsOn(rejectBundledCredentials) }

// Retain the standalone task as a compatible alias with an explicit identity check.
val verifyStandaloneAuthentication by tasks.registering {
    group = "verification"
    description = "Require the selected runtime authentication files for a standalone car-test APK."
    val directory = localAuthenticationAssets
    val sourceOnly = sourceOnlyBuild
    doLast {
        check(!sourceOnly) { "Standalone builds cannot use -PdiplaySourceOnly=true" }
        check(listOf("identity.pk8", "certificate.p7b").all {
            directory.resolve("offline-mfi/$it").let { file -> file.isFile && file.length() > 0 }
        }) { "Standalone CarPlay authentication files are missing or empty" }
    }
}
tasks.named("preBuild") { mustRunAfter(verifyStandaloneAuthentication) }
tasks.register("assembleStandaloneDebug") {
    group = "build"
    description = "Build a standalone car-test APK with explicitly provisioned authentication."
    dependsOn(verifyStandaloneAuthentication, "assembleDebug")
}

tasks.register("printVersion") {
    group = "help"
    description = "Print the resolved versionName and derived versionCode."
    val name = releaseVersion.name
    val code = releaseVersion.code
    doLast {
        println("versionName=$name versionCode=$code")
    }
}

val releaseMergedManifest = layout.buildDirectory.file(
    "intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml",
)
val adapterReleaseBuildConfig = project(":pioneer-adapter").layout.buildDirectory.file(
    "generated/source/buildConfig/release/com/shilapi/xcertplay/pioneer/BuildConfig.java",
)
abstract class VerifyReleaseDiagnosticsDisabled : DefaultTask() {
    @get:InputFile
    abstract val releaseManifest: RegularFileProperty

    @get:InputFile
    abstract val adapterBuildConfig: RegularFileProperty

    @TaskAction
    fun verify() {
        val manifest = releaseManifest.get().asFile.readText()
        fun requireComponentDisabled(name: String) {
            val index = manifest.indexOf("android:name=\"$name\"")
            check(index >= 0) { "Release manifest is missing $name" }
            val component = manifest.substring(index, minOf(manifest.length, index + 400))
            check(component.contains("android:enabled=\"false\"")) {
                "$name must be disabled in release"
            }
        }
        requireComponentDisabled("com.shilapi.xcertplay.pioneer.PioneerDebugService")
        requireComponentDisabled("com.shilapi.xcertplay.pioneer.PioneerDebugActivity")
        requireComponentDisabled("com.shilapi.xcertplay.pioneer.PioneerUpdateProvider")
        val buildConfig = adapterBuildConfig.get().asFile.readText()
        check(buildConfig.contains("DEBUG_DIAGNOSTICS = false")) {
            "Pioneer diagnostics must be disabled in release"
        }
    }
}

val verifyReleaseDiagnosticsDisabled by tasks.registering(VerifyReleaseDiagnosticsDisabled::class) {
    group = "verification"
    description = "Require release builds to disable all local debugging entry points."
    dependsOn("processReleaseManifest", ":pioneer-adapter:generateReleaseBuildConfig")
    releaseManifest.set(releaseMergedManifest)
    adapterBuildConfig.set(adapterReleaseBuildConfig)
}
tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn(verifyReleaseDiagnosticsDisabled)
}
