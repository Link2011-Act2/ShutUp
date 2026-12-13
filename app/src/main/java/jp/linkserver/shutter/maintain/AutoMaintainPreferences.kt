package jp.linkserver.shutter.maintain

import android.content.Context
import android.content.SharedPreferences

internal class AutoMaintainPreferences(
    context: Context,
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences("auto_maintain", Context.MODE_PRIVATE)
) : AutoMaintainStore {
    private var lastCommitted: AutoMaintainState? = null

    override fun load() = AutoMaintainState(
        prefs.getBoolean("autoMaintainEnabled", false),
        prefs.getBoolean("autoMaintainArmed", false)
    )
    override fun save(state: AutoMaintainState) {
        // A failed commit can still change SharedPreferences in memory. Only trust
        // a successful commit to this particular (real or simulated) store.
        if (lastCommitted == state && load() == state) return
        lastCommitted = null
        check(prefs.edit().putBoolean("autoMaintainEnabled", state.enabled)
            .putBoolean("autoMaintainArmed", state.armed).commit()) { "Could not save auto-maintain settings" }
        lastCommitted = state
    }
}

internal class AutoMaintainOfferPreferences(
    context: Context,
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences("auto_maintain", Context.MODE_PRIVATE)
) : AutoMaintainOfferStore {
    override fun load(): AutoMaintainOfferStage {
        val saved = prefs.getString("autoMaintainReleaseOffer", AutoMaintainOfferStage.READY.name)
        return AutoMaintainOfferStage.entries.firstOrNull { it.name == saved } ?: AutoMaintainOfferStage.HANDLED
    }
    override fun save(stage: AutoMaintainOfferStage) {
        check(prefs.edit().putString("autoMaintainReleaseOffer", stage.name).commit()) {
            "Could not save auto-maintain offer"
        }
    }
}
