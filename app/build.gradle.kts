plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("kotlin-parcelize")
    alias(libs.plugins.ksp)
    alias(libs.plugins.baselineprofile)
    alias(libs.plugins.detekt)
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

fun secret(name: String): String {
    System.getenv(name)
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.let { return it }

    val dotenv = rootProject.file(".env")
    if (dotenv.exists()) {
        dotenv.readLines()
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .map {
                val k = it.substringBefore("=").trim()
                val v = it.substringAfter("=").trim().trim('"', '\'')
                k to v
            }
            .firstOrNull { it.first == name }
            ?.second
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
    }

    error("Missing secret $name (env or .env)")
}

fun optionalProp(name: String): String? =
    (findProperty(name) as String?)
        ?.trim()
        ?.takeIf { it.isNotBlank() }

fun readDefaultVersionName(): String {
    val versionName = rootProject.file("version.txt").readText().trim()
    val parts = versionName.split(".")
    require(parts.size == 3 && parts.all { it.toIntOrNull() != null }) {
        "version.txt must contain MAJOR.MINOR.PATCH, got '$versionName'"
    }
    return versionName
}

fun versionCodeFor(versionName: String): Int {
    val (major, minor, patch) = versionName.split(".").map { it.toInt() }
    return major * 10000 + minor * 100 + patch
}

fun optionalSecret(name: String): String? {
    System.getenv(name)
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.let { return it }

    val dotenv = rootProject.file(".env")
    if (dotenv.exists()) {
        dotenv.readLines()
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .map {
                val k = it.substringBefore("=").trim()
                val v = it.substringAfter("=").trim().trim('"', '\'')
                k to v
            }
            .firstOrNull { it.first == name }
            ?.second
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
    }

    return null
}

val defaultVersionName = readDefaultVersionName()
val defaultVersionCode = versionCodeFor(defaultVersionName)

android {
    namespace = "com.mobilemail"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "app.turtleold.mobilemail"
        minSdk = 31
        targetSdk = 37
        versionCode = optionalProp("VERSION_CODE")?.toIntOrNull() ?: defaultVersionCode
        versionName = optionalProp("VERSION_NAME") ?: defaultVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
        buildConfigField("String", "MOBILE_PUSH_PROXY_URL", "\"${optionalSecret("MOBILE_PUSH_PROXY_URL") ?: ""}\"")
        buildConfigField("String", "NTFY_TOPIC_PATTERN", "\"${optionalSecret("NTFY_TOPIC_PATTERN") ?: ""}\"")
        buildConfigField("String", "OAUTH_CLIENT_ID", "\"${secret("OAUTH_CLIENT_ID")}\"")
        buildConfigField("String", "UPDATE_CHECK_REPO", "\"turtleold/mobilemail\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets {
        getByName("androidTest").assets.directories.add("$projectDir/schemas")
    }

    lint {
        // Workaround for Compose lint crashes in CI:
        // these detectors can throw NPE in Kotlin UAST for some AGP/Kotlin combos.
        disable += setOf(
            "MutableCollectionMutableState",
            "AutoboxingStateCreation"
        )
    }

    signingConfigs {
        val keystorePassword = optionalSecret("KEYSTORE_PASSWORD")
        val keyAlias = optionalSecret("KEY_ALIAS")
        val keyPassword = optionalSecret("KEY_PASSWORD")
        if (keystorePassword != null && keyAlias != null && keyPassword != null) {
            create("release") {
                storeFile = file("../.keystore/release.jks")
                storePassword = keystorePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }

        getByName("debug") {
        }

        create("internal") {
            initWith(getByName("debug"))
            versionNameSuffix = "-internal"
        }
    }


    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

baselineProfile {
    warnings {
        maxAgpVersion = false
    }
}

detekt {
    config.setFrom(rootProject.files("detekt.yml"))
    buildUponDefaultConfig = true
    allRules = false
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    jvmTarget = "17"
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.window.size)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.okhttp)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jsoup)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.paging.runtime.ktx)
    implementation(libs.androidx.paging.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.sqlite)
    implementation(libs.sqlcipher.android)
    ksp(libs.androidx.room.compiler)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging.ktx)
    implementation(libs.androidx.profileinstaller)

    baselineProfile(project(":baseline-profile"))

    testImplementation(libs.json)
    testImplementation(libs.junit4)
    testImplementation("org.mockito:mockito-core:5.14.2")
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
