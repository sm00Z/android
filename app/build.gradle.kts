// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// Build configuration after dm32-web-cps-flasher's android/ (MIT, see NOTICE).
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The pages are the editor's own, copied from the cps folder beside this one on every build: only the ones this
// version uses, with sm00Z's firmware. The website isn't in the app.
val editor = file(providers.gradleProperty("editor").getOrElse("${rootDir.parentFile}/cps"))
val siteAssets = tasks.register<Sync>("siteAssets") {
    doFirst {
        check(File(editor, "phone/index.html").isFile) { "The cps folder isn't at $editor, or it isn't on a branch with the app's pages" }
    }
    into(layout.buildDirectory.dir("siteAssets"))
    from(editor) {
        include("phone/**", "*/phone/**", "codeplug/index.html", "*/codeplug/index.html", "*/flash/index.html", "rescue/app/**", "rescue/test/sim.js", "static/**", "data/*.json", "flash/index.html", "firmware/dm32/**", "firmware/LICENSES/**")
        exclude("en/**", "static/img/guides/**", "static/img/flags/**")
        into("site")
    }
    // the licenses and credits, which More shows (phone/licenses.html)
    from(rootDir) {
        include("LICENSE", "NOTICE", "LICENSES/**")
        into("site/licenses")
    }
    // where the website's pages would send reports and questions: nowhere, from the app
    doLast {
        val site = layout.buildDirectory.file("siteAssets/site/data/site.json").get().asFile
        @Suppress("UNCHECKED_CAST")
        val json = JsonSlurper().parse(site) as MutableMap<String, Any?>
        json["reports"] = mapOf("sentry_dsn" to "", "api" to "")
        json["community"] = ""
        json["repo"] = ""
        site.writeText(JsonOutput.toJson(json))
    }
}

// The same version and build number as sm00Z CPS (sm00z/cps data/build.json, sm00z/set_build.py)
@Suppress("UNCHECKED_CAST")
val numbers = JsonSlurper().parse(File(editor, "data/build.json")) as Map<String, Any?>
val version = numbers["version"] as String
val testBuild = (numbers["build"] as Number?)?.toInt() ?: 0

// The signing key is outside the project: ~/.config/sm00z/android/signing.properties (README.md)
val signing = Properties().apply {
    val f = File(System.getProperty("user.home"), ".config/sm00z/android/signing.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

android {
    namespace = "app.sm00z.cps"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.sm00z.scanner"	// never changes after the launch: Android tells apps apart by it. Another sm00Z version has its own
        minSdk = 29
        targetSdk = 36
        // 3.7 build 8 is 3070008, and the release 3.7 comes after its builds: 3070099
        versionCode = version.split(".").map { it.toInt() }.let { it[0] * 1000000 + it[1] * 10000 + (it.getOrNull(2) ?: 0) * 100 } + (if (testBuild > 0) testBuild else 99)
        versionName = if (testBuild > 0) "$version build $testBuild" else version
        buildConfigField("String", "NUMBER", "\"$version\"")
        buildConfigField("boolean", "TEST", "${testBuild > 0}")
        // Where the app looks for its updates (Updates.kt): the same file as sm00Z CPS (sm00z/cps electron/package.json "updates").
        // Empty: it doesn't look
        buildConfigField("String", "UPDATES", "\"https://scanner.sm00z.org/updates.json\"")
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("siteAssets"))

    signingConfigs {
        if (signing.containsKey("storeFile")) create("sm00z") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("sm00z")	// null: an unsigned file, which no phone installs
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // no list of the libraries, encrypted for Google, in the APK
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

tasks.named("preBuild") { dependsOn(siteAssets) }

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.github.mik3y:usb-serial-for-android:3.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")	// Android's own is empty outside a phone
}
