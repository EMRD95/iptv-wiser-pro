package dev.openstream.tv.util

import java.util.Locale

/**
 * Locales the UI is translated into. Adding a language only needs a `res/values-<tag>/strings.xml`
 * file plus an entry here.
 */
object Languages {

    /** Values for AppCompat's per-app locale (BCP-47 tags). */
    val supportedTags: List<String> = listOf(
        "en", "fr", "es", "de", "it", "pt", "ru", "ar", "fa", "tr", "pl", "nl", "uk", "sv", "da", "cs", "ro", "el"
    )

    private val names: Map<String, String> = mapOf(
        "en" to "English",
        "fr" to "Français",
        "es" to "Español",
        "de" to "Deutsch",
        "it" to "Italiano",
        "pt" to "Português",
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
        "el" to "Ελληνικά"
    )

    fun displayName(tag: String): String =
        names[tag] ?: names[tag.substringBefore('-')] ?: Locale.forLanguageTag(tag).getDisplayLanguage(Locale.ENGLISH).ifBlank { tag }
}
