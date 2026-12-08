package dev.mirutime.app.features.network.webview

import android.net.Uri
import android.webkit.WebResourceRequest
import dev.mirutime.core.host.CapturedRequest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.json.JSONTokener

/**
 * One request queue for both capture lanes: the hidden `AndroidWebviewFetcher`
 * session and the visible CF screen in capture mode. Keeping recording here
 * (instead of a second copy inside the Activity) is what makes the visible
 * lane share the exact resource-type rules.
 */
internal class WebviewCaptureRecorder {

    private val queue = ConcurrentLinkedQueue<CapturedRequest>()
    private val swLogged = AtomicBoolean(false)

    val size: Int get() = queue.size

    fun snapshot(): List<CapturedRequest> = queue.toList()

    /** Delta since [from]; a step is what appeared after its click. */
    /** One SW evidence log per capture instead of one per SW request. */
    fun markSwLogged(): Boolean = swLogged.compareAndSet(false, true)

    fun snapshotFrom(from: Int): List<CapturedRequest> {
        val all = queue.toList()
        return all.drop(from.coerceAtMost(all.size))
    }

    // Runs on a WebView background thread (shouldInterceptRequest).
    fun record(target: Uri, request: WebResourceRequest) {
        if (queue.size >= MAX_CAPTURED_REQUESTS) return
        val headers = request.requestHeaders.orEmpty()
        queue.add(
            CapturedRequest(
                url = target.toString(),
                method = request.method ?: "GET",
                resourceType = resourceType(request.isForMainFrame, headers),
                isMainFrame = request.isForMainFrame,
                headers = headers,
            ),
        )
    }

    companion object {
        const val MAX_CAPTURED_REQUESTS = 300
        private val HEADER_NAME = Regex("[A-Za-z0-9-]{1,64}")

        // evaluateJavascript hands back a JSON literal; null and "null" mean no
        // value. Shared by the hidden session and the visible CF capture.
        fun decodeJsString(value: String?): String? {
            if (value == null || value == "null") return null
            return runCatching { JSONTokener(value).nextValue() as? String }.getOrNull()
        }

        // Initial-document headers from a plugin: names only, no CR/LF.
        fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for ((name, value) in headers) {
                if (name.isBlank() || value.isBlank()) continue
                if (!HEADER_NAME.matches(name)) continue
                out[name] = value.replace('\r', ' ').replace('\n', ' ')
            }
            return out
        }

        fun parseStorage(json: String?): Map<String, String> {
            if (json.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            runCatching {
                val obj = JSONObject(json)
                obj.keys().forEach { key -> out[key] = obj.optString(key) }
            }
            return out
        }

        fun resourceType(isMainFrame: Boolean, headers: Map<String, String>): String {
            if (isMainFrame) return "document"
            val accept = headers.entries
                .firstOrNull { it.key.equals("Accept", ignoreCase = true) }
                ?.value.orEmpty().lowercase()
            return when {
                accept.contains("text/html") -> "document"
                accept.contains("json") || accept.contains("javascript") -> "xhr"
                accept.contains("image/") -> "image"
                accept.contains("text/css") -> "css"
                else -> "other"
            }
        }
    }
}
