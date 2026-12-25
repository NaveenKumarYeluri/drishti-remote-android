package dev.drishti.remote.update

import dev.drishti.remote.data.UpdateFrequency
import dev.drishti.remote.data.UpdatePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRulesTests {
    @Test
    fun parsesTagsAndMapsVersionCodes() {
        assertEquals(10001, UpdateVersion.parse("v0.1.0-preview.1")?.toVersionCode())
        assertEquals(10099, UpdateVersion.parse("0.1.0")?.toVersionCode())
        assertEquals(10101, UpdateVersion.parse("v0.1.1-preview.1")?.toVersionCode())
        assertEquals(20099, UpdateVersion.parse("v0.2.0+build.7")?.toVersionCode())
        assertEquals("0.2.0+build.7", UpdateVersion.parse("v0.2.0+build.7")?.normalized)
        assertNull(UpdateVersion.parse("v0.1"))
        assertNull(UpdateVersion.parse("nightly"))
        assertNull(UpdateVersion.parse("v0.1.0-custom.1")?.toVersionCode())
        assertNull(UpdateVersion.parse("v0.1.0-preview.99")?.toVersionCode())
    }

    @Test
    fun semanticOrderingMatchesReleaseScheme() {
        val preview1 = UpdateVersion.parse("0.1.0-preview.1")!!
        val preview2 = UpdateVersion.parse("0.1.0-preview.2")!!
        val preview10 = UpdateVersion.parse("0.1.0-preview.10")!!
        val stable = UpdateVersion.parse("0.1.0")!!
        val nextPreview = UpdateVersion.parse("0.1.1-preview.1")!!
        assertTrue(preview2 > preview1)
        assertTrue(preview10 > preview2)
        assertTrue(stable > preview10)
        assertTrue(nextPreview > stable)
        assertTrue(preview10.toVersionCode()!! > preview2.toVersionCode()!!)
        assertTrue(stable.toVersionCode()!! > preview10.toVersionCode()!!)
        assertTrue(nextPreview.toVersionCode()!! > stable.toVersionCode()!!)
    }

    @Test
    fun dueRulesRespectOptInScheduleAndClock() {
        val now = 10_000_000_000L
        val day = UpdateRules.DAY_MS
        assertEquals(7 * day, UpdateRules.intervalMs(UpdateFrequency.Weekly, 0))
        assertEquals(14 * day, UpdateRules.intervalMs(UpdateFrequency.CustomDays, 14))
        assertTrue(UpdateRules.isDue(0L, UpdateFrequency.Weekly, 0, now))
        assertFalse(UpdateRules.isDue(now - 6 * day, UpdateFrequency.Weekly, 0, now))
        assertTrue(UpdateRules.isDue(now - 7 * day, UpdateFrequency.Weekly, 0, now))
        assertFalse(UpdateRules.isDue(now + day, UpdateFrequency.Weekly, 0, now))

        val prefs = UpdatePreferences(autoUpdateEnabled = false, lastCheckedAt = 0L)
        assertFalse(UpdateRules.shouldAutoCheck(prefs, now))
        assertTrue(UpdateRules.shouldAutoCheck(prefs.copy(autoUpdateEnabled = true), now))
        assertFalse(
            UpdateRules.shouldAutoCheck(
                prefs.copy(autoUpdateEnabled = true, lastCheckedAt = now - day),
                now,
            ),
        )
    }

    @Test
    fun checksumParserAcceptsBareAndSha256SumFormats() {
        val hash = "a".repeat(64)
        assertEquals(hash, UpdateRules.parseChecksum(hash))
        assertEquals(hash, UpdateRules.parseChecksum("$hash  DrishtiRemote-android-0.1.0.apk\n"))
        assertEquals("b".repeat(64), UpdateRules.parseChecksum("B".repeat(64)))
        assertNull(UpdateRules.parseChecksum(""))
        assertNull(UpdateRules.parseChecksum("abc"))
        assertNull(UpdateRules.parseChecksum("z".repeat(64)))
    }

    @Test
    fun allowedAssetUrlsRequireHttpsGitHubHosts() {
        assertTrue(UpdateRules.isAllowedAssetUrl("https://github.com/a/b/releases/download/v1/app.apk"))
        assertTrue(UpdateRules.isAllowedAssetUrl("https://api.github.com/repos/a/b"))
        assertTrue(UpdateRules.isAllowedAssetUrl("https://objects.githubusercontent.com/foo"))
        assertFalse(UpdateRules.isAllowedAssetUrl("http://github.com/a/b"))
        assertFalse(UpdateRules.isAllowedAssetUrl("https://evil.example/a.apk"))
        assertFalse(UpdateRules.isAllowedAssetUrl("https://github.com.evil.example/a.apk"))
        assertFalse(UpdateRules.isAllowedAssetUrl("https://user@github.com/a.apk"))
        assertFalse(UpdateRules.isAllowedAssetUrl("not a url"))
    }

    @Test
    fun parserSelectsHighestVerifiedUpdateAndRespectsChannels() {
        val json = """
            [
              {
                "tag_name": "v0.2.0-preview.1",
                "name": "Preview 0.2",
                "body": "Preview notes",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-24T10:00:00Z",
                "assets": [
                  {"name": "DrishtiRemote-android-0.2.0-preview.1.apk", "browser_download_url": "https://github.com/a/b/releases/download/v0.2.0-preview.1/DrishtiRemote-android-0.2.0-preview.1.apk", "size": 1234},
                  {"name": "DrishtiRemote-android-0.2.0-preview.1.apk.sha256", "browser_download_url": "https://github.com/a/b/releases/download/v0.2.0-preview.1/DrishtiRemote-android-0.2.0-preview.1.apk.sha256", "size": 64}
                ]
              },
              {
                "tag_name": "v0.1.1",
                "name": "Bug fixes",
                "body": "Stable notes",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-23T10:00:00Z",
                "assets": [
                  {"name": "DrishtiRemote-android-0.1.1.apk", "browser_download_url": "https://github.com/a/b/releases/download/v0.1.1/DrishtiRemote-android-0.1.1.apk", "size": 1000},
                  {"name": "DrishtiRemote-android-0.1.1.apk.sha256", "browser_download_url": "https://github.com/a/b/releases/download/v0.1.1/DrishtiRemote-android-0.1.1.apk.sha256", "size": 64}
                ]
              },
              {
                "tag_name": "v0.1.0",
                "draft": false,
                "prerelease": false,
                "assets": []
              },
              {
                "tag_name": "v0.1.2-preview.1",
                "draft": true,
                "prerelease": true,
                "assets": [
                  {"name": "DrishtiRemote-android-0.1.2-preview.1.apk", "browser_download_url": "https://github.com/a/b/releases/download/v0.1.2-preview.1/DrishtiRemote-android-0.1.2-preview.1.apk", "size": 1000},
                  {"name": "DrishtiRemote-android-0.1.2-preview.1.apk.sha256", "browser_download_url": "https://github.com/a/b/releases/download/v0.1.2-preview.1/DrishtiRemote-android-0.1.2-preview.1.apk.sha256", "size": 64}
                ]
              }
            ]
        """.trimIndent()

        val stable = GitHubReleaseParser.selectUpdate(
            releasesJson = json,
            currentVersionCode = 10099,
            currentVersionName = "0.1.0",
            includePrereleases = false,
            skippedVersionCode = 0,
        )
        val stableRelease = (stable as UpdateCheckResult.Available).release
        assertEquals("0.1.1", stableRelease.versionName)
        assertEquals(10199, stableRelease.versionCode)
        assertEquals("Stable notes", stableRelease.notes)
        assertNotNull(stableRelease.publishedAtMs)

        val beta = GitHubReleaseParser.selectUpdate(
            releasesJson = json,
            currentVersionCode = 10099,
            currentVersionName = "0.1.0",
            includePrereleases = true,
            skippedVersionCode = 0,
        )
        val betaRelease = (beta as UpdateCheckResult.Available).release
        assertEquals("0.2.0-preview.1", betaRelease.versionName)
        assertEquals(20001, betaRelease.versionCode)
        assertTrue(betaRelease.isPrerelease)
    }

    @Test
    fun parserRejectsUnverifiedAssetsAndHandlesSkipAndUpToDate() {
        val json = """
            [
              {
                "tag_name": "v0.2.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {"name": "DrishtiRemote-android-0.2.0.apk", "browser_download_url": "https://evil.example/app.apk", "size": 1000},
                  {"name": "DrishtiRemote-android-0.2.0.apk.sha256", "browser_download_url": "https://github.com/a/b/app.apk.sha256", "size": 64}
                ]
              }
            ]
        """.trimIndent()
        val unverified = GitHubReleaseParser.selectUpdate(
            releasesJson = json,
            currentVersionCode = 10099,
            currentVersionName = "0.1.0",
            includePrereleases = false,
            skippedVersionCode = 0,
        )
        assertTrue(unverified is UpdateCheckResult.UpToDate)
        assertEquals(
            "No verified Android update package is available yet.",
            (unverified as UpdateCheckResult.UpToDate).message,
        )

        val validJson = """
            [
              {
                "tag_name": "v0.2.0",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {"name": "DrishtiRemote-android-0.2.0.apk", "browser_download_url": "https://github.com/a/b/releases/download/v0.2.0/DrishtiRemote-android-0.2.0.apk", "size": 1000},
                  {"name": "DrishtiRemote-android-0.2.0.apk.sha256", "browser_download_url": "https://github.com/a/b/releases/download/v0.2.0/DrishtiRemote-android-0.2.0.apk.sha256", "size": 64}
                ]
              }
            ]
        """.trimIndent()
        val skipped = GitHubReleaseParser.selectUpdate(
            releasesJson = validJson,
            currentVersionCode = 10099,
            currentVersionName = "0.1.0",
            includePrereleases = false,
            skippedVersionCode = 20099,
        )
        assertTrue(skipped is UpdateCheckResult.UpToDate)
        assertTrue((skipped as UpdateCheckResult.UpToDate).message.contains("skipped"))

        val current = GitHubReleaseParser.selectUpdate(
            releasesJson = validJson,
            currentVersionCode = 20099,
            currentVersionName = "0.2.0",
            includePrereleases = false,
            skippedVersionCode = 0,
        )
        assertEquals(
            "Drishti Remote 0.2.0 is up to date.",
            (current as UpdateCheckResult.UpToDate).message,
        )

        val malformed = GitHubReleaseParser.selectUpdate(
            releasesJson = "{not json",
            currentVersionCode = 10099,
            currentVersionName = "0.1.0",
            includePrereleases = false,
            skippedVersionCode = 0,
        )
        assertTrue(malformed is UpdateCheckResult.Failed)
    }

    @Test
    fun releaseRoundTripsThroughStorageJson() {
        val release = UpdateRelease(
            version = UpdateVersion.parse("v0.2.0-preview.1")!!,
            versionName = "0.2.0-preview.1",
            versionCode = 20001,
            tagName = "v0.2.0-preview.1",
            title = "Preview",
            notes = "Notes",
            isPrerelease = true,
            sizeBytes = 1234,
            apkUrl = "https://github.com/a/b/app.apk",
            checksumUrl = "https://github.com/a/b/app.apk.sha256",
            publishedAtMs = 123456L,
        )
        val decoded = GitHubReleaseParser.decodeRelease(GitHubReleaseParser.encodeRelease(release))
        assertEquals(release, decoded)
        assertNull(GitHubReleaseParser.decodeRelease(null))
        assertNull(GitHubReleaseParser.decodeRelease("garbage"))
    }
}
