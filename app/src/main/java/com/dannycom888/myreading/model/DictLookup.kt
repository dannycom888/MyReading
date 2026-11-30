package com.dannycom888.myreading.model

/**
 * Selection 查字典 (v1.0.10): hand the selected text to the user's
 * My Dictionary app through the Android-standard
 * ACTION_PROCESS_TEXT contract, as a sibling of the built-in
 * 翻译 action. This object is the pure half — what the intent
 * must contain and what to do when the target can't take it.
 * The activity turns a [Request] into a real
 * android.content.Intent mechanically and asks the
 * PackageManager whether anything resolved.
 */
object DictLookup {

    /** Package of the user's My Dictionary app. */
    const val PACKAGE_NAME = "com.dannycom888.mydictionary"

    /** Intent.ACTION_PROCESS_TEXT (kept literal: no android deps here). */
    const val ACTION_PROCESS_TEXT = "android.intent.action.PROCESS_TEXT"

    /**
     * PROCESS_TEXT intents carry text/plain — the framework's own
     * process-text starter sets the same type.
     */
    const val MIME_TEXT_PLAIN = "text/plain"

    /** Everything the activity needs to build the launch intent. */
    data class Request(
        val action: String,
        val packageName: String,
        val mimeType: String,
        val text: String,
        val readOnly: Boolean,
    )

    /**
     * The lookup request for a raw selection, or null when the
     * selection is blank — nothing worth looking up. A long
     * passage passes through untouched (only the ends are
     * trimmed); whether it matches a headword is the dictionary
     * app's business, it will no-match gracefully.
     */
    fun requestFor(rawSelection: String?): Request? {
        val text = rawSelection?.trim().orEmpty()
        if (text.isEmpty()) return null
        return Request(
            action = ACTION_PROCESS_TEXT,
            packageName = PACKAGE_NAME,
            mimeType = MIME_TEXT_PLAIN,
            text = text,
            readOnly = true,
        )
    }

    enum class Decision { LAUNCH, NOT_INSTALLED }

    /**
     * Resolved by the package manager → launch it. Anything else
     * (app missing, or installed but offering no PROCESS_TEXT
     * handler) → the caller tells the user why nothing happened.
     */
    fun decide(resolved: Boolean): Decision =
        if (resolved) Decision.LAUNCH else Decision.NOT_INSTALLED
}
