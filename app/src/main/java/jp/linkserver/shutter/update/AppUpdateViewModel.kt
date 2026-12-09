package jp.linkserver.shutter.update

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import jp.linkserver.goldy.*
import jp.linkserver.shutter.installedAppVersionName
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Process-owned settings writes survive the Activity or ViewModel that submitted them. */
internal class AppUpdateSession(
    application: Application,
    private val preferences: AppUpdatePreferences = AppUpdatePreferences(application),
    private val store: UpdateStateStore = UpdateStateStores.preferences(application, UPDATE_REPOSITORY),
    private val engine: Goldy = Goldy.create(application, GoldyConfig(UPDATE_REPOSITORY, UPDATE_POLICY,
        initialOptions = preferences.options, userAgent = "ShutUp/${installedAppVersionName(application)}"), store)
) {
    companion object {
        @Volatile private var instance: AppUpdateSession? = null
        fun get(app: Application): AppUpdateSession = instance ?: synchronized(this) {
            instance ?: AppUpdateSession(app).also { instance = it }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = Mutex()
    private var initialized = false
    private var appliedOptions: RuntimeOptions? = null
    private val ready = MutableStateFlow(false)
    private val failure = MutableStateFlow<CheckOutcome.Failure?>(null)
    private var saved = preferences.developerSettings
    private val requested = MutableStateFlow(saved)
    val developerSettings = requested.asStateFlow()
    val state = combine(engine.state, ready, failure) { current, initialized, error ->
        if (!initialized) GoldyState(lastOutcome = error)
        else if (error != null) current.copy(lastOutcome = error) else current
    }.stateIn(scope, SharingStarted.Eagerly, GoldyState())

    // Only the latest complete settings snapshot needs to be written.
    private val changes = Channel<Unit>(Channel.CONFLATED)
    init {
        scope.launch {
            for (change in changes) prepare(onlyIfDirty = true)
        }
        changes.trySend(Unit)
    }

    private suspend fun prepare(onlyIfDirty: Boolean = false): Boolean = gate.withLock {
        if (onlyIfDirty && ready.value && requested.value == saved) return@withLock true
        try {
            if (!initialized) {
                preferences.migrate(store)
                engine.restoreCachedState()
                if (preferences.hiddenBannerTag?.equals(engine.state.value.notificationUpdate?.release?.tag, true) == true)
                    engine.hideBanner()
                initialized = true
            }
            while (true) {
                val next = requested.value
                if (next == saved) break
                try {
                    withContext(Dispatchers.IO) { preferences.saveDeveloperSettings(next) }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    requested.compareAndSet(next, saved)
                    throw error
                }
                saved = next
            }
            val options = preferences.optionsFor(saved)
            if (options != appliedOptions) {
                engine.updateOptions(options)
                appliedOptions = options
            }
            failure.value = null
            ready.value = true
            true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failure.value = CheckOutcome.Failure(GoldyError.Storage)
            false
        }
    }

    fun edit(transform: (UpdateDeveloperSettings) -> UpdateDeveloperSettings) {
        if (!requested.value.available) return
        requested.update(transform)
        changes.trySend(Unit)
    }

    suspend fun check(trigger: CheckTrigger): CheckOutcome {
        if (!prepare()) return CheckOutcome.Failure(GoldyError.Storage)
        val result = engine.check(trigger)
        if (!prepare()) return CheckOutcome.Failure(GoldyError.Storage)
        return when (result) {
            is CheckOutcome.Failure, is CheckOutcome.Throttled, CheckOutcome.Disabled -> result
            else -> engine.state.value.lastOutcome ?: result
        }
    }

    fun hideBanner() = command {
        val tag = engine.state.value.notificationUpdate?.release?.tag
        engine.hideBanner()
        withContext(Dispatchers.IO) { preferences.rememberHiddenBanner(tag) }
    }
    fun ignoreVersion(tag: String) = command { engine.ignoreVersion(tag) }
    private fun command(action: suspend () -> Unit) {
        scope.launch {
            try { if (prepare()) action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failure.value = CheckOutcome.Failure(GoldyError.Storage) }
        }
    }
}

internal class AppUpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val session = AppUpdateSession.get(application)
    val developerSettings = session.developerSettings
    val state = session.state
    fun checkForUpdates(force: Boolean = false) {
        viewModelScope.launch { session.check(if (force) CheckTrigger.Manual else CheckTrigger.Automatic) }
    }
    suspend fun checkManually() = session.check(CheckTrigger.Manual)
    fun setIgnoreVersionComparison(enabled: Boolean) = session.edit { it.copy(ignoreVersionComparison = enabled) }
    fun setIgnoreInterval(enabled: Boolean) = session.edit { it.copy(ignoreInterval = enabled) }
    fun setIgnoreIgnoredVersions(enabled: Boolean) = session.edit { it.copy(ignoreIgnoredVersions = enabled) }
    fun setCurrentVersionOverride(value: String) = session.edit { it.copy(currentVersionOverride = value.trim()) }
    fun hideBanner() = session.hideBanner()
    fun ignoreVersion(tag: String) = session.ignoreVersion(tag)
}
