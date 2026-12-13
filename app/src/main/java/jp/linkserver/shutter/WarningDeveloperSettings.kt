package jp.linkserver.shutter

import android.content.Context
import android.content.SharedPreferences

/** One recognized environment for app behavior, separate from the actual SettingsProvider user. */
internal data class WarningDeveloperSettings(
    val available: Boolean = false,
    val forceSamsung: Boolean = false,
    val forceNonMainUser: Boolean = false,
    val emulateCsc: Boolean = false
) {
    val emulatesCsc get() = available && emulateCsc
    val simulated get() = available && (forceSamsung || forceNonMainUser || emulateCsc)

    fun environment(actual: AppUserEnvironment) = AppEnvironment(actual, if (available) actual.copy(
        manufacturer = if (forceSamsung || emulatesCsc) "samsung" else actual.manufacturer,
        userId = if (forceNonMainUser && actual.userId == 0) 1 else actual.userId
    ) else actual)
}

internal class WarningDeveloperPreferences(
    context: Context,
    prefs: SharedPreferences? = null,
    private val installedVersion: String = installedAppVersionName(context)
) {
    private val app = context.applicationContext
    private val prefs by lazy { prefs ?: app.getSharedPreferences("warning_developer_settings", Context.MODE_PRIVATE) }
    val simulationConsent by lazy { SamsungUserWarningPreferences(app, this.prefs) }
    fun load() = if (detectReleaseChannel(installedVersion) == "IntDev") WarningDeveloperSettings(
        available = true,
        forceSamsung = prefs.getBoolean("forceSamsung", false),
        forceNonMainUser = prefs.getBoolean("forceNonMainUser", false),
        emulateCsc = prefs.getBoolean("emulateCsc", false)
    ) else WarningDeveloperSettings()

    fun save(settings: WarningDeveloperSettings) {
        if (detectReleaseChannel(installedVersion) != "IntDev") return
        // Reset only the simulated consent so developers can repeat the first-release flow.
        simulationConsent.save(SamsungUserConsent())
        check(prefs.edit().putBoolean("forceSamsung", settings.forceSamsung)
            .putBoolean("forceNonMainUser", settings.forceNonMainUser)
            .putBoolean("emulateCsc", settings.emulateCsc).commit()) {
            "Could not save warning developer settings"
        }
    }
}
