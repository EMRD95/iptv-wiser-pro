package dev.openstream.tv.util

import dev.openstream.tv.data.prefs.AppPrefs

/**
 * A category is restricted when the content sync flagged it (adult heuristic) or when the
 * user explicitly listed it in the parental control settings.
 */
fun AppPrefs.isCategoryRestricted(kind: String, categoryId: String, dbFlag: Boolean): Boolean {
    if (dbFlag) return true
    return restrictedCategories.contains("$kind:$categoryId")
}
