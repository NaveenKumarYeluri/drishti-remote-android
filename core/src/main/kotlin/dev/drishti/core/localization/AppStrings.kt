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
        "action.send_file" to "Send file",
        "action.chat" to "Chat",
        "action.allow" to "Allow",
        "action.deny" to "Deny",
        "action.close" to "Close",
        "action.start_hosting" to "Start hosting",
        "action.stop_hosting" to "Stop hosting",
        "settings.language" to "Language",
        "settings.language_hint" to "Choose the display language for navigation and common controls.",
        "settings.theme" to "Theme",
        "settings.accent_color" to "Accent color",
        "settings.view_only" to "View only",
        "qr.include_code" to "Include one-time code",
        "qr.copy_link" to "Copy link",
        "audio.mute" to "Mute",
        "audio.unmute" to "Unmute",
        "audio.mic_live" to "Mic live",
        "audio.mic_muted" to "Mic muted",
        "audio.talk_start" to "Talk",
        "audio.talk_stop" to "Mic off",
        "audio.share_system" to "Share system audio",
        "audio.share_mic" to "Share microphone (opt-in)",
        "audio.accept_controller_mic" to "Allow controller microphone (opt-in)",
        "settings.export_quality" to "Export quality",
        "status.connected" to "Connected",
        "status.view_only" to "View only",
        "status.recording" to "Recording",
        "status.direct_p2p" to "Direct P2P",
        "status.relay" to "Relay",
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
        "action.send_file" to "फ़ाइल भेजें",
        "action.chat" to "चैट",
        "action.allow" to "अनुमति दें",
        "action.deny" to "अस्वीकार करें",
        "action.close" to "बंद करें",
        "action.start_hosting" to "होस्टिंग शुरू करें",
        "action.stop_hosting" to "होस्टिंग रोकें",
        "settings.language" to "भाषा",
        "settings.language_hint" to "नेविगेशन और मुख्य नियंत्रणों की भाषा चुनें।",
        "settings.theme" to "थीम",
        "settings.accent_color" to "एक्सेंट रंग",
        "settings.view_only" to "केवल देखें",
        "qr.include_code" to "वन-टाइम कोड शामिल करें",
        "qr.copy_link" to "लिंक कॉपी करें",
        "audio.mute" to "म्यूट करें",
        "audio.unmute" to "अनम्यूट करें",
        "audio.mic_live" to "माइक चालू",
        "audio.mic_muted" to "माइक म्यूट",
        "audio.talk_start" to "बोलें",
        "audio.talk_stop" to "माइक बंद",
        "audio.share_system" to "सिस्टम ऑडियो साझा करें",
        "audio.share_mic" to "माइक्रोफ़ोन साझा करें (ऐच्छिक)",
        "audio.accept_controller_mic" to "कंट्रोलर माइक्रोफ़ोन की अनुमति दें (ऐच्छिक)",
        "settings.export_quality" to "निर्यात गुणवत्ता",
        "status.connected" to "कनेक्टेड",
        "status.view_only" to "केवल देखें",
        "status.recording" to "रिकॉर्डिंग",
        "status.direct_p2p" to "डायरेक्ट P2P",
        "status.relay" to "रिले",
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
