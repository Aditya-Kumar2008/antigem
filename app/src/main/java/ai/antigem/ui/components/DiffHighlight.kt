package ai.antigem.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle

/**
 * Colours for a file edit's diff in a tool card: added lines green, removed lines red, hunk headers ("@@ … @@") in
 * the accent colour, everything else as plain text.
 */
internal class DiffColors(
    val addedText: Color,
    val addedBg: Color,
    val removedText: Color,
    val removedBg: Color,
    val hunk: Color
)

/**
 * True when [text] reads as a unified diff, as the agents' edit cards carry it: a hunk header ("@@ -1,2 +1,3 @@"),
 * or a new file whose every line is "+…". Plain file contents or a result message ("Edited x.kt") are not.
 */
internal fun looksLikeUnifiedDiff(text: String): Boolean {
    if (text.isBlank()) return false
    var added = 0
    var other = 0
    for (line in text.lineSequence()) {
        if (line.startsWith("@@ ") && line.indexOf("@@", 3) > 0) return true
        if (line.isEmpty()) continue
        if (line.startsWith("+")) added++ else other++
    }
    if (added > 0 && other == 0) return true
    // a diff without hunk headers (Antigravity's): every line marked "+", "-" or " ", some of them changes
    var changed = 0
    for (line in text.lineSequence()) {
        if (line.isEmpty()) continue
        when (line[0]) {
            '+', '-' -> changed++
            ' ' -> {}
            else -> return false
        }
    }
    return changed > 0
}

/** The kind of each line of a diff, by its first character (see [looksLikeUnifiedDiff]). */
internal enum class DiffLineKind { ADDED, REMOVED, HUNK, OTHER }

internal fun diffLineKind(line: String): DiffLineKind = when {
    line.startsWith("@@") -> DiffLineKind.HUNK
    // (the cards' diffs carry no "---" / "+++" file headers: a removed "-- comment" line stays red)
    line.startsWith("+") -> DiffLineKind.ADDED
    line.startsWith("-") -> DiffLineKind.REMOVED
    else -> DiffLineKind.OTHER
}

/** A full diff's file header line ("diff --git", "index …", "--- a/x", "+++ b/x"): not an added / removed line. */
internal fun isDiffFileHeader(line: String): Boolean =
    line.startsWith("diff --git ") || line.startsWith("index ") || line.startsWith("+++ ") || line.startsWith("--- ") ||
        line.startsWith("new file mode") || line.startsWith("deleted file mode")

/**
 * [text] (a diff) with each added / removed / hunk line coloured. [fileHeaders]: the text is a whole diff (a ```diff
 * block) whose file header lines stay plain (bold).
 */
internal fun highlightDiff(text: String, colors: DiffColors, fileHeaders: Boolean = false): AnnotatedString = buildAnnotatedString {
    text.split('\n').forEachIndexed { i, line ->
        if (i > 0) append('\n')
        if (fileHeaders && isDiffFileHeader(line)) {
            withStyle(SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) { append(line) }
            return@forEachIndexed
        }
        when (diffLineKind(line)) {
            DiffLineKind.ADDED -> withStyle(SpanStyle(color = colors.addedText, background = colors.addedBg)) { append(line) }
            DiffLineKind.REMOVED -> withStyle(SpanStyle(color = colors.removedText, background = colors.removedBg)) { append(line) }
            DiffLineKind.HUNK -> withStyle(SpanStyle(color = colors.hunk)) { append(line) }
            DiffLineKind.OTHER -> append(line)
        }
    }
}
