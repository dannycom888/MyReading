package com.dannycom888.myreading.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import com.dannycom888.myreading.data.Settings
import com.dannycom888.myreading.model.FontChoice
import java.io.File
import java.util.Locale

/** Reads the persisted UI language straight from the settings file. */
object LangPrefs {
    fun lang(context: Context): String {
        val f = File(context.filesDir, "settings.txt")
        if (f.exists()) {
            for (line in f.readLines(Charsets.UTF_8)) {
                val p = line.split("\t", limit = 2)
                if (p.size == 2 && p[0] == "lang") return p[1]
            }
        }
        return "zh"
    }

    fun wrap(context: Context): Context {
        val locale = if (lang(context) == "en") Locale.ENGLISH else Locale.SIMPLIFIED_CHINESE
        Locale.setDefault(locale)
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }
}

abstract class BaseActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LangPrefs.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }
}

/**
 * Reading body fonts. The bundled one is a full CJK Kai-style font
 * (asset name kai.ttf); body text uses it WITH BOLD applied
 * (synthetic bold via Typeface.create(base, BOLD)) — the user's
 * explicit choice. Since v1.0.8 the user can also pick an external
 * font file: its bytes are copied into app-private storage (see
 * [externalFile]) so the choice survives the original file moving,
 * and it gets the same synthetic-bold treatment as the Kai. The
 * mode decision itself lives in FontChoice (model); everything
 * here fails soft — a missing/invalid external copy renders as
 * Kai, never as a crash.
 */
object Fonts {
    @Volatile
    private var kaiBase: Typeface? = null

    @Volatile
    private var kaiBold: Typeface? = null

    @Volatile
    private var externalBase: Typeface? = null

    @Volatile
    private var externalBold: Typeface? = null

    fun kai(context: Context): Typeface {
        kaiBase?.let { return it }
        synchronized(this) {
            kaiBase?.let { return it }
            val base = Typeface.createFromAsset(context.assets, "fonts/kai.ttf")
            kaiBase = base
            return base
        }
    }

    fun kaiBold(context: Context): Typeface {
        kaiBold?.let { return it }
        synchronized(this) {
            kaiBold?.let { return it }
            val bold = Typeface.create(kai(context), Typeface.BOLD)
            kaiBold = bold
            return bold
        }
    }

    /** The app-private copy of the user's external font. */
    fun externalFile(context: Context): File =
        File(File(context.filesDir, "fonts").apply { mkdirs() }, "external_font")

    /**
     * True when a usable external copy is on disk: present, and its
     * first bytes carry a real font magic (FontChoice.isFontData).
     * Cheap — reads 4 bytes — so body() can ask on every call.
     */
    fun externalAvailable(context: Context): Boolean {
        val f = externalFile(context)
        if (!f.isFile || f.length() < 4) return false
        return try {
            f.inputStream().use { input ->
                val head = ByteArray(4)
                var read = 0
                while (read < 4) {
                    val n = input.read(head, read, 4 - read)
                    if (n < 0) break
                    read += n
                }
                read == 4 && FontChoice.isFontData(head)
            }
        } catch (t: Throwable) {
            false
        }
    }

    /** Drop the cached external typefaces (after a re-pick replaces the copy). */
    fun invalidateExternal() {
        synchronized(this) {
            externalBase = null
            externalBold = null
        }
    }

    private fun external(context: Context): Typeface? {
        externalBase?.let { return it }
        synchronized(this) {
            externalBase?.let { return it }
            val base = try {
                Typeface.createFromFile(externalFile(context))
            } catch (t: Throwable) {
                null
            }
            externalBase = base
            return base
        }
    }

    private fun externalBold(context: Context): Typeface? {
        externalBold?.let { return it }
        synchronized(this) {
            externalBold?.let { return it }
            val bold = external(context)?.let { Typeface.create(it, Typeface.BOLD) }
            externalBold = bold
            return bold
        }
    }

    /** Reading body typeface for the chosen setting. */
    fun body(context: Context, useKai: Boolean): Typeface =
        if (useKai) kaiBold(context) else Typeface.SERIF

    /**
     * Reading body typeface for the v1.0.8 font mode
     * (FontChoice.KAI / SYSTEM / EXTERNAL). External resolves
     * through FontChoice: only a usable private copy renders as
     * the external font (with the same synthetic bold as Kai);
     * anything else falls back to Kai.
     */
    fun body(context: Context, settings: Settings): Typeface =
        when (
            FontChoice.resolve(
                settings.fontMode, externalAvailable(context)
            )
        ) {
            FontChoice.Resolved.EXTERNAL ->
                externalBold(context) ?: kaiBold(context)
            FontChoice.Resolved.SYSTEM -> Typeface.SERIF
            FontChoice.Resolved.KAI -> kaiBold(context)
        }
}
