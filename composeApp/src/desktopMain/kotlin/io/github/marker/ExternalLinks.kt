package io.github.marker

import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.net.URI

/** Opens an http, https or mailto URL with the system handler. Anything else is refused. */
fun openExternal(url: String): Boolean {
    if (!isAllowedExternalUrl(url)) return false
    if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return false
    return try {
        val uri = URI(url.trim())
        val desktop = Desktop.getDesktop()
        when {
            uri.scheme.equals("mailto", ignoreCase = true) && desktop.isSupported(Desktop.Action.MAIL) -> desktop.mail(uri)
            desktop.isSupported(Desktop.Action.BROWSE) -> desktop.browse(uri)
            else -> return false
        }
        true
    } catch (e: Exception) {
        false // malformed URI or no handler
    }
}
