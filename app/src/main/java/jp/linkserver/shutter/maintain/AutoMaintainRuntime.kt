package jp.linkserver.shutter.maintain

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import jp.linkserver.shutter.GalaxyControlPreferences
import jp.linkserver.shutter.ForceUse
import jp.linkserver.shutter.CscEmulation
import jp.linkserver.shutter.ShutterChangeStore
import jp.linkserver.shutter.ShutterJournal
import jp.linkserver.shutter.AppEnvironment
import jp.linkserver.shutter.AppUserEnvironment
import jp.linkserver.shutter.ReleasePermit
import jp.linkserver.shutter.SamsungUserWarning
import jp.linkserver.shutter.SamsungUserWarningPreferences
import jp.linkserver.shutter.WarningDeveloperPreferences
import jp.linkserver.shutter.WarningDeveloperSettings
import jp.linkserver.shutter.ShizukuAudioPolicy
import jp.linkserver.shutter.ShutterJournalFile
import jp.linkserver.shutter.ShutterSnapshot
import jp.linkserver.shutter.ShutterSound
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku

/** Application-owned listener, independent of any Activity/ViewModel or Worker lifetime. */
internal class AutoMaintainRuntime private constructor(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val controlSettingsChanges = Mutex()
    private val actualEnvironment = AppUserEnvironment.current()
    private val warningDeveloperPreferences = WarningDeveloperPreferences(app)
    private val mutableWarningDeveloperSettings = MutableStateFlow(warningDeveloperPreferences.load())
    val warningDeveloperSettings = mutableWarningDeveloperSettings.asStateFlow()
    private val mutableEnvironment = MutableStateFlow(warningDeveloperSettings.value.environment(actualEnvironment))
    val environment = mutableEnvironment.asStateFlow()
    private val galaxyPreferences = GalaxyControlPreferences(app, samsung = { environment.value.samsung })
    private val mutableGalaxySettings = MutableStateFlow(galaxyPreferences.load())
    val galaxySettings = mutableGalaxySettings.asStateFlow()
    private val realJournal by lazy { ShutterJournalFile(app) }
    private val cscEmulation by lazy { CscEmulation.create(app) }
    private val emulatingCsc get() = warningDeveloperSettings.value.emulatesCsc && !galaxySettings.value.forceAudioPolicy
    private val journal = object : ShutterChangeStore {
        private fun selected(): ShutterChangeStore = if (emulatingCsc) cscEmulation else realJournal
        override fun load() = selected().load()
        override fun save(journal: ShutterJournal) = selected().save(journal)
    }
    private fun warning(settings: WarningDeveloperSettings, selected: AppEnvironment = environment.value) =
        SamsungUserWarning(selected.recognized,
            if (settings.simulated) warningDeveloperPreferences.simulationConsent else SamsungUserWarningPreferences(app))
    private val mutableUserWarning = MutableStateFlow(warning(warningDeveloperSettings.value))
    val userWarningState = mutableUserWarning.asStateFlow()
    val userWarning get() = userWarningState.value
    private val realPreferences = AutoMaintainPreferences(app)
    private val simulatedStore by lazy { app.getSharedPreferences("developer_csc_maintenance", Context.MODE_PRIVATE) }
    private val simulatedPreferences by lazy { AutoMaintainPreferences(app, simulatedStore) }
    private val preferences = object : AutoMaintainStore {
        private fun selected() = if (emulatingCsc) simulatedPreferences else realPreferences
        override fun load() = selected().load()
        override fun save(state: AutoMaintainState) = selected().save(state)
    }
    private val mutableSnapshot = MutableStateFlow<ShutterSnapshot?>(null)
    val snapshot = mutableSnapshot.asStateFlow()
    private val initialMaintenance = preferences.load()
    val controller = AutoMaintainController(preferences,
        ShizukuAudioPolicy.shutterConnector(app, journal, initialMaintenance.armed, { environment.value },
            forceAudioPolicy = { galaxySettings.value.forceAudioPolicy },
            emulatedDevice = { if (emulatingCsc) cscEmulation.device else null }) {
            val changed = mutableSnapshot.value != it
            mutableSnapshot.value = it
            ShutterSound.sync(app, it, changed)
        }, releaseAuthorization = userWarning, initialState = initialMaintenance)
    private val statusQuery = PolicyQuery(scope) { controller.query() }
    private val realOffer = AutoMaintainOfferPreferences(app)
    private val simulatedOffer by lazy { AutoMaintainOfferPreferences(app, simulatedStore) }
    val offer = AutoMaintainOffer(object : AutoMaintainOfferStore {
        private fun selected() = if (emulatingCsc) simulatedOffer else realOffer
        override fun load() = selected().load()
        override fun save(stage: AutoMaintainOfferStage) = selected().save(stage)
    })
    private val scheduler by lazy { AutoMaintainScheduler(app) }
    private var initialized = false
    private var listening = false
    private var automatic: Job? = null
    private val received = Shizuku.OnBinderReceivedListener { checkNow() }
    private val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> checkNow() }

    fun initialize() {
        if (initialized) return
        initialized = true
        // The shared query and connection can outlive every Activity, including tile-only use.
        Shizuku.addBinderDeadListener {
            statusQuery.disconnected()
            ShizukuAudioPolicy.binderDied()
            controller.disconnected()
            automatic?.cancel()
            automatic = null
            mutableSnapshot.value = null
        }
        reconcile()
        checkNow()
    }
    suspend fun setWarningDeveloperSettings(settings: WarningDeveloperSettings) = controlSettingsChanges.withLock {
        if (!warningDeveloperSettings.value.available || settings == warningDeveloperSettings.value) return@withLock
        val changesEmulation = settings.emulatesCsc != warningDeveloperSettings.value.emulatesCsc
        val changesMethod = changesEmulation || settings.environment(actualEnvironment).samsung != environment.value.samsung
        val apply = {
            warningDeveloperPreferences.save(settings)
            val saved = warningDeveloperPreferences.load()
            val selected = saved.environment(actualEnvironment)
            val next = warning(saved, selected)
            try { controller.updateReleaseAuthorization(next) }
            finally {
                mutableEnvironment.value = selected
                mutableGalaxySettings.value = galaxyPreferences.load()
                mutableUserWarning.value = next
                mutableWarningDeveloperSettings.value = saved
                if (changesEmulation) offer.reload()
                if (changesMethod) {
                    statusQuery.invalidate()
                    mutableSnapshot.value = null
                }
            }
        }
        try {
            withContext(Dispatchers.IO) {
                if (changesMethod) controller.updateControlMethod(journal, resetMaintenance = changesEmulation, update = apply) else apply()
            }
        } finally { withContext(NonCancellable + Dispatchers.Main.immediate) { reconcile() } }
    }
    suspend fun setGalaxyAudioPolicy(enabled: Boolean) = controlSettingsChanges.withLock {
        if (!galaxySettings.value.available || galaxySettings.value.forceAudioPolicy == enabled) return@withLock
        try {
            withContext(Dispatchers.IO) {
                controller.updateControlMethod(journal, resetMaintenance = warningDeveloperSettings.value.emulatesCsc) {
                    galaxyPreferences.save(enabled)
                    mutableGalaxySettings.value = galaxyPreferences.load()
                    if (warningDeveloperSettings.value.emulatesCsc) offer.reload()
                    statusQuery.invalidate()
                    mutableSnapshot.value = null
                }
            }
        } finally { withContext(NonCancellable + Dispatchers.Main.immediate) { reconcile() } }
    }
    fun setEnabled(enabled: Boolean) {
        try { controller.setEnabled(enabled) } finally { reconcile() }
        if (enabled) checkNow()
        offer.finish()
    }
    fun respondToOffer(maintain: Boolean) {
        // A manual restoration wins even if saving the offer's dismissal failed.
        if (maintain && !controller.state.value.armed) {
            offer.finish()
            return
        }
        offer.respond(maintain) { setEnabled(true) }
    }
    private fun reconcile() {
        val enabled = controller.state.value.enabled
        scheduler.reconcile(enabled)
        if (enabled && !listening) {
            listening = true
            // Initialization and explicit enabling already call checkNow().
            Shizuku.addBinderReceivedListener(received, main)
            Shizuku.addRequestPermissionResultListener(permission)
        } else if (!enabled && listening) {
            listening = false
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeRequestPermissionResultListener(permission)
            automatic?.cancel()
            automatic = null
        }
    }
    fun checkNow() {
        if (!controller.state.value.active || automatic?.isActive == true) return
        automatic = scope.launch {
            try { withTimeout(12_000) { withContext(Dispatchers.IO) { controller.maintain() } } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Log.w("AutoMaintain", "Automatic recovery deferred", error) }
        }
    }
    fun manual(action: ManualAction, releasePermit: ReleasePermit? = null, callback: (Result<Int>) -> Unit) {
        val request = try { controller.requestManual(action, releasePermit) }
        catch (error: Exception) { callback(Result.failure(error)); return }
        updateOffer { offer.manualRequested(action) }
        automatic?.cancel()
        scope.launch {
            val deviceDefault = withContext(Dispatchers.IO) { ForceUse.deviceDefault() }
            val result = policyResult { controller.performManual(request, deviceDefault) }
            if (snapshot.value?.hasChange != false) updateOffer {
                offer.manualFinished(action, result, snapshot.value?.baseline ?: deviceDefault, controller.state.value)
            }
            callback(result)
        }
    }
    fun query(callback: (Result<Int>) -> Unit) {
        scope.launch { callback(statusQuery.await()) }
    }
    private fun updateOffer(block: () -> Unit) {
        runCatching(block).onFailure { Log.w("AutoMaintain", "Could not save first-release offer", it) }
    }
    private suspend fun policyResult(block: suspend () -> Int): Result<Int> = try {
        Result.success(withContext(Dispatchers.IO) { block() })
    } catch (timeout: TimeoutCancellationException) { Result.failure(timeout) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { Result.failure(error) }

    /** Worker awaits directly; it never launches a callback in the application scope. */
    suspend fun checkFromWorker(): MaintainResult {
        currentCoroutineContext().ensureActive()
        if (!controller.state.value.active) return MaintainResult.INACTIVE
        return withContext(Dispatchers.IO) { controller.maintain() }
    }
    companion object {
        @Volatile private var instance: AutoMaintainRuntime? = null
        fun get(context: Context): AutoMaintainRuntime = instance ?: synchronized(this) {
            instance ?: AutoMaintainRuntime(context).also { instance = it }
        }
    }
}
