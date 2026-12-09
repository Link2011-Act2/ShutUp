package jp.linkserver.shutter.update

import jp.linkserver.goldy.*
import jp.linkserver.shutter.*
import jp.linkserver.shutter.GitHubRelease as LegacyGitHubRelease
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class GoldyMigrationTest {
    private fun release(
        id: Long,
        tag: String,
        prerelease: Boolean = false,
        publishedAt: Long = id * 100,
        assets: List<GitHubAsset> = listOf(
            GitHubAsset(
                id * 10,
                "shutup_${tag.lowercase().replace(".", "").replace("-", "")}.apk",
                "${AppLinks.REPOSITORY}/releases/download/$tag/shutup_${tag.lowercase().replace(".", "").replace("-", "")}.apk",
                1024,
                null
            )
        )
    ) = jp.linkserver.goldy.GitHubRelease(
        id = id,
        tag = tag,
        notes = "notes-$tag",
        url = "${AppLinks.REPOSITORY}/releases/tag/$tag",
        prerelease = prerelease,
        publishedAt = Instant.ofEpochMilli(publishedAt),
        assets = assets
    )

    @Test fun unifiedPolicyUsesInstalledTrackHighestPreviewAndHostApkSelection() {
        assertEquals(ChannelPolicy.InstalledTrack, UPDATE_POLICY.channels)
        assertEquals(ReleaseFeed.ListReleases(), UPDATE_POLICY.feed)
        assertSame(VersionPolicies.Common, UPDATE_POLICY.versions)
        assertSame(UPDATE_APK_SELECTION, UPDATE_POLICY.apkSelection)

        val releases = listOf(
            release(1, "v1.1.0-Release", publishedAt = 100),
            release(2, "v1.2.0-Stable", publishedAt = 150),
            release(3, "v1.2.0-Release", publishedAt = 200),
            release(4, "v1.3.0-RC1", prerelease = true, publishedAt = 300),
            release(5, "v1.4.0-IntDev", prerelease = true, publishedAt = 400)
        )
        // Release track never receives RC or IntDev and deduplicates equivalent intermediate releases.
        val stable = ReleaseSelector.select(
            ReleaseCatalog(releases),
            InstalledVersion("1.0.0-Release", 1),
            UPDATE_POLICY
        ) as CheckOutcome.Available
        assertEquals("v1.2.0-Release", stable.update.release.tag)
        assertEquals(listOf("v1.1.0-Release"), stable.update.intermediateReleases.map { it.tag })

        // Beta promotes to RC; IntDev preview picks highest version rather than most recent older release.
        val betaToRc = ReleaseSelector.select(
            ReleaseCatalog(releases),
            InstalledVersion("1.2.0-Beta1", 1),
            UPDATE_POLICY
        ) as CheckOutcome.Available
        assertEquals("v1.3.0-RC1", betaToRc.update.release.tag)

        val preview = ReleaseSelector.select(
            ReleaseCatalog(listOf(release(1, "v2.0.0-Release", publishedAt = 100), release(2, "v1.0.0-Release", publishedAt = 999))),
            InstalledVersion("3.0.0-IntDev", 1),
            UPDATE_POLICY,
            RuntimeOptions(developer = DeveloperOptions(ignoreVersionComparison = true))
        ) as CheckOutcome.Available
        assertEquals("v2.0.0-Release", preview.update.release.tag)
        assertTrue(preview.update.intermediateReleases.isEmpty())
    }

    @Test fun hostApkSelectionPrefersShutupPrefixAndReportsMissingOrAmbiguousApk() {
        val noApk = release(1, "v2.0.0-Release", assets = emptyList())
        assertTrue(
            ReleaseSelector.select(ReleaseCatalog(listOf(noApk)), InstalledVersion("1.0.0-Release", 1), UPDATE_POLICY)
                is CheckOutcome.NoCompatibleApk
        )
        val sole = release(2, "v2.0.0-Release", assets = listOf(
            GitHubAsset(1, "custom.apk", "${AppLinks.REPOSITORY}/releases/download/v2.0.0-Release/custom.apk", 10, null)
        ))
        assertEquals("custom.apk", UPDATE_APK_SELECTION.select(sole)?.name)

        val multi = release(3, "v2.0.0-Release", assets = listOf(
            GitHubAsset(1, "other.apk", "${AppLinks.REPOSITORY}/releases/download/v2.0.0-Release/other.apk", 10, null),
            GitHubAsset(2, "shutup_v200release.apk", "${AppLinks.REPOSITORY}/releases/download/v2.0.0-Release/shutup_v200release.apk", 10, null)
        ))
        assertEquals("shutup_v200release.apk", UPDATE_APK_SELECTION.select(multi)?.name)

        val ambiguous = release(4, "v2.0.0-Release", assets = listOf(
            GitHubAsset(1, "shutup_arm64.apk", "${AppLinks.REPOSITORY}/releases/download/v2.0.0-Release/shutup_arm64.apk", 10, null),
            GitHubAsset(2, "shutup_x86.apk", "${AppLinks.REPOSITORY}/releases/download/v2.0.0-Release/shutup_x86.apk", 10, null)
        ))
        assertNull(UPDATE_APK_SELECTION.select(ambiguous))
        assertEquals(
            CheckOutcome.NoCompatibleApk(ambiguous, ApkSelectionFailure.AmbiguousApkAssets),
            ReleaseSelector.select(ReleaseCatalog(listOf(ambiguous)), InstalledVersion("1.0.0-Release", 1), UPDATE_POLICY)
        )
    }

    @Test fun hostPresentationRetainsChosenApkDigestAndIntermediateNotes() {
        val release = LegacyGitHubRelease("v2.0.0", "Latest", "${AppLinks.REPOSITORY}/releases/tag/v2.0.0",
            apkName = "ShutUp.apk", apkUrl = "${AppLinks.REPOSITORY}/releases/download/v2.0.0/ShutUp.apk",
            apkSha256 = "a".repeat(64), intermediateNotes = listOf(ReleaseNote("v1.5.0", "Earlier")))
        val candidate = release.toGoldyCandidate()
        assertEquals(release.apkUrl, candidate.release.assets.single().downloadUrl)
        assertEquals("sha256:${release.apkSha256}", candidate.release.assets.single().digest)
        assertEquals("Earlier", candidate.intermediateReleases.single().notes)
        assertEquals(release.copy(intermediateNotes = emptyList()), candidate.release.toShutUpRelease())
    }
}
