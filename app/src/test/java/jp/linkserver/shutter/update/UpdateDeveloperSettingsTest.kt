package jp.linkserver.shutter.update

import org.junit.Assert.*
import org.junit.Test

class UpdateDeveloperSettingsTest {
    @Test fun intDevSettingsDefaultToOffAndCanBeEnabledIndependently() {
        assertEquals(UpdateDeveloperSettings(available = true),
            resolveUpdateDeveloperSettings("1.0.0-IntDev_rev0", false, false))
        assertEquals(UpdateDeveloperSettings(true, true, false, false, ""),
            resolveUpdateDeveloperSettings("1.0.0-IntDev_rev0", true, false))
        assertEquals(UpdateDeveloperSettings(true, false, true, false, ""),
            resolveUpdateDeveloperSettings("1.0.0-IntDev", false, true))
        assertEquals(UpdateDeveloperSettings(true, false, false, true, "0.9.0-IntDev"),
            resolveUpdateDeveloperSettings("1.0.0-intdev", false, false, true, " 0.9.0-IntDev "))
        assertEquals(UpdateDeveloperSettings(true, true, true, true, "0.5.0-Release"),
            resolveUpdateDeveloperSettings("1.0.0-intdev", true, true, true, "0.5.0-Release"))
    }

    @Test fun nonIntDevBuildsDisableEveryCombinationOfSavedSettings() {
        for (version in listOf(
            "1.0.0", "1.0.0-Release", "1.0.0-Stable", "1.0.0-Beta_rev2", "1.0.0-RC", "",
            "1.0-Release+intdev", "1.0.0-Stable-IntDev", "2.0-Release-beta", "1.0.0+internal"
        )) {
            for (comparison in listOf(false, true)) for (interval in listOf(false, true)) {
                assertEquals(
                    version,
                    UpdateDeveloperSettings(),
                    resolveUpdateDeveloperSettings(version, comparison, interval, ignoreIgnoredVersions = true, currentVersionOverride = "0.1.0-IntDev")
                )
            }
        }
    }
}
