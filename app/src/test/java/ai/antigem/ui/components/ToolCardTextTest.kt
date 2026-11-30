package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tool cards: filler text under pictures, a read page's text, picture names, pictures named by shell commands. */
class ToolCardTextTest {

    @Test
    fun fillerUnderPictures() {
        assertTrue(isImageFiller("Showing binary file of type image/jpeg"))
        assertTrue(isImageFiller("Image read successfully"))
        assertTrue(isImageFiller("[image]"))
        assertTrue(isImageFiller(""))
        assertFalse(isImageFiller("Showing binary file of type image/jpeg\nplus a real note"))
    }

    @Test
    fun pageTextLosesItsBlankSpace() {
        assertEquals("Download Python\n\nSkip to content\nPython", tidyPageText("   Download Python\n\n\n\n        Skip to content\n      Python\n\n\n"))
    }

    @Test
    fun picturesAreNamedAfterTheReadFile() {
        assertEquals("shot.jpg", pictureLabel("image_1", "Screenshot/shot.jpg (lines 1-2)", 1))
        assertEquals("shot.jpg", pictureLabel("image", "/sdcard/shot.jpg", 1))
        assertEquals("cat.png", pictureLabel("cat.png", "whatever", 1))
        assertEquals("image_1", pictureLabel("image_1", "notes.py", 1))
        assertEquals("image_1", pictureLabel("image_1", "a.png", 2))
    }

    @Test
    fun imagePathsInAShellCommand() {
        assertEquals(
            listOf("/sdcard/DCIM/Screenshots/a.jpg", "/home/u/p/cat.png"),
            shellImagePaths("~/.local/bin/vision \"/sdcard/DCIM/Screenshots/a.jpg\"", "saved to ~/p/cat.png\nok", "/home/u")
        )
        assertTrue(shellImagePaths("ls *.png", "cat.png\nnotes.py", "/home/u").isEmpty())
        assertTrue(shellImagePaths("curl https://x.org/a.png", "", "/home/u").isEmpty())
        // a listing names files but looks at none of them
        assertTrue(shellImagePaths("ls -t /sdcard/DCIM/Screenshots/*.png 2>/dev/null | head -10", "/sdcard/DCIM/Screenshots/a.png\n/sdcard/DCIM/Screenshots/b.png", "/home/u").isEmpty())
        // a copy: only where it went
        assertEquals(listOf("/tmp/b.jpg"), shellImagePaths("mkdir -p /tmp && cp /sdcard/a.jpg /tmp/b.jpg", "", "/home/u"))
        assertEquals(listOf("/data/user/0/ai.antigem/files/home/p/cat.png"),
            shellImagePaths("krea-image \"a cat\"", "Saved: /data/user/0/ai.antigem/files/home/p/cat.png", "/home/u"))
    }

    @Test
    fun pathsRelativeToTheProjectOrHome() {
        val home = "/data/user/0/ai.antigem/files/home"
        assertEquals("src/main.kt", shortPath("$home/projects/app/src/main.kt", "$home/projects/app"))
        assertEquals("~/notes/a.md", shortPath("$home/notes/a.md", "$home/projects/app"))
        assertEquals("~/x.png", shortPath("file:///data/user/0/ai.antidev/files/home/x.png", null))
        assertEquals("/sdcard/DCIM/Screenshots/s.jpg", shortPath("/sdcard/DCIM/Screenshots/s.jpg", "$home/projects/app"))
        assertEquals("./", shortPath("$home/projects/app/", "$home/projects/app"))
        assertEquals("~/projects/app/" to "main.kt", splitPath("~/projects/app/main.kt"))
        assertEquals("" to "main.kt", splitPath("main.kt"))
        assertEquals("~/projects/…/main/kotlin/" to "A.kt", splitPath("~/projects/very-long-project-name/src/main/kotlin/A.kt"))
        assertEquals("/sdcard/DCIM/", commonFolder(listOf("/sdcard/DCIM/a.png", "/sdcard/DCIM/b.png"), null))
        assertEquals(null, commonFolder(listOf("/sdcard/a.png", "/sdcard/DCIM/b.png"), null))
    }
}
