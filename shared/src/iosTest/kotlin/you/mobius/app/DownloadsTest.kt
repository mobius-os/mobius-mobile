package you.mobius.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadsTest {
    @Test
    fun anAttachmentIsDownloaded() {
        assertTrue(isAttachment("attachment"))
        assertTrue(isAttachment("attachment; filename=\"report.pdf\""))
        assertTrue(isAttachment(" Attachment ;filename*=UTF-8''r%C3%A9sum%C3%A9.pdf"))
    }

    @Test
    fun anythingElseIsShown() {
        assertFalse(isAttachment(null))
        assertFalse(isAttachment(""))
        assertFalse(isAttachment("inline; filename=\"photo.jpg\""))
        assertFalse(isAttachment("attachments"))
    }

    @Test
    fun aDownloadIsSavedUnderItsOwnName() {
        assertEquals("report.pdf", downloadFileName("report.pdf"))
        assertEquals("report.pdf", downloadFileName("../../report.pdf"))
    }

    @Test
    fun aNameThatPointsOutOfItsFolderIsReplaced() {
        assertEquals("download", downloadFileName(".."))
        assertEquals("download", downloadFileName("."))
        assertEquals("download", downloadFileName("a/.."))
        assertEquals("download", downloadFileName(""))
        assertEquals("download", downloadFileName("folder/"))
    }
}
