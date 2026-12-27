package app.viday

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun snoozeUntilRespectsLaterTomorrowThreeDaysAndNextWeek() {
        val now = 1_700_000_000_000L
        assertEquals(now + 12L * 3_600_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.LATER, now))
        assertEquals(now + 24L * 3_600_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.TOMORROW, now))
        assertEquals(now + 3L * 86_400_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.THREE_DAYS, now))
        assertEquals(now + 7L * 86_400_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.NEXT_WEEK, now))
        assertEquals(0L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.SKIP_VERSION, now))
    }

    @Test
    fun nextWeekReminderSuppressesDailyPromptsIncludingNewBuildsUntilSevenDaysPass() {
        val day0 = 1_700_000_000_000L
        val until = UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.NEXT_WEEK, day0)

        // Day 1, Day 3, Day 6: remain quiet even if CI pushes build 111
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(day0 + 1L * 86_400_000L, until, 0L, -1L, 110L))
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(day0 + 3L * 86_400_000L, until, 0L, -1L, 111L))
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(day0 + 7L * 86_400_000L - 1_000L, until, 0L, -1L, 111L))

        // Day 7 arrives: popup resumes automatically
        assertFalse(UpdateSnoozePolicy.shouldSuppressAutoPrompt(until, until, 0L, -1L, 111L))
    }

    @Test
    fun tomorrowReminderSuppressesUntilTwentyFourHoursElapsed() {
        val t0 = 1_700_000_000_000L
        val until = UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.TOMORROW, t0)

        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(t0 + 23L * 3_600_000L, until, 0L, -1L, 110L))
        assertFalse(UpdateSnoozePolicy.shouldSuppressAutoPrompt(t0 + 24L * 3_600_000L, until, 0L, -1L, 110L))
    }

    @Test
    fun skipVersionBlocksCurrentReleaseUntilStrictlyNewerVersionAppears() {
        val now = 1_700_000_000_000L
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(now, 0L, skippedVersionCode = 110L, -1L, remoteVersionCode = 110L))
        assertFalse(UpdateSnoozePolicy.shouldSuppressAutoPrompt(now, 0L, skippedVersionCode = 110L, -1L, remoteVersionCode = 111L))
    }

    @Test
    fun resolverSelectsMatching64BitOr32BitAbiAndFallsBackToUniversal() {
        val variants = mapOf(
            "arm64-v8a" to AbiVariantSpec(
                signedApkUrl = "https://example.com/signed-arm64.apk",
                signedApkSize = 1000L,
                signedApkSha256 = "AAA64",
                debugApkUrl = "https://example.com/debug-arm64.apk",
                debugApkSize = 2000L,
                debugApkSha256 = "BBB64"
            ),
            "armeabi-v7a" to AbiVariantSpec(
                signedApkUrl = "https://example.com/signed-arm32.apk",
                signedApkSize = 900L,
                signedApkSha256 = "AAA32",
                debugApkUrl = "https://example.com/debug-arm32.apk",
                debugApkSize = 1900L,
                debugApkSha256 = "BBB32"
            )
        )

        val arm64 = ApkArtifactResolver.resolve(
            installedCertSha256 = "SIGNCERT",
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
            signedCertSha256 = "SIGNCERT",
            debugCertSha256 = "DBGCERT",
            signedApkUrl = "https://example.com/signed-universal.apk",
            signedApkSize = 1200L,
            signedApkSha256 = "AAAUNI",
            debugApkUrl = "https://example.com/debug-universal.apk",
            debugApkSize = 2200L,
            debugApkSha256 = "BBBUNI",
            abiVariants = variants
        )
        assertEquals("https://example.com/signed-arm64.apk", arm64.apkUrl)
        assertEquals("arm64-v8a", arm64.matchedAbi)
        assertTrue(arm64.signatureCompatible)

        val arm32 = ApkArtifactResolver.resolve(
            installedCertSha256 = "DBGCERT",
            supportedAbis = listOf("armeabi-v7a", "armeabi"),
            signedCertSha256 = "SIGNCERT",
            debugCertSha256 = "DBGCERT",
            signedApkUrl = "https://example.com/signed-universal.apk",
            signedApkSize = 1200L,
            signedApkSha256 = "AAAUNI",
            debugApkUrl = "https://example.com/debug-universal.apk",
            debugApkSize = 2200L,
            debugApkSha256 = "BBBUNI",
            abiVariants = variants
        )
        assertEquals("https://example.com/debug-arm32.apk", arm32.apkUrl)
        assertEquals("armeabi-v7a", arm32.matchedAbi)

        val universalFallback = ApkArtifactResolver.resolve(
            installedCertSha256 = "SIGNCERT",
            supportedAbis = listOf("x86"),
            signedCertSha256 = "SIGNCERT",
            debugCertSha256 = "DBGCERT",
            signedApkUrl = "https://example.com/signed-universal.apk",
            signedApkSize = 1200L,
            signedApkSha256 = "AAAUNI",
            debugApkUrl = "",
            debugApkSize = 0L,
            debugApkSha256 = "",
            abiVariants = emptyMap()
        )
        assertEquals("https://example.com/signed-universal.apk", universalFallback.apkUrl)
        assertEquals("universal", universalFallback.matchedAbi)
    }
}
