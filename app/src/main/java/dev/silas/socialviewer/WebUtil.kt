package dev.silas.socialviewer

/** Drops the WebView markers ("; wv", "Version/4.0") that make sites push their apps harder. */
fun cleanUserAgent(ua: String): String =
    ua.replace("; wv", "").replace(Regex("""Version/\d+(\.\d+)* """), "")

/** Empty response for blocked tracker requests. */
fun blockedResponse() = android.webkit.WebResourceResponse(
    "text/plain", "utf-8", 204, "No Content", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)),
)
