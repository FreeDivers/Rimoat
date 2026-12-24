package org.qinyan.rimoat

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleBoundaryTest {
    @Test
    fun librariesDependOnlyOnLowerCoreLayers() {
        val root = projectRoot()
        val modules = root.listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile }
        val libraries = modules.filter { it.name != "app" }
        assertTrue(libraries.map { it.name }.containsAll(CORE_LAYERS))
        assertTrue(libraries.any { it.name.startsWith("feature-") })
        val violations = libraries.flatMap { module ->
            val allowed = CORE_LAYERS.takeWhile { it != module.name }.toSet()
            findProjectBoundaryViolations(
                moduleName = module.name,
                allowedTargets = allowed,
                script = File(module, "build.gradle.kts").readText()
            )
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }

    @Test
    fun coreModulesAllowOnlyApprovedExternalDependencies() {
        val root = projectRoot()
        val violations = CORE_LAYERS.flatMap { moduleName ->
            val script = File(root, "$moduleName/build.gradle.kts").readText()
            findCoreExternalViolations(moduleName, script)
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }

    @Test
    fun boundaryChecksStripCommentsPreserveStringsAndRejectUnapprovedDependencies() {
        val commentedScript = """
            // implementation(project(":feature-home"))
            /*
             * implementation(libs.androidx.compose.ui)
             * /* nested comment implementation(project(":app")) */
             */
            repositories {
                maven("https://jitpack.io")
            }
            dependencies {
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                // api("androidx.compose.ui:ui:1.7.0")
                testImplementation(libs.junit)
            }
        """.trimIndent()
        val stripped = stripKotlinComments(commentedScript)
        assertTrue("URL strings must stay intact", stripped.contains("\"https://jitpack.io\""))
        assertTrue(
            "Commented project dependencies must be ignored",
            findProjectBoundaryViolations("core-model", emptySet(), commentedScript).isEmpty()
        )
        assertTrue(
            "Commented external dependencies must be ignored",
            findCoreExternalViolations("core-model", commentedScript).isEmpty()
        )

        val badCoreModelScript = """
            plugins {
                alias(libs.plugins.android.library)
                alias(libs.plugins.kotlin.compose)
            }
            dependencies {
                val composeBom = platform(libs.androidx.compose.bom)
                implementation(composeBom)
                implementation(libs.androidx.core.ktx)
                implementation("com.squareup.okhttp3:okhttp:4.12.0")
                ksp(libs.androidx.room.compiler)
                testImplementation(libs.junit)
            }
        """.trimIndent()
        val badViolations = findCoreExternalViolations("core-model", badCoreModelScript)
        assertTrue(badViolations.any { it.contains("kotlin.compose") })
        assertTrue(badViolations.any { it.contains("platform(libs.androidx.compose.bom)") })
        assertTrue(badViolations.any { it.contains("libs.androidx.core.ktx") })
        assertTrue(badViolations.any { it.contains("okhttp") })
        assertTrue(badViolations.any { it.contains("libs.androidx.room.compiler") })

        val badLayerScript = """
            dependencies {
                implementation(project(":core-data"))
                testImplementation(testFixtures(project(":feature-home")))
            }
        """.trimIndent()
        val layerViolations = findProjectBoundaryViolations("core-ir", setOf("core-model", "core-i18n"), badLayerScript)
        assertTrue(layerViolations.any { it.contains("core-data") })
        assertTrue(layerViolations.any { it.contains("feature-home") })
    }

    private fun projectRoot(): File =
        listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }

    private fun findProjectBoundaryViolations(
        moduleName: String,
        allowedTargets: Set<String>,
        script: String
    ): List<String> {
        val code = stripKotlinComments(script)
        return PROJECT_DEPENDENCY_REGEX.findAll(code).mapNotNull { match ->
            val target = match.groupValues[1].removePrefix(":")
            if (target !in allowedTargets) "$moduleName cannot depend on $target" else null
        }.toList()
    }

    private fun findCoreExternalViolations(moduleName: String, script: String): List<String> {
        val allowlist = CORE_EXTERNAL_ALLOWLIST.getValue(moduleName)
        val code = stripKotlinComments(script)
        val violations = mutableListOf<String>()

        if (moduleName in NON_UI_CORE_MODULES) {
            if (COMPOSE_PLUGIN_REGEX.containsMatchIn(code)) {
                violations += "$moduleName must not apply kotlin.compose plugin"
            }
            if (COMPOSE_FEATURE_REGEX.containsMatchIn(code)) {
                violations += "$moduleName must not enable Compose build feature"
            }
        }

        val depsBlock = extractTopLevelBlock(code, "dependencies")
            ?: return violations + "$moduleName is missing a dependencies block"
        val aliases = parseLocalAliases(depsBlock)
        for (declaration in parseDependencyDeclarations(depsBlock)) {
            if (declaration.isTestOrDebugOnly) continue
            val resolved = resolveAlias(declaration.expression, aliases)
            if (PROJECT_DEPENDENCY_REGEX.containsMatchIn(resolved)) continue
            if (resolved !in allowlist) {
                violations += "$moduleName has unapproved external dependency (${declaration.configuration}): $resolved"
            }
        }
        return violations
    }

    private fun parseLocalAliases(block: String): Map<String, String> {
        val aliases = mutableMapOf<String, String>()
        LOCAL_VAL_REGEX.findAll(block).forEach { match ->
            aliases[match.groupValues[1]] = normalizeExpression(match.groupValues[2])
        }
        return aliases
    }

    private fun resolveAlias(expression: String, aliases: Map<String, String>): String {
        val normalized = normalizeExpression(expression)
        return aliases[normalized] ?: normalized
    }

    private fun normalizeExpression(expression: String): String =
        expression.trim().replace(Regex("""\s+"""), " ")

    private fun parseDependencyDeclarations(block: String): List<DependencyDeclaration> {
        val declarations = mutableListOf<DependencyDeclaration>()
        var i = 0
        while (i < block.length) {
            val ch = block[i]
            if (ch == '"' || ch == '\'') {
                i = skipStringOrChar(block, i)
                continue
            }
            if (ch.isLetter() || ch == '_') {
                val start = i
                while (i < block.length && (block[i].isLetterOrDigit() || block[i] == '_')) i++
                val name = block.substring(start, i)
                var j = i
                while (j < block.length && block[j].isWhitespace()) j++
                if (j < block.length && block[j] == '(' && name != "val" && name != "var" && name != "platform") {
                    val close = findMatchingParen(block, j)
                    if (close > j) {
                        val prevToken = previousWord(block, start)
                        if (prevToken != "val" && prevToken != "var" && prevToken != "fun" && prevToken != ".") {
                            if (DEPENDENCY_CONFIG_REGEX.matches(name)) {
                                declarations += DependencyDeclaration(
                                    configuration = name,
                                    expression = block.substring(j + 1, close)
                                )
                            }
                            i = close + 1
                            continue
                        }
                    }
                }
                continue
            }
            i++
        }
        return declarations
    }

    private fun previousWord(text: String, index: Int): String {
        var end = index - 1
        while (end >= 0 && text[end].isWhitespace()) end--
        if (end < 0) return ""
        if (text[end] == '.') return "."
        val start = end
        var cursor = start
        while (cursor >= 0 && (text[cursor].isLetterOrDigit() || text[cursor] == '_')) cursor--
        return text.substring(cursor + 1, end + 1)
    }

    private fun extractTopLevelBlock(code: String, keyword: String): String? {
        val pattern = Regex("""\b$keyword\s*\{""")
        var index = 0
        while (index < code.length) {
            val match = pattern.find(code, index) ?: return null
            if (braceDepthAt(code, match.range.first) == 0) {
                val openBrace = match.range.last
                val closeBrace = findMatchingBrace(code, openBrace)
                return if (closeBrace > openBrace) code.substring(openBrace + 1, closeBrace) else null
            }
            index = match.range.last + 1
        }
        return null
    }

    private fun braceDepthAt(code: String, target: Int): Int {
        var depth = 0
        var i = 0
        while (i < target) {
            when (code[i]) {
                '"', '\'' -> i = skipStringOrChar(code, i)
                '{' -> {
                    depth++
                    i++
                }
                '}' -> {
                    depth--
                    i++
                }
                else -> i++
            }
        }
        return depth
    }

    private fun findMatchingBrace(text: String, openIndex: Int): Int =
        findMatchingDelimiter(text, openIndex, '{', '}')

    private fun findMatchingParen(text: String, openIndex: Int): Int =
        findMatchingDelimiter(text, openIndex, '(', ')')

    private fun findMatchingDelimiter(text: String, openIndex: Int, open: Char, close: Char): Int {
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            when (text[i]) {
                '"', '\'' -> i = skipStringOrChar(text, i)
                open -> {
                    depth++
                    i++
                }
                close -> {
                    depth--
                    if (depth == 0) return i
                    i++
                }
                else -> i++
            }
        }
        return -1
    }

    private fun skipStringOrChar(text: String, start: Int): Int {
        if (text.startsWith("\"\"\"", start)) {
            val end = text.indexOf("\"\"\"", start + 3)
            return if (end >= 0) end + 3 else text.length
        }
        val quote = text[start]
        var i = start + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                quote -> return i + 1
                else -> i++
            }
        }
        return text.length
    }

    private fun stripKotlinComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var blockDepth = 0
        while (i < source.length) {
            if (blockDepth > 0) {
                when {
                    source.startsWith("/*", i) -> {
                        blockDepth++
                        i += 2
                    }
                    source.startsWith("*/", i) -> {
                        blockDepth--
                        i += 2
                    }
                    source[i] == '\n' -> {
                        out.append('\n')
                        i++
                    }
                    else -> i++
                }
                continue
            }
            when {
                source.startsWith("//", i) -> {
                    while (i < source.length && source[i] != '\n') i++
                }
                source.startsWith("/*", i) -> {
                    blockDepth = 1
                    i += 2
                }
                source[i] == '"' || source[i] == '\'' -> {
                    val next = skipStringOrChar(source, i)
                    out.append(source, i, next)
                    i = next
                }
                else -> {
                    out.append(source[i])
                    i++
                }
            }
        }
        return out.toString()
    }

    private data class DependencyDeclaration(
        val configuration: String,
        val expression: String
    ) {
        val isTestOrDebugOnly: Boolean
            get() = configuration.startsWith("test") ||
                configuration.startsWith("androidTest") ||
                configuration.startsWith("debug")
    }

    private companion object {
        val CORE_LAYERS = listOf("core-model", "core-i18n", "core-ir", "core-data", "core-ui")
        val NON_UI_CORE_MODULES = setOf("core-model", "core-ir", "core-data")
        val PROJECT_DEPENDENCY_REGEX = Regex("""project\(\s*"([^"]+)"\s*\)""")
        val COMPOSE_PLUGIN_REGEX = Regex("""\bkotlin\.compose\b""")
        val COMPOSE_FEATURE_REGEX = Regex("""\bcompose\s*=\s*true\b""")
        val LOCAL_VAL_REGEX = Regex("""\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*([^\r\n]+)""")
        val DEPENDENCY_CONFIG_REGEX = Regex(
            """^(?:testFixtures|test|androidTest|debug|release)?(?:[Ii]mplementation|[Aa]pi|[Cc]ompileOnly|[Rr]untimeOnly)|^(?:ksp|kapt|annotationProcessor)$"""
        )
        val CORE_EXTERNAL_ALLOWLIST: Map<String, Set<String>> = mapOf(
            "core-model" to setOf(
                "libs.kotlinx.coroutines.core",
                "libs.kotlinx.serialization.json"
            ),
            "core-i18n" to setOf(
                "platform(libs.androidx.compose.bom)",
                "libs.androidx.compose.ui",
                "libs.androidx.lifecycle.runtime.compose",
                "libs.androidx.appcompat",
                "libs.androidx.core.ktx",
                "libs.kotlinx.coroutines.android",
                "libs.kotlinx.serialization.json"
            ),
            "core-ir" to setOf(
                "libs.androidx.core.ktx",
                "libs.usb.serial.android",
                "libs.kotlinx.coroutines.android",
                "libs.kotlinx.serialization.json"
            ),
            "core-data" to setOf(
                "libs.androidx.core.ktx",
                "libs.androidx.room.runtime",
                "libs.androidx.room.ktx",
                "libs.androidx.room.compiler",
                "libs.kotlinx.coroutines.android",
                "libs.kotlinx.serialization.json"
            ),
            "core-ui" to setOf(
                "platform(libs.androidx.compose.bom)",
                "libs.androidx.compose.ui",
                "libs.androidx.compose.material3",
                "libs.androidx.compose.material.icons.extended",
                "libs.androidx.compose.ui.tooling.preview",
                "libs.androidx.activity.compose",
                "libs.androidx.lifecycle.runtime.compose",
                "libs.androidx.lifecycle.viewmodel.compose",
                "libs.androidx.navigation3.runtime",
                "libs.androidx.core.ktx",
                "libs.kotlinx.coroutines.android",
                "libs.kotlinx.serialization.json"
            )
        )
    }
}
