package com.latools.privilege.ui.webui

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import com.latools.privilege.privilege.PrivilegeManager
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Serves module WebUI assets out of the privileged (ADB shell / device owner)
 * directory. This replaces the libsu `SuFile` based handler: files are read
 * through [PrivilegeManager] as base64 so both text and binary assets survive.
 */
class PrivilegedFilePathHandler(
    private val context: Context,
    private val directory: File,
) : WebViewAssetLoader.PathHandler {

    override fun handle(path: String): WebResourceResponse? {
        val relative = path.trimStart('/')
        if (relative.isEmpty() || relative.contains("..")) {
            return null
        }

        val target = File(directory, relative).path
        val encoded = PrivilegeManager.exec("base64 -w0 '$target' 2>/dev/null").stdoutText.trim()
        if (encoded.isEmpty()) {
            return null
        }

        val bytes = runCatching { Base64.decode(encoded, Base64.DEFAULT) }.getOrNull()
            ?: return null

        val mime = mimeTypeFor(relative)
        val encoding = if (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json")) {
            "utf-8"
        } else {
            null
        }

        return WebResourceResponse(
            mime,
            encoding,
            ByteArrayInputStream(bytes),
        )
    }

    private fun mimeTypeFor(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.let { return it }
        return when (extension) {
            "js", "mjs" -> "application/javascript"
            "json" -> "application/json"
            "css" -> "text/css"
            "html", "htm" -> "text/html"
            "svg" -> "image/svg+xml"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            else -> "application/octet-stream"
        }
    }
}
