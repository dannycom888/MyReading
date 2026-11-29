package com.dannycom888.myreading.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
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
 * The one bundled font: a full CJK Kai-style font (asset name kai.ttf).
 * Body text uses it WITH BOLD applied (synthetic bold via
 * Typeface.create(base, BOLD)) — the user's explicit choice.
 */
object Fonts {
    @Volatile
    private var kaiBase: Typeface? = null

    @Volatile
    private var kaiBold: Typeface? = null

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

    /** Reading body typeface for the chosen setting. */
    fun body(context: Context, useKai: Boolean): Typeface =
        if (useKai) kaiBold(context) else Typeface.SERIF
}
