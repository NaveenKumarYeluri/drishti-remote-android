package dev.drishti.core.localization

import java.util.Locale

/**
 * Lightweight, zero-dependency localization catalog shared across mobile and desktop.
 * Supports English (`en`) and Hindi (`hi`), with automatic System locale resolution and English
 * fallback for any missing key.
 */
object AppStrings {
    const val LANGUAGE_SYSTEM = "System"
    const val LANGUAGE_ENGLISH = "English"
    const val LANGUAGE_HINDI = "Hindi"

    val supportedLanguages: List<String> = listOf(LANGUAGE_SYSTEM, LANGUAGE_ENGLISH, LANGUAGE_HINDI)

    private val english: Map<String, String> = mapOf(
        "app.tagline" to "See and control, anywhere",
        "nav.home" to "Home",
        "nav.host" to "Host",
        "nav.connect" to "Connect",
        "nav.sessions" to "Sessions",
        "nav.settings" to "Settings",
        "action.disconnect" to "Disconnect",
        "action.show_qr" to "Show pairing QR",
        "action.paste_pairing_link" to "Paste pairing link",
        "settings.language" to "Language",
        "settings.language_hint" to "Choose the display language for navigation and common controls.",
        "settings.theme" to "Theme",
        "settings.accent_color" to "Accent color",
    )

    private val hindi: Map<String, String> = mapOf(
        "app.tagline" to "कहीं से भी देखें और नियंत्रित करें",
        "nav.home" to "होम",
        "nav.host" to "होस्ट",
        "nav.connect" to "कनेक्ट करें",
        "nav.sessions" to "सत्र",
        "nav.settings" to "सेटिंग्स",
        "action.disconnect" to "डिस्कनेक्ट करें",
        "action.show_qr" to "पेयरिंग QR दिखाएँ",
        "action.paste_pairing_link" to "पेयरिंग लिंक पेस्ट करें",
        "settings.language" to "भाषा",
        "settings.language_hint" to "नेविगेशन और मुख्य नियंत्रणों की भाषा चुनें।",
        "settings.theme" to "थीम",
        "settings.accent_color" to "एक्सेंट रंग",
    )

    val keys: Set<String> get() = english.keys

    fun getCatalog(language: String?): Map<String, String> =
        if (resolveCode(language) == "hi") hindi else english

    fun normalizeLanguage(value: String?): String {
        val trimmed = value?.trim().orEmpty()
        return supportedLanguages.firstOrNull { it.equals(trimmed, ignoreCase = true) }
            ?: LANGUAGE_SYSTEM
    }

    fun resolveCode(language: String?): String = when (normalizeLanguage(language)) {
        LANGUAGE_HINDI -> "hi"
        LANGUAGE_ENGLISH -> "en"
        else -> if (Locale.getDefault().language.equals("hi", ignoreCase = true)) "hi" else "en"
    }

    fun get(key: String, language: String? = null): String =
        getCatalog(language)[key] ?: english[key] ?: key
}
