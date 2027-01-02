package dev.drishti.core.localization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStringsTests {
    @Test
    fun hindiHasAllEnglishKeysAndNonEmptyValues() {
        val english = AppStrings.getCatalog(AppStrings.LANGUAGE_ENGLISH)
        val hindi = AppStrings.getCatalog(AppStrings.LANGUAGE_HINDI)

        assertEquals(english.size, hindi.size)
        for (key in AppStrings.keys) {
            assertTrue("Missing English key: $key", !english[key].isNullOrBlank())
            assertTrue("Missing Hindi key: $key", !hindi[key].isNullOrBlank())
        }
        assertEquals("missing.key", AppStrings.get("missing.key", AppStrings.LANGUAGE_HINDI))
        assertFalse(AppStrings.get("nav.home", AppStrings.LANGUAGE_HINDI).isBlank())
    }

    @Test
    fun normalizeLanguageHandlesPresetsAndFallback() {
        assertEquals(AppStrings.LANGUAGE_HINDI, AppStrings.normalizeLanguage("hindi"))
        assertEquals(AppStrings.LANGUAGE_ENGLISH, AppStrings.normalizeLanguage("ENGLISH"))
        assertEquals(AppStrings.LANGUAGE_SYSTEM, AppStrings.normalizeLanguage("system"))
        assertEquals(AppStrings.LANGUAGE_SYSTEM, AppStrings.normalizeLanguage("unknown"))
        assertEquals(AppStrings.LANGUAGE_SYSTEM, AppStrings.normalizeLanguage(null))
    }
}
