package you.mobius.app

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.Toast
import you.mobius.app.shared.R

/**
 * Saves a file the page downloads (a link the server sends as an attachment, such as a file in a
 * chat) to Downloads. Android's WebView does nothing for a download until a listener handles it,
 * so without this a tap on a file looks dead.
 *
 * Android's download manager fetches it, shows its progress, and leaves a notification that opens
 * the file, so an APK goes straight to the installer. Before Android 10 saving to Downloads needs
 * a storage permission the app doesn't ask for, so there the link opens in the browser, which
 * downloads it. A `blob:` or `data:` link only exists inside the page, so neither can fetch it.
 */
internal fun startDownload(
    context: Context,
    url: String,
    userAgent: String?,
    contentDisposition: String?,
    mimeType: String?,
) {
    val uri = Uri.parse(url)
    if (uri.scheme != "https" && uri.scheme != "http") return
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        openInBrowser(context, uri)
        return
    }
    // Given the generic type, guessFileName swaps the name's extension for ".bin" (app.apk → app.bin).
    val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType.takeUnless(::isGenericType))
    // Preparing the Downloads folder and enqueueing can both be refused (no shared storage, the
    // download manager turned off); the browser downloads it then.
    val started = runCatching {
        val request = DownloadManager.Request(uri)
            .setMimeType(downloadMimeType(fileName, mimeType))
            .setTitle(fileName)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        // The download manager makes its own request, so it needs the page's sign-in cookies.
        CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
        userAgent?.let { request.addRequestHeader("User-Agent", it) }
        context.getSystemService(DownloadManager::class.java).enqueue(request)
    }.isSuccess
    if (started) {
        Toast.makeText(context, context.getString(R.string.download_started, fileName), Toast.LENGTH_SHORT).show()
    } else {
        openInBrowser(context, uri)
    }
}

/**
 * The type the finished file opens with. Servers often send a generic `application/octet-stream`,
 * which no app opens, so the file name's extension decides then (an `.apk` opens the installer).
 */
internal fun downloadMimeType(fileName: String, mimeType: String?): String {
    if (mimeType != null && !isGenericType(mimeType)) return mimeType
    val extension = fileName.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
}

private fun isGenericType(mimeType: String?) = mimeType.isNullOrBlank() || mimeType == "application/octet-stream"

private fun openInBrowser(context: Context, uri: Uri) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.download_unavailable, Toast.LENGTH_SHORT).show()
    }
}
