plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("androidx.room")
}

android {
    namespace = "org.qinyan.rimoat.data"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 24 }
    testFixtures { enable = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        // Exported Room schemas are attached only to debug assets for unit tests.
        getByName("debug").assets.srcDir(file("schemas"))
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

room { schemaDirectory("$projectDir/schemas") }

tasks.matching { it.name == "mergeDebugAssets" || it.name == "packageDebugAssets" }.configureEach {
    mustRunAfter("kspDebugKotlin")
}

dependencies {
    implementation(project(":core-model"))
    implementation(project(":core-i18n"))
    implementation(project(":core-ir"))
    implementation("androidx.core:core-ktx:1.16.0")
    val roomVersion = "2.8.5"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testFixturesImplementation(project(":core-model"))

    testImplementation(testFixtures(project(":core-i18n")))
    testImplementation(testFixtures(project(":core-ir")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("androidx.room:room-testing:$roomVersion")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
