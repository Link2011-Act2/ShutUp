package jp.linkserver.shutter.update

import androidx.test.platform.app.InstrumentationRegistry
import jp.linkserver.goldy.*
import jp.linkserver.shutter.ui.testUpdate
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UpdatePreferencesMigrationTest {
    @Test fun legacyTransferCanBeResumedWithUnknownHistoryCompleteness() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as android.app.Application
        val original = selfApkCandidate(app)
        val snapshot = org.json.JSONObject(UpdateTransferSnapshot.encode(original))
        snapshot.remove("catalogComplete")
        assertEquals(original.copy(catalogComplete = false), UpdateTransferSnapshot.decode(snapshot.toString()))
        for (complete in listOf(false, true)) {
            val candidate = original.copy(catalogComplete = complete)
            assertEquals(candidate, UpdateTransferSnapshot.decode(UpdateTransferSnapshot.encode(candidate)))
        }
    }

    @Test fun failedDiskWriteRestoresSettingsAndLaterInputCanBeSaved() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val disk = app.getSharedPreferences("failed_update_settings", 0)
        disk.edit().clear().commit()
        var failOnce = true
        val faulty = object : android.content.SharedPreferences by disk {
            override fun edit(): android.content.SharedPreferences.Editor {
                val editor = disk.edit()
                return object : android.content.SharedPreferences.Editor by editor {
                    override fun commit(): Boolean {
                        val committed = editor.commit()
                        if (failOnce) { failOnce = false; return false }
                        return committed
                    }
                }
            }
        }
        try {
            val prefs = AppUpdatePreferences(app, disk, faulty, "1.0-IntDev")
            val original = prefs.developerSettings
            val changed = original.copy(currentVersionOverride = "3.0", ignoreInterval = true)
            try { prefs.saveDeveloperSettings(changed); fail("Write failure must be reported") }
            catch (_: IllegalStateException) { }
            assertEquals(original, prefs.developerSettings)
            prefs.saveDeveloperSettings(changed)
            assertEquals(changed, prefs.developerSettings)
        } finally { disk.edit().clear().commit() }
    }

    @Test fun rapidEditsAreSavedTogetherBeforeManualCheckAndLaterEditsWinDuringFetch() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as android.app.Application
        val target = app.getSharedPreferences("update_rapid_edits", 0)
        target.edit().clear().commit()
        try {
            val prefs = AppUpdatePreferences(app, target, target, "1.0-IntDev")
            val store = InMemoryUpdateStateStore()
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val resume = kotlinx.coroutines.CompletableDeferred<Unit>()
            val engine = Goldy.createWithSource(app, GoldyConfig(UPDATE_REPOSITORY, UPDATE_POLICY), {
                entered.complete(Unit)
                resume.await()
                ReleaseCatalog(listOf(testUpdate(withApk = true).release))
            }, store)
            val session = AppUpdateSession(app, prefs, store, engine)
            repeat(150) { index -> session.edit { it.copy(currentVersionOverride = index.toString()) } }
            session.edit { it.copy(ignoreInterval = true) }
            session.edit { it.copy(ignoreIgnoredVersions = true) }
            val checking = async { session.check(CheckTrigger.Manual) }
            kotlinx.coroutines.withTimeout(10000) { entered.await() }
            assertEquals("149", prefs.developerSettings.currentVersionOverride)
            assertTrue(prefs.developerSettings.ignoreInterval)
            assertTrue(prefs.developerSettings.ignoreIgnoredVersions)
            session.edit { it.copy(currentVersionOverride = "1.0") }
            kotlinx.coroutines.withTimeout(10000) {
                while (prefs.developerSettings.currentVersionOverride != "1.0") kotlinx.coroutines.delay(10)
            }
            resume.complete(Unit)
            assertTrue(checking.await() is CheckOutcome.Available)
            assertEquals(prefs.developerSettings, session.developerSettings.value)
        } finally { target.edit().clear().commit() }
    }

    @Test fun failedGoldWriteDoesNotCommitMigrationAndRetryPreservesAllFlags() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val old = context.getSharedPreferences("migration_failure_old", 0)
        val target = context.getSharedPreferences("migration_failure_new", 0)
        old.edit().clear().putString("dismissed_tag", "V2.0.0-BETA2").putString("cached_update", "original-json")
            .putBoolean("automatic_checks_enabled", false).putBoolean("notifications_enabled", false)
            .putBoolean("dev_ignore_version_comparison", true).putBoolean("dev_ignore_update_interval", true).commit()
        target.edit().clear().commit()
        try {
            var broken = true
            var saved = StoredUpdateState(ignoredTags = setOf("v1"))
            val store = object : UpdateStateStore {
                override suspend fun read() = saved
                override suspend fun write(state: StoredUpdateState) { if (broken) error("disk unavailable"); saved = state }
            }
            val host = AppUpdatePreferences(context, old, target, "1.1.1-IntDev")
            try { host.migrate(store); fail("Storage failure must propagate") } catch (_: IllegalStateException) { }
            assertFalse(target.getBoolean("migration_v1", false))
            broken = false
            host.migrate(store); host.migrate(store)
            assertEquals(setOf("v1", "v2.0.0-beta2"), saved.ignoredTags)
            assertFalse(host.options.automaticChecksEnabled)
            assertFalse(host.options.notificationsEnabled)
            assertTrue(host.developerSettings.ignoreVersionComparison)
            assertTrue(host.developerSettings.ignoreInterval)
            assertEquals("original-json", old.getString("cached_update", null))
            val restarted = AppUpdatePreferences(context, old, target, "1.1.1-IntDev")
            assertEquals(host.options, restarted.options)
            var calls = 0
            val engine = Goldy.createWithSource(context, GoldyConfig(UPDATE_REPOSITORY, UPDATE_POLICY,
                initialOptions = restarted.options), { calls++; ReleaseCatalog(listOf(testUpdate(withApk = true).release)) }, store)
            assertEquals(CheckOutcome.Disabled, engine.check())
            assertEquals(0, calls)
            assertTrue(engine.check(CheckTrigger.Manual) is CheckOutcome.Available)
            assertEquals(1, calls)
            assertNotNull(engine.state.value.availableUpdate)
            assertNull(engine.state.value.notificationUpdate)
        } finally { old.edit().clear().commit(); target.edit().clear().commit() }
    }
}
