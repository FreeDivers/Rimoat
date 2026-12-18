package org.qinyan.rimoat.ui.motion

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionConventionGuardTest {

    @Test
    fun uiSourcesUseMotionPrimitivesInsteadOfBareDialogsPopupsOrProgress() {
        val violations = mutableListOf<String>()
        val bareAlertDialog = Regex("""\bAlertDialog\s*\(""")
        val bareBasicAlertDialog = Regex("""\bBasicAlertDialog\s*\(""")
        val barePopup = Regex("""\bPopup\s*\(""")
        val bareIfProgress = Regex("""\bif\s*\([^)]*\)\s*(?:\{\s*)?LinearWavyProgressIndicator\s*\(""")
        val disabledStableDialogWindow = Regex("""\bstableWindowHeight\s*=\s*Dp\.Unspecified\b""")
        val dialogAnimateSizeEnabled = Regex(
            """\bMotion(?:Basic)?AlertDialog\s*\((?:(?!\bMotion(?:Basic)?AlertDialog\s*\().){0,500}?\banimateSize\s*=\s*true\b""",
            RegexOption.DOT_MATCHES_ALL
        )

        sourceRoots().asSequence().flatMap { it.walkTopDown() }
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relative = file.invariantSeparatorsPath.substringAfter("/rimoat/ui/")
                val rawLines = file.readLines()
                val strippedLines = stripBlockComments(rawLines)

                strippedLines.forEachIndexed { index, codeLine ->
                    val rawLine = rawLines[index]
                    if (rawLine.contains(ALLOW_MARKER)) return@forEachIndexed
                    val lineNumber = index + 1

                    if (relative != "motion/MotionDialog.kt") {
                        if (bareAlertDialog.containsMatchIn(codeLine)) {
                            violations += "$relative:$lineNumber uses bare AlertDialog( instead of MotionAlertDialog"
                        }
                        if (bareBasicAlertDialog.containsMatchIn(codeLine)) {
                            violations += "$relative:$lineNumber uses bare BasicAlertDialog( instead of MotionBasicAlertDialog"
                        }
                        if (disabledStableDialogWindow.containsMatchIn(codeLine)) {
                            violations += "$relative:$lineNumber disables dialog window stabilization via stableWindowHeight = Dp.Unspecified"
                        }
                    }

                    if (relative != "motion/AppMotion.kt" && barePopup.containsMatchIn(codeLine)) {
                        violations += "$relative:$lineNumber uses bare Popup( instead of MotionPopup or ExpressiveDropdownMenu"
                    }
                }

                val joined = strippedLines.joinToString("\n")
                if (relative != "motion/MotionDialog.kt") {
                    dialogAnimateSizeEnabled.findAll(joined).forEach { match ->
                        val lineIndex = joined.substring(0, match.range.first).count { it == '\n' }
                        if (!rawLines[lineIndex].contains(ALLOW_MARKER)) {
                            violations += "$relative:${lineIndex + 1} enables outer animateSize = true on dialog instead of inner ExpandSection / InlineNotice / StateSwap"
                        }
                    }
                }
                bareIfProgress.findAll(joined).forEach { match ->
                    val lineIndex = joined.substring(0, match.range.first).count { it == '\n' }
                    val rawLine = rawLines[lineIndex]
                    val matchLines = match.value.count { it == '\n' }
                    val targetRaw = rawLines.subList(lineIndex, (lineIndex + matchLines + 1).coerceAtMost(rawLines.size))
                    if (targetRaw.any { it.contains(ALLOW_MARKER) }) return@forEach
                    if (!isInsideMotionWrapper(strippedLines, lineIndex)) {
                        violations += "$relative:${lineIndex + 1} uses bare if (...) LinearWavyProgressIndicator( instead of ExpandSection or StateSwap/StateFade"
                    }
                }
            }

        assertTrue(
            "Found motion convention violations:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun uiSourcesAvoidDeprecatedSearchBarLegacyAliasesAndSub48dpButtons() {
        val roots = sourceRoots()
        val violations = mutableListOf<String>()
        val deprecatedSearchBar = Regex("""\bSearchBar\s*\([^)]*\bexpanded\s*=""", RegexOption.DOT_MATCHES_ALL)
        val legacySingleChoiceAlias = Regex("""\bSingleChoiceListItem\s*\(""")
        val sub48ButtonHeight = Regex(
            """\b(?:Button|FilledTonalButton|TextButton|OutlinedButton|ToggleButton)\s*\((?:(?!\b(?:Button|FilledTonalButton|TextButton|OutlinedButton|ToggleButton)\s*\().){0,400}?heightIn\s*\(\s*min\s*=\s*(\d+)\.dp\s*\)""",
            RegexOption.DOT_MATCHES_ALL
        )

        roots.forEach { dir ->
            dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .sortedBy { it.path }
                .forEach { file ->
                    val relative = file.relativeTo(dir.parentFile).invariantSeparatorsPath
                    val rawLines = file.readLines()
                    val strippedLines = stripBlockComments(rawLines)
                    strippedLines.forEachIndexed { index, codeLine ->
                        if (rawLines[index].contains(ALLOW_MARKER)) return@forEachIndexed
                        if (legacySingleChoiceAlias.containsMatchIn(codeLine)) {
                            violations += "$relative:${index + 1} uses removed alias SingleChoiceListItem( instead of ExpressiveSingleChoiceRow"
                        }
                    }
                    val joined = strippedLines.joinToString("\n")
                    deprecatedSearchBar.findAll(joined).forEach { match ->
                        val lineIndex = joined.substring(0, match.range.first).count { it == '\n' }
                        if (!rawLines[lineIndex].contains(ALLOW_MARKER)) {
                            violations += "$relative:${lineIndex + 1} uses deprecated SearchBar(expanded = ...) instead of SearchBarDefaults.InputField with SearchBarState"
                        }
                    }
                    sub48ButtonHeight.findAll(joined).forEach { match ->
                        val minDp = match.groupValues[1].toIntOrNull() ?: return@forEach
                        if (minDp < 48) {
                            val lineIndex = joined.substring(0, match.range.first).count { it == '\n' }
                            if (!rawLines[lineIndex].contains(ALLOW_MARKER)) {
                                violations += "$relative:${lineIndex + 1} sets button heightIn(min = ${minDp}.dp) below 48.dp touch target"
                            }
                        }
                    }
                }
        }

        assertTrue(
            "Found UI convention violations:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    private fun sourceRoots(): List<File> {
        val project = listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }
        return project.listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile }
            .flatMap { module ->
                listOf("ui", "widget").map { File(module, "src/main/java/org/qinyan/rimoat/$it") }
            }.filter { it.isDirectory }.also { check(it.isNotEmpty()) }
    }

    private fun stripBlockComments(lines: List<String>): List<String> {
        var inBlockComment = false
        return lines.map { line ->
            val out = StringBuilder()
            var i = 0
            while (i < line.length) {
                if (inBlockComment) {
                    if (i + 1 < line.length && line[i] == '*' && line[i + 1] == '/') {
                        inBlockComment = false
                        i += 2
                    } else {
                        i++
                    }
                } else {
                    if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '*') {
                        inBlockComment = true
                        i += 2
                    } else if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '/') {
                        break
                    } else {
                        out.append(line[i])
                        i++
                    }
                }
            }
            out.toString()
        }
    }

    private fun isInsideMotionWrapper(lines: List<String>, targetLine: Int): Boolean {
        val wrapperCall = Regex("""\b(ExpandSection|StateSwap|StateFade|AnimatedVisibility)\s*\(""")
        var braceBalance = 0
        for (i in targetLine downTo 0) {
            val line = lines[i]
            for (ch in line.reversed()) {
                when (ch) {
                    '}' -> braceBalance++
                    '{' -> {
                        braceBalance--
                        if (braceBalance < 0) {
                            val header = (maxOf(0, i - 4)..i).joinToString(" ") { lines[it] }
                            if (wrapperCall.containsMatchIn(header)) return true
                            braceBalance = 0
                        }
                    }
                }
            }
        }
        return false
    }

    private companion object {
        const val ALLOW_MARKER = "motion-guard:allow"
    }
}
