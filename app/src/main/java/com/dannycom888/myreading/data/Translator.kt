package com.dannycom888.myreading.data

import com.dannycom888.myreading.model.TranslateLogic
import com.dannycom888.myreading.model.TranslateOutcome
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocking Google Translate lookup for the reader's long-press
 * translation popup (v1.0.8). Call from a background thread only.
 *
 * Keyless endpoint (see TranslateLogic for why clients5 +
 * dict-chrome-ex): plain HttpURLConnection, short timeouts, and
 * EVERY failure — offline, blocked, timeout, non-200, unparseable
 * body — collapses to [TranslateOutcome.Failure] so the popup can
 * show 翻译失败，请检查网络 instead of crashing or hanging.
 * This is the app's only network use; it needs the INTERNET
 * permission the user approved for this feature.
 */
object Translator {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    fun translate(text: String): TranslateOutcome {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return TranslateOutcome.Failure
        return try {
            val (source, target) = TranslateLogic.directionFor(trimmed)
            val url = URL(TranslateLogic.buildUrl(source, target, trimmed))
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.connectTimeout = 8_000
                conn.readTimeout = 10_000
                conn.useCaches = false
                val code = conn.responseCode
                val stream = if (code == 200) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                TranslateLogic.outcomeFor(code, body)
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            TranslateOutcome.Failure
        }
    }
}
