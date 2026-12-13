package jp.linkserver.shutter.update

import jp.linkserver.goldy.GitHubAsset
import jp.linkserver.goldy.GitHubRelease
import jp.linkserver.goldy.UpdateCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferIdentityTest {
    private val asset = GitHubAsset(42, "test.apk", "https://example.org/test.apk", 884, null)
    private val release = GitHubRelease(123, "版1", "ShutUp", "Notes", "https://example.org/版1",
        false, null, listOf(asset))

    @Test fun matchesStoredUtf8AndNullFieldEncodings() {
        assertNull(transferIdentity(null))
        assertEquals("b4cafe44ab7e21c03836ed06a6088231f58917bf7bbdc0dc17bf0f7bf2374861",
            transferIdentity(UpdateCandidate(release.copy(assets = emptyList()))))
        assertEquals("421f22320d60bd20385e4f38668370aaa83464230f1fc1e25dd835ef8c10f3ed",
            transferIdentity(UpdateCandidate(release)))
    }

    @Test fun anotherAssetWithTheSameTagCannotBorrowTransferState() {
        val identity = transferIdentity(UpdateCandidate(release))
        assertEquals(identity, transferIdentity(UpdateCandidate(release.copy(notes = "Updated notes"))))
        assertNotEquals(identity, transferIdentity(UpdateCandidate(release.copy(id = 124))))
        for (other in listOf(asset.copy(id = 43), asset.copy(size = 885),
            asset.copy(downloadUrl = "https://example.org/other.apk"), asset.copy(digest = "sha256:" + "a".repeat(64)))) {
            assertNotEquals(identity, transferIdentity(UpdateCandidate(release.copy(assets = listOf(other)))))
        }
    }
}
