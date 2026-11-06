package you.mobius.app

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLResponse
import platform.Foundation.NSUUID
import platform.UIKit.UIActivityViewController
import platform.UIKit.popoverPresentationController
import platform.WebKit.WKDownload
import platform.WebKit.WKDownloadDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKWebView
import platform.darwin.NSObject

/**
 * Whether the web view hands [response] to [Downloads] rather than showing it: a file the server
 * sends as an attachment (such as a file in a chat), or one WebKit can't show.
 */
internal fun isDownload(response: WKNavigationResponse): Boolean {
    val disposition = (response.response as? NSHTTPURLResponse)?.valueForHTTPHeaderField("Content-Disposition")
    return isAttachment(disposition) || !response.canShowMIMEType
}

/** Whether a `Content-Disposition` header asks to save the response as a file. */
internal fun isAttachment(contentDisposition: String?): Boolean =
    contentDisposition?.trim()?.substringBefore(';')?.trim().equals("attachment", ignoreCase = true)

/**
 * Saves the files the page downloads, which WKWebView does nothing with on its own, so a tap on a
 * file looks dead. WebKit fetches each one with the page's cookies into a folder of its own in
 * the app's temporary directory; then the share sheet opens with it, to save it to Files or open
 * it in another app, and the copy is deleted when the sheet closes. If the download fails, the
 * link opens in Safari, which downloads it, as on Android.
 */
@OptIn(ExperimentalForeignApi::class)
internal class Downloads :
    NSObject(),
    WKDownloadDelegateProtocol {
    /** Where the share sheet opens. */
    var webView: WKWebView? = null
    private val destinations = mutableMapOf<WKDownload, NSURL>()

    fun start(download: WKDownload) {
        download.delegate = this
    }

    override fun download(
        download: WKDownload,
        decideDestinationUsingResponse: NSURLResponse,
        suggestedFilename: String,
        completionHandler: (NSURL?) -> Unit,
    ) {
        val folder = NSURL.fileURLWithPath(NSTemporaryDirectory())
            .URLByAppendingPathComponent("Downloads/${NSUUID().UUIDString}", isDirectory = true)
        val created = folder != null &&
            NSFileManager.defaultManager.createDirectoryAtURL(folder, true, null, null)
        val name = suggestedFilename.substringAfterLast('/').ifBlank { "download" }
        val destination = folder?.URLByAppendingPathComponent(name)?.takeIf { created }
        if (destination != null) destinations[download] = destination
        // Null cancels the download, which then fails.
        completionHandler(destination)
    }

    override fun downloadDidFinish(download: WKDownload) {
        val file = destinations.remove(download) ?: return
        if (!share(file)) deleteFolderOf(file)
    }

    override fun download(download: WKDownload, didFailWithError: NSError, resumeData: NSData?) {
        destinations.remove(download)?.let(::deleteFolderOf)
        val url = download.originalRequest?.URL?.absoluteString ?: return
        if (isHttpUrl(url)) openOutside(url)
    }

    /** Opens the share sheet with [file]; false if there's no screen to show it on. */
    private fun share(file: NSURL): Boolean {
        val view = webView ?: return false
        val screen = view.window?.rootViewController?.topmost() ?: return false
        val sheet = UIActivityViewController(activityItems = listOf(file), applicationActivities = null)
        sheet.completionWithItemsHandler = { _, _, _, _ -> deleteFolderOf(file) }
        // On iPad the sheet is a popover, which needs somewhere to point.
        sheet.popoverPresentationController?.let { popover ->
            popover.sourceView = view
            val (width, height) = view.bounds.useContents { size.width to size.height }
            popover.sourceRect = CGRectMake(width / 2, height / 2, 0.0, 0.0)
            popover.permittedArrowDirections = 0u
        }
        screen.presentViewController(sheet, animated = true, completion = null)
        return true
    }

    private fun deleteFolderOf(file: NSURL) {
        file.URLByDeletingLastPathComponent?.let { NSFileManager.defaultManager.removeItemAtURL(it, null) }
    }
}
