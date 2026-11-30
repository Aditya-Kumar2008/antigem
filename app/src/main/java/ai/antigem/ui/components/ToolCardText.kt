package ai.antigem.ui.components

import ai.antigem.domain.model.ChatAttachment

/**
 * Text helpers of the tool cards: what a card shows under its pictures, a read page's text, the pictures a shell
 * command made or looked at.
 */

/** The text a tool returns with a picture and nothing else to say ("Showing binary file of type image/jpeg"…). */
private val IMAGE_FILLER = Regex(
    "(?is)\\s*(showing binary file of type \\S+|image read successfully\\.?|\\[image]|\\(file inspected by model\\)|" +
        "read image file[^\\n]*|image file read[^\\n]*)\\s*"
)

/** True when [output] says nothing the card's pictures do not already show. */
internal fun isImageFiller(output: String): Boolean = output.isBlank() || IMAGE_FILLER.matches(output)

/**
 * A web page as text: the tags' indentation taken off each line and runs of empty lines kept to one, so the preview
 * shows the page's words instead of a screen of blank space.
 */
internal fun tidyPageText(text: String): String {
    val out = StringBuilder()
    var blank = 0
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) {
            blank++
            continue
        }
        if (out.isNotEmpty()) out.append(if (blank > 0) "\n\n" else "\n")
        out.append(line)
        blank = 0
    }
    return out.toString()
}

private val IMAGE_NAME_ONLY = Regex("image(_\\d+)?", RegexOption.IGNORE_CASE)
private val LINE_RANGE = Regex("\\s*\\(lines [^)]*\\)$")

/** A picture's label: the read file's name when the agent only numbered it ("image_1"). */
internal fun pictureLabel(name: String, command: String, count: Int): String {
    if (count != 1 || !IMAGE_NAME_ONLY.matches(name)) return name
    val file = command.replace(LINE_RANGE, "").substringAfterLast('/').trim()
    return file.takeIf { it.isNotBlank() && IMAGE_PATH_END.containsMatchIn(it) } ?: name
}

private val IMAGE_PATH_END = Regex("\\.(png|jpe?g|webp|gif|bmp)$", RegexOption.IGNORE_CASE)

/** Absolute image paths in a shell command and its output (a helper script that made or viewed a picture). */
private val ABS_IMAGE_PATH = Regex("(?<![\\w/~.:-])((?:/|~/)[^\\s'\"`:;|&<>()]+\\.(?:png|jpe?g|webp|gif))(?![\\w.])", RegexOption.IGNORE_CASE)

internal fun shellImagePaths(command: String, output: String, home: String?): List<String> =
    (ABS_IMAGE_PATH.findAll(command) + ABS_IMAGE_PATH.findAll(output))
        .map { it.groupValues[1] }
        .mapNotNull { p -> if (p.startsWith("~/")) home?.let { it.trimEnd('/') + p.substring(1) } else p }
        .distinct()
        .take(4)
        .toList()

/** The pictures a shell card shows: images named in it that are files on this phone. */
internal fun shellImages(command: String, output: String, home: String?): List<ChatAttachment> =
    shellImagePaths(command, output, home)
        .filter { runCatching { java.io.File(it).let { f -> f.isFile && f.canRead() && f.length() > 0 } }.getOrDefault(false) }
        .map { p ->
            ChatAttachment(
                id = "shell_img_" + p.hashCode(),
                name = p.substringAfterLast('/'),
                path = p,
                isImage = true,
                localUri = "file://$p",
                mimeType = when (p.substringAfterLast('.').lowercase()) {
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "gif" -> "image/gif"
                    else -> "image/jpeg"
                }
            )
        }
