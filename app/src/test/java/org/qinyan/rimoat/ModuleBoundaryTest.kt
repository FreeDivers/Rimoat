package org.qinyan.rimoat

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleBoundaryTest {
    @Test fun librariesDependOnlyOnLowerCoreLayers() {
        val root = listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }
        val layers = listOf("core-model", "core-i18n", "core-ir", "core-data", "core-ui")
        val modules = root.listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile }
        val dependency = Regex("""project\(\s*":([^"]+)"\s*\)""")
        val libraries = modules.filter { it.name != "app" }
        assertTrue(libraries.map { it.name }.containsAll(layers))
        assertTrue(libraries.any { it.name.startsWith("feature-") })
        for (module in libraries) {
            val allowed = layers.takeWhile { it != module.name }
            val script = File(module, "build.gradle.kts").readText()
            for (match in dependency.findAll(script)) {
                val target = match.groupValues[1]
                assertTrue("${module.name} cannot depend on $target", target in allowed)
            }
        }
    }
}
