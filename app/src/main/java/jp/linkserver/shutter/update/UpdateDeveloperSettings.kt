package jp.linkserver.shutter.update

import jp.linkserver.goldy.ReleaseChannel
import jp.linkserver.goldy.VersionPolicies

internal data class UpdateDeveloperSettings(
    val available: Boolean = false,
    val ignoreVersionComparison: Boolean = false,
    val ignoreInterval: Boolean = false,
    val ignoreIgnoredVersions: Boolean = false,
    val currentVersionOverride: String = ""
)

internal fun isIntDevUpdateBuild(version: String) =
    VersionPolicies.Common.channel(version) == ReleaseChannel.IntDev

internal fun resolveUpdateDeveloperSettings(
    installedVersion: String,
    ignoreVersionComparison: Boolean,
    ignoreInterval: Boolean,
    ignoreIgnoredVersions: Boolean = false,
    currentVersionOverride: String = ""
): UpdateDeveloperSettings = if (isIntDevUpdateBuild(installedVersion)) {
    UpdateDeveloperSettings(
        available = true,
        ignoreVersionComparison = ignoreVersionComparison,
        ignoreInterval = ignoreInterval,
        ignoreIgnoredVersions = ignoreIgnoredVersions,
        currentVersionOverride = currentVersionOverride.trim()
    )
} else UpdateDeveloperSettings()
