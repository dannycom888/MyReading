package com.dannycom888.myreading.model

/**
 * One TTS voice, flattened to plain data so the selection logic is
 * unit-testable without Android classes. [name] is the engine's voice
 * id (what gets persisted); [language]/[country] are ISO codes from the
 * voice's locale ("zh" / "CN"); [isDefault] marks the engine's default
 * voice.
 */
data class VoiceInfo(
    val name: String,
    val language: String,
    val country: String = "",
    val isDefault: Boolean = false,
)

/**
 * Which voices the in-app picker offers, in which order, and which one
 * starts out checked. Rule from the user: all installed Chinese voices,
 * plus the engine's current default voice even when it isn't Chinese
 * (so the list is never useless on a phone without Chinese voice data).
 */
object TtsVoiceFilter {

    const val SAMPLE_ZH = "你好，我是我的阅读，这是朗读声音试听。"
    const val SAMPLE_OTHER = "Hello, this is a read-aloud voice preview."

    fun isChinese(v: VoiceInfo): Boolean = v.language.equals("zh", ignoreCase = true)

    fun hasChinese(voices: List<VoiceInfo>): Boolean = voices.any { isChinese(it) }

    /**
     * Picker list: Chinese voices first (engine default among them
     * first, then by name), then the default voice if it isn't Chinese.
     * Duplicates by name are dropped.
     */
    fun select(voices: List<VoiceInfo>): List<VoiceInfo> {
        val unique = voices.distinctBy { it.name }
        val chinese = unique.filter { isChinese(it) }
            .sortedWith(compareByDescending<VoiceInfo> { it.isDefault }.thenBy { it.name })
        val defaultNonChinese = unique.firstOrNull { it.isDefault && !isChinese(it) }
        return if (defaultNonChinese != null) chinese + defaultNonChinese else chinese
    }

    /**
     * Index in [list] that starts checked: the persisted voice when it
     * is still installed, else the engine default, else the first
     * entry; -1 for an empty list.
     */
    fun checkedIndex(list: List<VoiceInfo>, savedName: String): Int {
        if (list.isEmpty()) return -1
        val saved = list.indexOfFirst { it.name == savedName }
        if (saved >= 0) return saved
        val dflt = list.indexOfFirst { it.isDefault }
        return if (dflt >= 0) dflt else 0
    }

    /** Preview sentence in the voice's own language family. */
    fun sampleText(v: VoiceInfo): String = if (isChinese(v)) SAMPLE_ZH else SAMPLE_OTHER
}
