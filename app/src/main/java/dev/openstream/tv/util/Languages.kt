package dev.openstream.tv.util

import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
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

    // Bibliographic ISO 639-2/B codes used by many MKV/MPEG-TS IPTV streams when different from ISO 639-2/T.
    private val ISO3_BIBLIO_ALIAS: Map<String, String> = mapOf(
        "fra" to "fre",
        "deu" to "ger",
        "ces" to "cze",
        "nld" to "dut",
        "ell" to "gre",
        "fas" to "per",
        "ron" to "rum",
        "zho" to "chi",
        "slk" to "slo",
        "sqi" to "alb",
        "hye" to "arm",
        "eus" to "baq",
        "mya" to "bur",
        "kat" to "geo",
        "isl" to "ice",
        "mkd" to "mac",
        "mri" to "mao",
        "msa" to "may",
        "bod" to "tib",
        "cym" to "wel"
    )

    /**
     * Returns an ordered priority list of ISO 639-1 / 639-2 audio codes for [locale],
     * with an English fallback when [locale] is not already English.
     */
    fun preferredAudioLanguages(locale: Locale = Locale.getDefault()): List<String> {
        val out = LinkedHashSet<String>()
        val rawLang = locale.language.lowercase(Locale.ROOT)
        val iso1 = when (rawLang) {
            "in" -> "id"
            "iw" -> "he"
            "ji" -> "yi"
            else -> rawLang
        }
        if (iso1.isNotBlank()) out.add(iso1)
        val iso3 = runCatching { locale.isO3Language.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        if (iso3.isNotBlank()) {
            out.add(iso3)
            ISO3_BIBLIO_ALIAS[iso3]?.let { out.add(it) }
        }
        if (iso1 != "en") {
            out.add("en")
            out.add("eng")
        }
        return out.toList()
    }

    /** Active per-app locale if set, otherwise system configuration locale. */
    fun preferredAudioLanguages(context: Context): List<String> {
        val appLocale = AppCompatDelegate.getApplicationLocales().takeIf { !it.isEmpty }?.get(0)
        val sysLocale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.resources.configuration.locales.takeIf { !it.isEmpty }?.get(0)
        } else {
            @Suppress("DEPRECATION")
            context.resources.configuration.locale
        }
        return preferredAudioLanguages(appLocale ?: sysLocale ?: Locale.getDefault())
    }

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
