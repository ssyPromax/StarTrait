package com.starlens.ar

import com.starlens.ar.update.GitHubAutoUpdater
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAutoUpdaterTest {
    @Test
    fun versionComparisonHandlesStableAndPreRelease() {
        assertTrue(GitHubAutoUpdater.isRemoteNewer("1.2.10", "v1.2.11"))
        assertTrue(GitHubAutoUpdater.isRemoteNewer("1.2.10", "v1.2.11-rc.1"))
        assertFalse(GitHubAutoUpdater.isRemoteNewer("1.2.11", "v1.2.11"))
        assertFalse(GitHubAutoUpdater.isRemoteNewer("1.2.11", "v1.2.10"))

        // Stable release must never treat its own pre-release as newer
        assertFalse(GitHubAutoUpdater.isRemoteNewer("1.2.11", "v1.2.11-rc.1"))
        // Pre-release should upgrade to its final stable release
        assertTrue(GitHubAutoUpdater.isRemoteNewer("1.2.11-rc.1", "v1.2.11"))
        // Newer pre-release should upgrade from older pre-release
        assertTrue(GitHubAutoUpdater.isRemoteNewer("1.2.11-rc.1", "v1.2.11-rc.2"))
        assertFalse(GitHubAutoUpdater.isRemoteNewer("1.2.11-rc.2", "v1.2.11-rc.1"))
    }
}
