package you.mobius.app

import android.app.DownloadManager
import android.content.Intent
import android.os.Environment
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val downloads get() = shadowOf(context.getSystemService(DownloadManager::class.java))

    @Test
    fun `a generic type takes the extension's so an APK opens the installer`() {
        assertEquals("application/vnd.android.package-archive", downloadMimeType("app.apk", "application/octet-stream"))
        assertEquals("application/vnd.android.package-archive", downloadMimeType("app.APK", null))
    }

    @Test
    fun `a specific type from the server is kept`() {
        assertEquals("application/pdf", downloadMimeType("report.apk", "application/pdf"))
    }

    @Test
    fun `an unknown extension stays generic`() {
        assertEquals("application/octet-stream", downloadMimeType("data.unknownext", ""))
    }

    @Test
    fun `a chat file is handed to the download manager under its attachment name`() {
        startDownload(
            context,
            "https://example.mobius.you/api/chats/c1/generated-files/app.apk?token=t",
            "Mobius",
            "attachment; filename=\"app.apk\"",
            "application/octet-stream",
        )
        assertEquals(1, downloads.requestCount)
        val request = shadowOf(downloads.getRequest(0))
        assertEquals("app.apk", request.title)
        assertEquals("application/vnd.android.package-archive", request.mimeType)
    }

    @Test
    fun `a link that only exists inside the page is left alone`() {
        startDownload(context, "blob:https://example.mobius.you/1234", null, null, "text/plain")
        assertEquals(0, downloads.requestCount)
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    @Config(sdk = [28])
    fun `before Android 10 the browser downloads it`() {
        val url = "https://example.mobius.you/api/chats/c1/generated-files/app.apk?token=t"
        startDownload(context, url, null, "attachment; filename=\"app.apk\"", "application/octet-stream")
        assertEquals(0, downloads.requestCount)
        val opened = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals(url, opened.dataString)
    }

    @Test
    fun `the browser downloads it when the Downloads folder can't be used`() {
        val downloadsFolder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        downloadsFolder.deleteRecursively()
        downloadsFolder.parentFile!!.mkdirs()
        downloadsFolder.writeText("not a folder")
        val url = "https://example.mobius.you/api/chats/c1/generated-files/app.apk?token=t"
        startDownload(context, url, null, "attachment; filename=\"app.apk\"", "application/octet-stream")
        assertEquals(0, downloads.requestCount)
        assertEquals(url, shadowOf(context).nextStartedActivity.dataString)
    }
}
