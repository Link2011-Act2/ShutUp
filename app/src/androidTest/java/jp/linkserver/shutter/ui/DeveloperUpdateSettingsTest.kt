package jp.linkserver.shutter.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import jp.linkserver.shutter.*
import jp.linkserver.shutter.R
import jp.linkserver.shutter.update.*
import jp.linkserver.goldy.*
import jp.linkserver.shutter.GitHubRelease
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class DeveloperUpdateSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = compose.activity.getString(id)

    @Test fun optionsPersistIndependentlyAndCachedSameVersionFollowsTheToggle() = runBlocking {
        val prefs = context.getSharedPreferences("developer_updates_persistence_test", 0)
        prefs.edit().clear().commit()
        try {
            val installed = installedAppVersionName(context)
            assertTrue(installed.contains("IntDev"))
            val host = AppUpdatePreferences(context, prefs, prefs, installed)
            val release = testUpdate("v$installed", withApk = true).release
            val state = InMemoryUpdateStateStore()
            var calls = 0
            fun engine() = Goldy.createWithSource(context, GoldyConfig(UPDATE_REPOSITORY, UPDATE_POLICY,
                initialOptions = host.options), { calls++; ReleaseCatalog(listOf(release)) }, state)
            assertEquals(UpdateDeveloperSettings(available = true), host.developerSettings)
            assertEquals(CheckOutcome.UpToDate, engine().check())
            host.saveDeveloperSettings(host.developerSettings.copy(ignoreVersionComparison = true))
            val restarted = AppUpdatePreferences(context, prefs, prefs, installed)
            assertEquals(UpdateDeveloperSettings(true, true, false), restarted.developerSettings)
            val preview = engine()
            assertTrue(preview.check() is CheckOutcome.Available)
            val cachedCalls = calls
            assertTrue(engine().check() is CheckOutcome.Available)
            assertEquals(cachedCalls, calls)
            host.saveDeveloperSettings(host.developerSettings.copy(ignoreInterval = true))
            engine().check()
            assertEquals(cachedCalls + 1, calls)
            host.saveDeveloperSettings(host.developerSettings.copy(ignoreVersionComparison = false))
            assertEquals(CheckOutcome.UpToDate, engine().check())
            host.saveDeveloperSettings(host.developerSettings.copy(ignoreInterval = false))
            val before = calls
            assertEquals(CheckOutcome.UpToDate, engine().check())
            assertEquals(before, calls)
        } finally { prefs.edit().clear().commit() }
    }

    @Test fun nonIntDevPreferencesIgnoreStoredOverridesAndRejectWrites() {
        val prefs = context.getSharedPreferences("developer_updates_channel_test", 0)
        prefs.edit().clear().commit()
        try {
            prefs.edit().putBoolean("dev_ignore_version_comparison", true)
                .putBoolean("dev_ignore_update_interval", true).commit()
            for (version in listOf("1.0.0", "1.0.0-Release", "1.0.0-Stable", "1.0.0-Beta", "1.0.0-Release+intdev", "2.0.0-Stable-IntDev")) {
                val store = AppUpdatePreferences(context, prefs, prefs, version)
                assertEquals(UpdateDeveloperSettings(), store.developerSettings)
                store.saveDeveloperSettings(store.developerSettings.copy(ignoreInterval = false))
                store.saveDeveloperSettings(store.developerSettings.copy(ignoreVersionComparison = false))
                assertTrue(prefs.getBoolean("dev_ignore_update_interval", false))
                assertTrue(prefs.getBoolean("dev_ignore_version_comparison", false))
            }
        } finally { prefs.edit().clear().commit() }
    }

    @Test fun developerSelectionUsesPublicationTimeAndAcceptsUnversionedReleaseTags() {
        val json = """[
          {"tag_name":"v9.0.0","html_url":"${AppLinks.REPOSITORY}/releases/tag/v9.0.0","published_at":"2026-01-01T00:00:00Z"},
          {"tag_name":"test-update","html_url":"${AppLinks.REPOSITORY}/releases/tag/test-update","published_at":"2026-02-01T00:00:00Z"},
          {"tag_name":"draft","html_url":"${AppLinks.REPOSITORY}/releases/tag/draft","draft":true,"published_at":"2026-03-01T00:00:00Z"},
          {"tag_name":"external","html_url":"https://example.com/releases/tag/external","published_at":"2026-04-01T00:00:00Z"}
        ]"""
        assertEquals(listOf("v9.0.0"), parseGitHubReleases(json).map { it.tag })
        val releases = parseGitHubReleases(json, allowUnversionedTags = true)
        assertEquals(2, releases.size)
        val update = selectReleaseUpdate(releases, "10.0.0-IntDev", true)!!
        assertEquals("test-update", update.tag)
        assertTrue(update.publishedAt > releases.first().publishedAt)
        assertEquals(update, decodeUpdate(encodeUpdate(update)))
        assertNull(selectReleaseUpdate(releases, "10.0.0-Beta", true))
    }

    @Test fun developerTogglesWorkThroughSettingsAndDisappearInOtherChannels() {
        val prefs = context.getSharedPreferences("developer_updates_ui_test", 0)
        prefs.edit().clear().commit()
        try {
            val store = AppUpdatePreferences(context, prefs, prefs, "1.0.0-IntDev")
            val settings = MutableStateFlow(store.developerSettings)
            val warnings = MutableStateFlow(WarningDeveloperSettings())
            fun checkSubscriptions(expected: Int) = compose.runOnIdle {
                assertEquals(expected, settings.subscriptionCount.value)
                assertEquals(expected, warnings.subscriptionCount.value)
            }
            compose.setContent {
                ShutterTheme {
                    ShutterNavigation(ShutterUiState(), {}, {}, {}, {}, developerSettings = settings,
                        warningDeveloperSettings = warnings,
                        onIgnoreVersionComparisonChange = { store.saveDeveloperSettings(store.developerSettings.copy(ignoreVersionComparison = it)); settings.value = store.developerSettings },
                        onIgnoreIntervalChange = { store.saveDeveloperSettings(store.developerSettings.copy(ignoreInterval = it)); settings.value = store.developerSettings })
                }
            }
            checkSubscriptions(0)
            compose.onNodeWithContentDescription(text(R.string.settings_title)).performClick()
            checkSubscriptions(1)
            compose.onNodeWithText(text(R.string.developer_ignore_version_title)).performScrollTo()
                .assertIsOff().performClick().assertIsOn()
            compose.onNodeWithText(text(R.string.developer_ignore_interval_title)).performScrollTo()
                .assertIsOff().performClick().assertIsOn()
            assertEquals(UpdateDeveloperSettings(true, true, true),
                AppUpdatePreferences(context, prefs, prefs, "1.0.0-IntDev").developerSettings)
            compose.waitForIdle()
            val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            val directory = File(context.getExternalFilesDir(null), "developer-updates").apply { mkdirs() }
            File(directory, "settings.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
            checkSubscriptions(0)
            compose.onNodeWithContentDescription(text(R.string.settings_title)).performClick()
            checkSubscriptions(1)
            compose.onNodeWithText(text(R.string.developer_ignore_version_title)).performScrollTo().assertIsOn()
            compose.runOnIdle { settings.value = AppUpdatePreferences(context, prefs, prefs, "1.0.0-Beta").developerSettings }
            compose.onNodeWithText(text(R.string.settings_developer)).assertDoesNotExist()
            compose.onNodeWithText(text(R.string.developer_ignore_version_title)).assertDoesNotExist()
            compose.onNodeWithText(text(R.string.developer_ignore_interval_title)).assertDoesNotExist()
        } finally { prefs.edit().clear().commit() }
    }
}
