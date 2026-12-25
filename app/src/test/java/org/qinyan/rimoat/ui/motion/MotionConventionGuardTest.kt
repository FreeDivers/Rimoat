package org.qinyan.rimoat.ui.motion

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionConventionGuardTest {

    @Test
    fun uiSourcesUseMotionPrimitivesInsteadOfBareDialogsPopupsOrProgress() {
        val violations = mutableListOf<String>()

        sourceRoots().asSequence().flatMap { it.walkTopDown() }
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relative = file.invariantSeparatorsPath.substringAfter("/rimoat/")
                val raw = file.readText()
                violations += scanMotionViolations(relative, raw)
            }

        assertTrue(
            "Found motion convention violations:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun uiSourcesAvoidDeprecatedSearchBarLegacyAliasesAndSub48dpTargets() {
        val violations = mutableListOf<String>()

        sourceRoots().asSequence().flatMap { it.walkTopDown() }
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relative = file.invariantSeparatorsPath.substringAfter("/rimoat/")
                val raw = file.readText()
                violations += scanUiConventionViolations(relative, raw)
            }

        assertTrue(
            "Found UI convention violations:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun centralPopupAndDialogHostsSilenceWindowClickSounds() {
        val project = projectRoot()
        val motionDialog = File(project, "core-ui/src/main/java/org/qinyan/rimoat/ui/motion/MotionDialog.kt")
        val appMotion = File(project, "core-ui/src/main/java/org/qinyan/rimoat/ui/motion/AppMotion.kt")
        val dropdown = File(project, "core-ui/src/main/java/org/qinyan/rimoat/ui/components/ExpressiveDropdownMenu.kt")

        val violations = mutableListOf<String>()
        violations += scanHostClickSoundSilencing(
            relative = "ui/motion/MotionDialog.kt",
            raw = motionDialog.readText(),
            requiredHosts = listOf("MotionAlertDialog", "MotionBasicAlertDialog", "MotionFullScreenDialog")
        )
        violations += scanHostClickSoundSilencing(
            relative = "ui/motion/AppMotion.kt",
            raw = appMotion.readText(),
            requiredHosts = listOf("MotionPopup")
        )
        violations += scanHostClickSoundSilencing(
            relative = "ui/components/ExpressiveDropdownMenu.kt",
            raw = dropdown.readText(),
            requiredHosts = listOf("ExpressiveDropdownMenuPopup")
        )

        assertTrue(
            "Found click-sound silencing violations:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun scannerCatchesLongParameterListsBoxClickableIconButtonBareDialogAndMissingMuting() {
        val paddingArgs = (1..25).joinToString(",\n") { "    param$it = \"value_${it}_padding_payload\"" }

        val dialogSource = """
            @Composable
            fun Sample() {
                MotionAlertDialog(
                    $paddingArgs,
                    animateSize = true,
                    stableWindowHeight = Dp.Unspecified,
                    confirmButton = {}
                )
                Dialog(onDismissRequest = {}) {
                    Text("Bare dialog")
                }
            }
        """.trimIndent()
        val motionHits = scanMotionViolations("ui/screens/Sample.kt", dialogSource)
        assertTrue(motionHits.any { it.contains("animateSize = true") })
        assertTrue(motionHits.any { it.contains("stableWindowHeight = Dp.Unspecified") })
        assertTrue(motionHits.any { it.contains("bare Dialog(") })

        val uiSource = """
            @Composable
            fun Sample() {
                Button(
                    $paddingArgs,
                    modifier = Modifier.heightIn(min = 40.dp),
                    onClick = {}
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    $paddingArgs,
                    modifier = Modifier.size(36.dp),
                    onClick = {}
                ) {}
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clickable { }
                ) {}
                Button(
                    onClick = {},
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                SearchBar(
                    $paddingArgs,
                    expanded = false,
                    onExpandedChange = {}
                ) {}
                // Dialog(onDismissRequest = {}) {}
                Text("heightIn(min = 20.dp) AlertDialog(")
            }
        """.trimIndent()
        val uiHits = scanUiConventionViolations("ui/screens/Sample.kt", uiSource)
        assertEquals(4, uiHits.size)
        assertTrue(uiHits.any { it.contains("Button") && it.contains("40.dp") })
        assertTrue(uiHits.any { it.contains("IconButton") && it.contains("36.dp") })
        assertTrue(uiHits.any { it.contains("Box") && it.contains("40.dp") })
        assertTrue(uiHits.any { it.contains("deprecated SearchBar") })

        val unmutedHost = """
            @Composable
            fun MotionPopup(value: Any?, content: @Composable (Any) -> Unit) {
                Popup(onDismissRequest = {}) {
                    content(Unit)
                }
            }
        """.trimIndent()
        val hostHits = scanHostClickSoundSilencing("ui/motion/AppMotion.kt", unmutedHost, listOf("MotionPopup"))
        assertTrue(hostHits.any { it.contains("SilenceWindowClickSounds") })
        assertTrue(hostHits.any { it.contains("SoundEffectOnInteraction") })

        val unmutedSheet = """
            @Composable
            fun Sheet() {
                ModalBottomSheet(onDismissRequest = {}) {
                    Text("No muting")
                }
            }
        """.trimIndent()
        val sheetHits = scanMotionViolations("ui/components/Sheet.kt", unmutedSheet)
        assertTrue(sheetHits.any { it.contains("SilenceWindowClickSounds") })
        assertTrue(sheetHits.any { it.contains("SoundEffectOnInteraction") })
    }

    private fun scanMotionViolations(relative: String, raw: String): List<String> {
        val violations = mutableListOf<String>()
        val rawLines = raw.lines()
        val masked = maskCommentsAndStrings(raw)
        val maskedLines = masked.lines()
        val isMotionDialogFile = relative.endsWith("ui/motion/MotionDialog.kt")
        val isAppMotionFile = relative.endsWith("ui/motion/AppMotion.kt")
        val isDropdownFile = relative.endsWith("ui/components/ExpressiveDropdownMenu.kt")

        val dialogCalls = findCalls(masked, setOf("AlertDialog", "BasicAlertDialog", "Dialog"))
        dialogCalls.forEach { call ->
            if (isMotionDialogFile || isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) {
                return@forEach
            }
            val lineNumber = lineNumberAt(masked, call.nameStart)
            when (call.name) {
                "AlertDialog" -> violations += "$relative:$lineNumber uses bare AlertDialog( instead of MotionAlertDialog"
                "BasicAlertDialog" -> violations += "$relative:$lineNumber uses bare BasicAlertDialog( instead of MotionBasicAlertDialog"
                "Dialog" -> violations += "$relative:$lineNumber uses bare Dialog( instead of MotionAlertDialog, MotionBasicAlertDialog, or MotionFullScreenDialog"
            }
        }

        findCalls(masked, setOf("Popup")).forEach { call ->
            if (isAppMotionFile || isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) {
                return@forEach
            }
            val lineNumber = lineNumberAt(masked, call.nameStart)
            violations += "$relative:$lineNumber uses bare Popup( instead of MotionPopup or ExpressiveDropdownMenu"
        }

        findCalls(masked, setOf("DropdownMenuPopup", "DropdownMenu")).forEach { call ->
            if (isDropdownFile || isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) {
                return@forEach
            }
            val lineNumber = lineNumberAt(masked, call.nameStart)
            violations += "$relative:$lineNumber uses bare ${call.name}( instead of ExpressiveDropdownMenu or ExpressiveDropdownMenuPopup"
        }

        if (!isMotionDialogFile) {
            findCalls(masked, setOf("MotionAlertDialog", "MotionBasicAlertDialog")).forEach { call ->
                if (isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) {
                    return@forEach
                }
                val args = splitTopLevelArgs(masked.substring(call.openParen + 1, call.closeParen))
                val lineNumber = lineNumberAt(masked, call.nameStart)
                if (args.any { ANIMATE_SIZE_TRUE_REGEX.containsMatchIn(stripNestedLambdas(it)) }) {
                    violations += "$relative:$lineNumber enables outer animateSize = true on dialog instead of inner ExpandSection / InlineNotice / StateSwap"
                }
                if (args.any { STABLE_HEIGHT_UNSPECIFIED_REGEX.containsMatchIn(stripNestedLambdas(it)) }) {
                    violations += "$relative:$lineNumber disables dialog window stabilization via stableWindowHeight = Dp.Unspecified"
                }
            }
        }

        findCalls(masked, setOf("ModalBottomSheet")).forEach { call ->
            if (isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) {
                return@forEach
            }
            val lambdaBody = extractTrailingLambda(masked, call.closeParen) ?: return@forEach
            val lineNumber = lineNumberAt(masked, call.nameStart)
            if (!SILENCE_WINDOW_CLICK_REGEX.containsMatchIn(lambdaBody)) {
                violations += "$relative:$lineNumber ModalBottomSheet missing SilenceWindowClickSounds() inside sheet window"
            }
            if (!SOUND_EFFECT_DISABLED_REGEX.containsMatchIn(lambdaBody)) {
                violations += "$relative:$lineNumber ModalBottomSheet missing SoundEffectOnInteraction(enabled = false) inside sheet window"
            }
        }

        BARE_IF_PROGRESS_REGEX.findAll(masked).forEach { match ->
            val lineIndex = lineNumberAt(masked, match.range.first) - 1
            val matchLines = match.value.count { it == '\n' }
            val targetRaw = rawLines.subList(lineIndex, (lineIndex + matchLines + 1).coerceAtMost(rawLines.size))
            if (targetRaw.any { it.contains(ALLOW_MARKER) }) return@forEach
            if (!isInsideMotionWrapper(maskedLines, lineIndex)) {
                violations += "$relative:${lineIndex + 1} uses bare if (...) LinearWavyProgressIndicator( instead of ExpandSection or StateSwap/StateFade"
            }
        }

        return violations
    }

    private fun scanUiConventionViolations(relative: String, raw: String): List<String> {
        val violations = mutableListOf<String>()
        val rawLines = raw.lines()
        val masked = maskCommentsAndStrings(raw)

        findCalls(masked, setOf("SingleChoiceListItem")).forEach { call ->
            if (isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) return@forEach
            val lineNumber = lineNumberAt(masked, call.nameStart)
            violations += "$relative:$lineNumber uses removed alias SingleChoiceListItem( instead of ExpressiveSingleChoiceRow"
        }

        findCalls(masked, setOf("SearchBar")).forEach { call ->
            if (isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) return@forEach
            val args = splitTopLevelArgs(masked.substring(call.openParen + 1, call.closeParen))
            if (args.any { EXPANDED_ARG_REGEX.containsMatchIn(it) }) {
                val lineNumber = lineNumberAt(masked, call.nameStart)
                violations += "$relative:$lineNumber uses deprecated SearchBar(expanded = ...) instead of SearchBarDefaults.InputField with SearchBarState"
            }
        }

        findCalls(masked, BUTTON_NAMES + CLICKABLE_CONTAINER_NAMES).forEach { call ->
            if (isDeclaration(masked, call.nameStart) || isAllowed(rawLines, masked, call.nameStart)) return@forEach
            val args = splitTopLevelArgs(masked.substring(call.openParen + 1, call.closeParen))
            val hasOnClick = args.any { ON_CLICK_ARG_REGEX.containsMatchIn(it) }
            val modifierArgs = args.filter { MODIFIER_ARG_REGEX.containsMatchIn(it) }
            val lineNumber = lineNumberAt(masked, call.nameStart)

            modifierArgs.forEach { modArg ->
                val flatMod = stripNestedLambdas(modArg)
                if (call.name in CLICKABLE_CONTAINER_NAMES &&
                    !hasOnClick &&
                    !CLICKABLE_MODIFIER_REGEX.containsMatchIn(flatMod)
                ) {
                    return@forEach
                }
                findSub48DpConstraints(flatMod).forEach { (constraint, dp) ->
                    violations += "$relative:$lineNumber sets ${call.name} $constraint (${dp}.dp) below 48.dp touch target"
                }
            }
        }

        return violations
    }

    private fun scanHostClickSoundSilencing(
        relative: String,
        raw: String,
        requiredHosts: List<String>
    ): List<String> {
        val violations = mutableListOf<String>()
        val masked = maskCommentsAndStrings(raw)
        requiredHosts.forEach { hostName ->
            val fnRegex = Regex("""\bfun\s+(?:<[^>]+>\s+)?$hostName\s*\(""")
            val match = fnRegex.find(masked)
            if (match == null) {
                violations += "$relative is missing required host composable $hostName"
                return@forEach
            }
            val openParen = masked.indexOf('(', match.range.first)
            val closeParen = findBalanced(masked, openParen, '(', ')')
            val openBrace = if (closeParen >= 0) masked.indexOf('{', closeParen + 1) else -1
            val closeBrace = if (openBrace >= 0) findBalanced(masked, openBrace, '{', '}') else -1
            if (closeBrace < 0) {
                violations += "$relative could not parse body of host composable $hostName"
                return@forEach
            }
            val body = masked.substring(openBrace, closeBrace + 1)
            if (!SILENCE_WINDOW_CLICK_REGEX.containsMatchIn(body)) {
                violations += "$relative:$hostName must call SilenceWindowClickSounds() inside its window content"
            }
            if (!SOUND_EFFECT_DISABLED_REGEX.containsMatchIn(body)) {
                violations += "$relative:$hostName must wrap window content with SoundEffectOnInteraction(enabled = false)"
            }
        }
        return violations
    }

    private fun findSub48DpConstraints(flatModifierExpr: String): List<Pair<String, String>> {
        val hits = mutableListOf<Pair<String, String>>()
        SUB48_SINGLE_ARG_REGEX.findAll(flatModifierExpr).forEach { match ->
            val fn = match.groupValues[1]
            val valueText = match.groupValues[2]
            val value = valueText.toDoubleOrNull() ?: return@forEach
            if (value < 48.0) {
                hits += "$fn(...)" to valueText
            }
        }
        findCalls(flatModifierExpr, setOf("size", "requiredSize", "defaultMinSize")).forEach { call ->
            val args = splitTopLevelArgs(flatModifierExpr.substring(call.openParen + 1, call.closeParen))
            args.forEach { arg ->
                val dpMatch = NAMED_OR_POSITIONAL_DP_REGEX.find(arg) ?: return@forEach
                val valueText = dpMatch.groupValues[1]
                val value = valueText.toDoubleOrNull() ?: return@forEach
                if (value < 48.0) {
                    val label = if (arg.contains('=')) {
                        "${call.name}(${arg.substringBefore('=').trim()})"
                    } else {
                        "${call.name}(...)"
                    }
                    hits += label to valueText
                }
            }
        }
        return hits
    }

    private data class CallSite(
        val name: String,
        val nameStart: Int,
        val openParen: Int,
        val closeParen: Int
    )

    private fun findCalls(masked: String, names: Set<String>): List<CallSite> {
        val pattern = Regex("""(?<![A-Za-z0-9_])(${names.joinToString("|") { Regex.escape(it) }})\s*\(""")
        val calls = mutableListOf<CallSite>()
        pattern.findAll(masked).forEach { match ->
            val openParen = match.range.last
            val closeParen = findBalanced(masked, openParen, '(', ')')
            if (closeParen >= 0) {
                calls += CallSite(
                    name = match.groupValues[1],
                    nameStart = match.range.first,
                    openParen = openParen,
                    closeParen = closeParen
                )
            }
        }
        return calls
    }

    private fun isDeclaration(masked: String, nameStart: Int): Boolean {
        val prefix = masked.substring((nameStart - 32).coerceAtLeast(0), nameStart)
        return Regex("""\b(?:fun|class|interface|object)\s+(?:<[^>]+>\s+)?$""").containsMatchIn(prefix)
    }

    private fun isAllowed(rawLines: List<String>, masked: String, offset: Int): Boolean {
        val lineIndex = lineNumberAt(masked, offset) - 1
        return rawLines.getOrNull(lineIndex)?.contains(ALLOW_MARKER) == true
    }

    private fun extractTrailingLambda(masked: String, closeParen: Int): String? {
        var i = closeParen + 1
        while (i < masked.length && masked[i].isWhitespace()) i++
        if (i >= masked.length || masked[i] != '{') return null
        val closeBrace = findBalanced(masked, i, '{', '}')
        return if (closeBrace >= 0) masked.substring(i, closeBrace + 1) else null
    }

    private fun findBalanced(text: String, openIndex: Int, openCh: Char, closeCh: Char): Int {
        var depth = 0
        for (i in openIndex until text.length) {
            when (text[i]) {
                openCh -> depth++
                closeCh -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun splitTopLevelArgs(argsText: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        var parens = 0
        var braces = 0
        var brackets = 0
        for (i in argsText.indices) {
            when (argsText[i]) {
                '(' -> parens++
                ')' -> parens--
                '{' -> braces++
                '}' -> braces--
                '[' -> brackets++
                ']' -> brackets--
                ',' -> if (parens == 0 && braces == 0 && brackets == 0) {
                    val part = argsText.substring(start, i).trim()
                    if (part.isNotEmpty()) parts += part
                    start = i + 1
                }
            }
        }
        val tail = argsText.substring(start).trim()
        if (tail.isNotEmpty()) parts += tail
        return parts
    }

    private fun stripNestedLambdas(expr: String): String {
        val out = StringBuilder(expr.length)
        var i = 0
        while (i < expr.length) {
            if (expr[i] == '{') {
                val close = findBalanced(expr, i, '{', '}')
                if (close < 0) break
                out.append("{}")
                i = close + 1
            } else {
                out.append(expr[i])
                i++
            }
        }
        return out.toString()
    }

    private fun maskCommentsAndStrings(source: String): String {
        val chars = source.toCharArray()
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                c == '/' && next == '/' -> {
                    while (i < n && source[i] != '\n') {
                        chars[i] = ' '
                        i++
                    }
                }
                c == '/' && next == '*' -> {
                    chars[i] = ' '
                    chars[i + 1] = ' '
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        if (source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                            chars[i] = ' '
                            chars[i + 1] = ' '
                            i += 2
                            depth++
                        } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            chars[i] = ' '
                            chars[i + 1] = ' '
                            i += 2
                            depth--
                        } else {
                            if (source[i] != '\n') chars[i] = ' '
                            i++
                        }
                    }
                }
                i + 2 < n && source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    chars[i] = ' '
                    chars[i + 1] = ' '
                    chars[i + 2] = ' '
                    i += 3
                    while (i < n) {
                        if (i + 2 < n && source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"') {
                            chars[i] = ' '
                            chars[i + 1] = ' '
                            chars[i + 2] = ' '
                            i += 3
                            break
                        }
                        if (source[i] != '\n') chars[i] = ' '
                        i++
                    }
                }
                c == '"' -> {
                    chars[i] = ' '
                    i++
                    while (i < n && source[i] != '"') {
                        if (source[i] == '\\' && i + 1 < n) {
                            if (source[i] != '\n') chars[i] = ' '
                            if (source[i + 1] != '\n') chars[i + 1] = ' '
                            i += 2
                        } else {
                            if (source[i] != '\n') chars[i] = ' '
                            i++
                        }
                    }
                    if (i < n) {
                        chars[i] = ' '
                        i++
                    }
                }
                c == '\'' -> {
                    chars[i] = ' '
                    i++
                    while (i < n && source[i] != '\'') {
                        if (source[i] == '\\' && i + 1 < n) {
                            if (source[i] != '\n') chars[i] = ' '
                            if (source[i + 1] != '\n') chars[i + 1] = ' '
                            i += 2
                        } else {
                            if (source[i] != '\n') chars[i] = ' '
                            i++
                        }
                    }
                    if (i < n) {
                        chars[i] = ' '
                        i++
                    }
                }
                else -> i++
            }
        }
        return String(chars)
    }

    private fun lineNumberAt(text: String, offset: Int): Int {
        var line = 1
        for (i in 0 until offset.coerceAtMost(text.length)) {
            if (text[i] == '\n') line++
        }
        return line
    }

    private fun projectRoot(): File =
        listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }

    private fun sourceRoots(): List<File> {
        val project = projectRoot()
        return project.listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile }
            .flatMap { module ->
                listOf("ui", "widget").map { File(module, "src/main/java/org/qinyan/rimoat/$it") }
            }.filter { it.isDirectory }.also { check(it.isNotEmpty()) }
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

        val BUTTON_NAMES = setOf(
            "Button",
            "FilledTonalButton",
            "TextButton",
            "OutlinedButton",
            "ToggleButton",
            "IconButton",
            "FilledIconButton",
            "FilledTonalIconButton",
            "OutlinedIconButton",
            "IconToggleButton",
            "FilledIconToggleButton",
            "FilledTonalIconToggleButton",
            "OutlinedIconToggleButton",
            "FloatingActionButton",
            "SmallFloatingActionButton"
        )
        val CLICKABLE_CONTAINER_NAMES = setOf("Box", "Surface", "Card", "ElevatedCard", "Row", "Column")

        val ANIMATE_SIZE_TRUE_REGEX = Regex("""^\s*animateSize\s*=\s*true\b""")
        val STABLE_HEIGHT_UNSPECIFIED_REGEX = Regex("""^\s*stableWindowHeight\s*=\s*Dp\.Unspecified\b""")
        val EXPANDED_ARG_REGEX = Regex("""^\s*expanded\s*=""")
        val ON_CLICK_ARG_REGEX = Regex("""^\s*onClick\s*=""")
        val MODIFIER_ARG_REGEX = Regex("""^\s*(?:modifier\s*=|Modifier\b)""")
        val CLICKABLE_MODIFIER_REGEX = Regex("""\.(?:clickable|combinedClickable|toggleable|selectable)\s*(?:\(|\{)""")
        val BARE_IF_PROGRESS_REGEX = Regex("""\bif\s*\([^)]*\)\s*(?:\{\s*)?LinearWavyProgressIndicator\s*\(""")
        val SILENCE_WINDOW_CLICK_REGEX = Regex("""\bSilenceWindowClickSounds\s*\(\s*\)""")
        val SOUND_EFFECT_DISABLED_REGEX = Regex("""\bSoundEffectOnInteraction\s*\(\s*enabled\s*=\s*false\b""")
        val SUB48_SINGLE_ARG_REGEX = Regex(
            """\.(heightIn|requiredHeightIn|height|requiredHeight)\s*\(\s*(?:min\s*=\s*)?(\d+(?:\.\d+)?)\s*\.dp\s*(?:,|\))"""
        )
        val NAMED_OR_POSITIONAL_DP_REGEX = Regex("""^\s*(?:(?:width|height|minWidth|minHeight)\s*=\s*)?(\d+(?:\.\d+)?)\s*\.dp\s*$""")
    }
}
