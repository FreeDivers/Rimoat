pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.mik3y") } }
    }
}
rootProject.name = "Rimoat"
include(
    ":app",
    ":core-data",
    ":core-i18n",
    ":core-ir",
    ":core-model",
    ":core-ui",
    ":feature-control",
    ":feature-home",
    ":feature-learning",
    ":feature-pairing",
    ":feature-widget",
)
