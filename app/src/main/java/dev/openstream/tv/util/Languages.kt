package dev.openstream.tv.util

import java.util.Locale

/**
 * Locales the UI is translated into. Adding a language only needs a `res/values-<tag>/strings.xml`
 * file plus an entry here.
 */
object Languages {

    /** Values for AppCompat's per-app locale (BCP-47 tags). */
    val supportedTags: List<String> = listOf(
        "en", "fr", "es", "es-419", "de", "it", "pt", "pt-BR", "ru", "ar", "fa", "tr", "pl", "nl", "uk", "sv", "da", "cs", "ro", "el", "zh-CN", "hi", "ko", "ja", "th"
    )

    private val names: Map<String, String> = mapOf(
        "en" to "English",
        "fr" to "Français",
        "es" to "Español",
        "es-419" to "Español (Latinoamérica)",
        "de" to "Deutsch",
        "it" to "Italiano",
        "pt" to "Português (Portugal)",
        "pt-BR" to "Português (Brasil)",
        "ru" to "Русский",
        "ar" to "العربية",
        "fa" to "فارسی",
        "tr" to "Türkçe",
        "pl" to "Polski",
        "nl" to "Nederlands",
        "uk" to "Українська",
        "sv" to "Svenska",
        "da" to "Dansk",
        "cs" to "Čeština",
        "ro" to "Română",
        "el" to "Ελληνικά",
        "zh-CN" to "简体中文",
        "hi" to "हिन्दी",
        "ko" to "한국어",
        "ja" to "日本語",
        "th" to "ภาษาไทย"
    )

    fun displayName(tag: String): String =
        names[tag] ?: names[tag.substringBefore('-')] ?: Locale.forLanguageTag(tag).getDisplayLanguage(Locale.ENGLISH).ifBlank { tag }
}
