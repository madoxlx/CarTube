package com.cartube.app

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** In-app language (Arabic / English / system), via AppCompat per-app locales. */
object Lang {
    val options = listOf("ar", "en", "")   // "" = follow the system

    fun current(): String = AppCompatDelegate.getApplicationLocales().toLanguageTags()

    fun set(tag: String) {
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
        )
    }

    /** Language code to send to YouTube (hl / relevanceLanguage). */
    fun apiLang(): String {
        val tag = current()
        return (if (tag.isNotEmpty()) Locale.forLanguageTag(tag.split(",")[0]) else Locale.getDefault()).language
            .ifEmpty { "ar" }
    }

    /** Default to Arabic on first launch. */
    fun initDefault() {
        if (!Store.languageInitialized) {
            Store.languageInitialized = true
            if (current().isEmpty()) set("ar")
        }
    }
}
