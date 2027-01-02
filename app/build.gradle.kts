import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.reader(Charsets.UTF_8).use { keystoreProperties.load(it) }
}
// An absent file (local or CI unsigned release builds) or the empty placeholder leaves release unsigned.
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

    defaultConfig {
        applicationId = "org.qinyan.rimoat"
        minSdk = 24
        targetSdk = 35
        versionCode = 10
        versionName = "2.4.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
                    enableV3Signing = true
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

    lint {
        // RemoteQuickTileService routes API 34+ to startActivityAndCollapse(PendingIntent)
        // and keeps startActivityAndCollapse(Intent) solely in the API 24-33 else branch.
        warning += "StartActivityAndCollapseDeprecated"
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
    implementation(libs.koin.core)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    testImplementation(libs.androidx.glance.appwidget)
    testImplementation(libs.androidx.glance.material3)
    testImplementation(libs.androidx.work.runtime.ktx)
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.androidx.room.ktx)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(testFixtures(project(":core-i18n")))
    testImplementation(testFixtures(project(":core-ir")))
    testImplementation(testFixtures(project(":core-data")))
    testImplementation(testFixtures(project(":core-ui")))
    testImplementation(testFixtures(project(":feature-widget")))
    testImplementation(libs.usb.serial.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(composeBom)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testRuntimeOnly(libs.webp.imageio)
}
