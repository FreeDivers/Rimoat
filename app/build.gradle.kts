import java.util.Properties
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("io.github.takahirom.roborazzi")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.reader(Charsets.UTF_8).use { keystoreProperties.load(it) }
}
// An absent file (F-Droid) or the empty local placeholder leaves release unsigned.
// Reject partially filled credentials without printing any of their values.
val hasReleaseSigning = keystoreProperties.isNotEmpty()
if (hasReleaseSigning) {
    val missingKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
        .filter { keystoreProperties.getProperty(it).isNullOrBlank() }
    check(missingKeys.isEmpty()) {
        "Incomplete keystore.properties; missing fields: ${missingKeys.joinToString()}. " +
            "Fill all four fields, or leave the file empty for an unsigned APK."
    }
}

android {
    namespace = "org.qinyan.rimoat"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "org.qinyan.rimoat"
        minSdk = 24
        targetSdk = 35
        versionCode = 5
        versionName = "2.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val requestedAbis = providers.gradleProperty("abiFilters")
            .map { value -> value.split(',').map(String::trim).filter(String::isNotEmpty) }
            .orElse(listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))
            .get()
        ndk { abiFilters += requestedAbis }
    }

    buildFeatures {
        compose = true
    }
    // All supported languages must remain available when the app is fully offline.
    bundle {
        language {
            enableSplit = false
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            if (hasReleaseSigning) {
                create("release") {
                    storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                    storePassword = keystoreProperties.getProperty("storePassword")
                    keyAlias = keystoreProperties.getProperty("keyAlias")
                    keyPassword = keystoreProperties.getProperty("keyPassword")
                    enableV1Signing = true
                    enableV2Signing = true
                }
            }
        }
    }

    buildTypes {
        debug {
            isPseudoLocalesEnabled = true
        }
        release {
            if (keystorePropertiesFile.exists()) {
                if (hasReleaseSigning) {
                    signingConfig = signingConfigs.getByName("release")
                }
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // Locally installable release-equivalent build, compatible with existing debug installs.
        create("optimized") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    testBuildType = providers.gradleProperty("testBuildType").orElse("debug").get()

    sourceSets {
        // Exported schemas are attached only to debug assets for unit tests, never to release or optimized APKs.
        getByName("debug").assets.srcDir(project(":core-data").file("schemas"))
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Keep local screenshot tests within one JVM on development machines.
            it.maxParallelForks = 1
            it.maxHeapSize = "1536m"
        }
    }
}

// Integration tests exercise internal fixtures across modules. Production compilation remains isolated.
val libraryBuildDirs = rootProject.subprojects.filter { it != project }.map { it.layout.buildDirectory.get().asFile }
tasks.withType<KotlinCompile>().configureEach {
    if (name.endsWith("UnitTestKotlin")) {
        val builds = libraryBuildDirs
        friendPaths.from(libraries.filter { file -> builds.any { file.startsWith(it) } })
    }
}

roborazzi {
    outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
}

dependencies {
    implementation(project(":core-data"))
    implementation(project(":core-i18n"))
    implementation(project(":core-ir"))
    implementation(project(":core-model"))
    implementation(project(":core-ui"))
    implementation(project(":feature-control"))
    implementation(project(":feature-home"))
    implementation(project(":feature-learning"))
    implementation(project(":feature-pairing"))
    implementation(project(":feature-widget"))
    implementation("io.insert-koin:koin-core:4.1.1")

    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    testImplementation("androidx.glance:glance-appwidget:1.2.0")
    testImplementation("androidx.glance:glance-material3:1.2.0")
    val roomVersion = "2.8.5"
    testImplementation("androidx.work:work-runtime-ktx:2.11.2")
    testImplementation("androidx.room:room-runtime:$roomVersion")
    testImplementation("androidx.room:room-ktx:$roomVersion")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    val lifecycleVersion = "2.11.1"
    val nav3Version = "1.2.2"
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-viewmodel-navigation3:$lifecycleVersion")
    implementation("androidx.navigation3:navigation3-runtime:$nav3Version")
    implementation("androidx.navigation3:navigation3-ui:$nav3Version")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("com.github.mik3y:usb-serial-for-android:3.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("androidx.room:room-testing:$roomVersion")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.79.0")
    testRuntimeOnly("org.sejda.imageio:webp-imageio:0.1.6")
}
