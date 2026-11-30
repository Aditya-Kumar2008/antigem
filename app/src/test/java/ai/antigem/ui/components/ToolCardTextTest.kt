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
    }
}
