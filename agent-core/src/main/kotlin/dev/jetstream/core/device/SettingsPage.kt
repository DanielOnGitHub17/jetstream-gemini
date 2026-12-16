package dev.jetstream.core.device

/** Settings screens Android can open directly, by the intent action that opens each one. */
enum class SettingsPage(val label: String, val action: String) {
    MAIN("Settings", "android.settings.SETTINGS"),
    DISPLAY("Display", "android.settings.DISPLAY_SETTINGS"),
    WIFI("Wi-Fi", "android.settings.WIFI_SETTINGS"),
    BLUETOOTH("Bluetooth", "android.settings.BLUETOOTH_SETTINGS"),
    NETWORK("Network", "android.settings.WIRELESS_SETTINGS"),
    AIRPLANE_MODE("Airplane mode", "android.settings.AIRPLANE_MODE_SETTINGS"),
    SOUND("Sound", "android.settings.SOUND_SETTINGS"),
    NOTIFICATIONS("Notifications", "android.settings.NOTIFICATION_SETTINGS"),
    DO_NOT_DISTURB("Do Not Disturb", "android.settings.ZEN_MODE_SETTINGS"),
    BATTERY("Battery", "android.settings.BATTERY_SAVER_SETTINGS"),
    APPS("Apps", "android.settings.APPLICATION_SETTINGS"),
    STORAGE("Storage", "android.settings.INTERNAL_STORAGE_SETTINGS"),
    LOCATION("Location", "android.settings.LOCATION_SOURCE_SETTINGS"),
    SECURITY("Security", "android.settings.SECURITY_SETTINGS"),
    PRIVACY("Privacy", "android.settings.PRIVACY_SETTINGS"),
    ACCESSIBILITY("Accessibility", "android.settings.ACCESSIBILITY_SETTINGS"),
    DATE_TIME("Date and time", "android.settings.DATE_SETTINGS"),
    LANGUAGE("Language", "android.settings.LOCALE_SETTINGS"),
    ABOUT("About", "android.settings.DEVICE_INFO_SETTINGS"),
    ;

    val wire: String get() = name.lowercase()

    companion object {
        fun of(wire: String): SettingsPage? = entries.firstOrNull { it.wire == wire.trim().lowercase() }
    }
}
