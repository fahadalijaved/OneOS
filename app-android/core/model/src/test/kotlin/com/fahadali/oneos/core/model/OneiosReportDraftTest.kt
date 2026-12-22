package com.fahadali.oneos.core.model

import com.fahadali.oneos.core.model.OneiosReportDraft.DeviceCheck
import com.fahadali.oneos.core.model.OneiosReportDraft.GpuResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosReportDraftTest {
    @Test
    fun deviceTestsRequireAllBasicChecksAndNeverGuessAcceleration() {
        assertTrue(runCatching {
            OneiosReportDraft.deviceTest("SM8650", "pineapple", "qcom", emptySet(), GpuResult.UNKNOWN)
        }.isFailure)
        assertTrue(runCatching {
            OneiosReportDraft.deviceTest("SM8650", "pineapple", "qcom", setOf(DeviceCheck.DISPLAY, DeviceCheck.TOUCH), GpuResult.UNKNOWN)
        }.isFailure)
        assertTrue(runCatching {
            OneiosReportDraft.deviceTest("mt6768", "earth", "mt6768", setOf(DeviceCheck.RETURN), GpuResult.ACCELERATED)
        }.isFailure)
        val full = OneiosReportDraft.deviceTest(
            "SM8650", "pineapple", "qcom", DeviceCheck.entries.toSet(), GpuResult.UNKNOWN,
        )
        assertTrue(full.deviceTest)
        assertEquals(OneiosReportDraft.ProblemStatus.READY, OneiosReportDraft.problemStatus(full.broken))
        assertTrue(full.broken.startsWith("[Device support]"))
        assertTrue("iOS Home Screen: passed" in full.works && "Display: passed" in full.works)
        assertTrue("Touch: passed" in full.works && "Return to Android: passed" in full.works)
        assertTrue("GPU: unknown" in full.works)
        assertFalse("verified" in full.works)
        assertTrue("software rendering only" in OneiosReportDraft.deviceTest(
            "", "", "", DeviceCheck.entries.toSet(), GpuResult.SOFTWARE,
        ).works)
    }

    @Test
    fun deviceTestDetailsSurviveEditingAndBothReportRoutes() {
        val versions = OneiosReportDraft.deviceTestVersions(OneiosBugReport.Versions(
            "0.5.217", 346, "SM-A576B", "a57x", "17", "CP2A.260605.016", "0.1.112",
            imageBuild = "24B156", engine = "ikernel",
        ))
        val draft = OneiosReportDraft.deviceTest(
            "s5e8865", "erd8865", "exynos", DeviceCheck.entries.toSet(), GpuResult.ACCELERATED,
            automatic = true, panel = "1080x2340 at 120 Hz",
        ).copy(changed = "Tested at 60 Hz")
        val preview = draft.markdown(versions, listOf("display-hz=60"))
        assertTrue("### Device support request" in preview && "### Device test results" in preview)
        assertFalse("What’s broken" in preview)
        val payload = OneiosTrackerReport.payloadFrom(
            versions, listOf("display-hz=60"), draft.works, draft.broken, draft.changed,
        )
        val body = OneiosTrackerReport.jsonBody(payload).toString(Charsets.UTF_8)
        for (content in listOf(preview, body)) {
            for (field in listOf(
                "[Device support]", "SM-A576B", "a57x", "Android 17", "0.1.112", "24B156", "ikernel",
                "SoC: s5e8865", "Board: erd8865", "Hardware: exynos", "Return to Android: passed",
                "Current profile: automatic", "Android display mode: 1080x2340 at 120 Hz",
                "GPU: hardware acceleration verified", "Tested at 60 Hz", "display-hz=60",
            )) assertTrue(field, field in content)
        }
    }

    @Test
    fun deviceTestRejectsUnsafeBuildPropertiesInThePreviewAndTracker() {
        val versions = OneiosReportDraft.deviceTestVersions(OneiosBugReport.Versions(
            "1", 1, "Phone\r\n# secret", "[secret](https://example.com)", "17", "secret@example.com",
            statusKnown = false,
        ))
        val draft = OneiosReportDraft.deviceTest(
            "secret\n- Boot: passed", "123456789012345", "secret" + "a".repeat(100),
            DeviceCheck.entries.toSet(), GpuResult.UNKNOWN,
        )
        val payload = OneiosTrackerReport.payloadFrom(versions, emptyList(), draft.works, draft.broken, "")
        for (content in listOf(draft.markdown(versions, emptyList()), OneiosTrackerReport.jsonBody(payload).toString(Charsets.UTF_8))) {
            assertTrue("SoC: unknown" in content && "Board: unknown" in content && "Hardware: unknown" in content)
            assertFalse("secret" in content || "123456789012345" in content || "example.com" in content)
        }
    }

    @Test
    fun knownAppleIssuesNeedEditingBeforePreview() {
        assertEquals(OneiosReportDraft.ProblemStatus.EMPTY, OneiosReportDraft.problemStatus(" \n"))
        for (problem in listOf(
            "Apple ID verification fails", "appleid login fails", "Apple-Account sign-in hangs",
            "Stuck on FAIRPLAY", "fair play fails", "Fair-Play setup stalls",
            "Wi-Fi drops after boot. Apple\u00a0ID verification also fails.",
            "Speaker is silent; FairPlay fails too.",
        )) {
            assertEquals(problem, OneiosReportDraft.ProblemStatus.KNOWN_APPLE_ISSUE, OneiosReportDraft.problemStatus(problem))
        }
        for (problem in listOf("Wi-Fi drops after boot.", "Speaker is silent", "Apple Maps crashes", "unfairplayback")) {
            assertEquals(problem, OneiosReportDraft.ProblemStatus.READY, OneiosReportDraft.problemStatus(problem))
        }
    }

    @Test
    fun selectedLogsReportTheirOwnVersionNumbersWithoutCopyingLogText() {
        val file = java.io.File.createTempFile("report-", ".zip")
        try {
            val line = "[ 50655.387] xnuhost I versions: runtime 0.1.92 (git [mac:1]), " +
                "kernel xnu-12377.121.6-ios-27.2.1-24B156-[mac:2], kernel.kc [mac:3], " +
                "image iOS 27.2.1 24B156 format 1, app versionCode 312, engine ikernel"
            java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, text) in listOf(
                    "report.md" to line,
                    "xnuhost-session.log" to "private\n$line\n",
                    "xnuhost-1234.log" to line.replace("0.1.92", "0.1.90"),
                    "xnuhost-1000.log" to "no header",
                )) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
            assertEquals(listOf(
                "latest-runtime=0.1.92 / iOS 27.2.1 (24B156) / XNU 12377.121.6 / app 312 / ikernel",
                "log-2-runtime=0.1.90 / iOS 27.2.1 (24B156) / XNU 12377.121.6 / app 312 / ikernel",
                "log-3-versions=unknown",
            ), OneiosReportDraft.sessionVersions(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun aProblemIsRequiredWithOrWithoutLogsAndOtherFieldsAreOptional() {
        val versions = OneiosBugReport.Versions("0.5.183", 312, "SM-S928B", "e3q", "16", "BUILD")
        for (invalid in listOf("", "   ", "\n\t", "\u00a0")) {
            assertFalse(OneiosReportDraft.hasProblem(invalid))
            assertTrue(runCatching { OneiosReportDraft.markdown(versions, emptyList(), "Boots", invalid, "Updated") }.isFailure)
            val payload = OneiosTrackerReport.payloadFrom(versions, emptyList(), "Boots", invalid, "Updated")
            assertTrue(runCatching { OneiosTrackerReport.jsonBody(payload) }.isFailure)
            assertTrue(runCatching { OneiosTrackerReport.rawMetadataHeader(payload) }.isFailure)
        }
        val draft = OneiosReportDraft.markdown(versions, emptyList(), "  ", " Weather freezes ", "")
        assertTrue(draft.contains("Weather freezes"))
        assertFalse(draft.contains("What works"))
        assertFalse(draft.contains("What changed"))
    }

    @Test
    fun installedVersionsAppearInDraftAndBothTrackerFormatsEvenWithoutSettings() {
        val kernel = "xnu-12377.121.6-ios-27.2.1-24B156-529782de4370"
        val versions = OneiosBugReport.Versions(
            "0.5.183", 312, "SM-S928B", "e3q", "16", "BUILD", "0.1.92", "24B156", "24B156",
            kernel, "xnu-other", "ikernel", "2", 36, OneiosBugReport.hostKernelRelease("6.1.118-android14-private"),
        )
        val draft = OneiosReportDraft.markdown(versions, emptyList(), "", "Weather freezes", "")
        val payload = OneiosTrackerReport.payloadFrom(versions, emptyList(), "", "Weather freezes", "")
        val body = OneiosTrackerReport.jsonBody(payload).toString(Charsets.UTF_8)
        val attached = java.util.Base64.getDecoder().decode(OneiosTrackerReport.rawMetadataHeader(payload))
        assertEquals(body, attached.toString(Charsets.UTF_8))
        assertFalse(body.contains("\"works\""))
        assertTrue("current installation" in draft && "versions:" in draft)
        assertTrue("Current:" in body)
        for (text in listOf(draft, body)) {
            for (value in listOf("OneOS 0.5.183 (versionCode 312)", "0.1.92", "iOS 27.2.1 (24B156)", kernel,
                "xnu-other", "ikernel", "SM-S928B", "e3q", "Android 16", "BUILD", "6.1.118-android14")) {
                assertTrue(value, value in text)
            }
            assertFalse("private" in text)
        }
        val telemetry = OneiosTrackerReport.payloadFrom(versions, emptyList(), "", "", "", metricsJson = "{}")
        assertEquals("0.5.183 (312)", telemetry.appVersion)
        assertEquals("0.1.92", telemetry.runtimeVersion)
        assertTrue(telemetry.settings.isEmpty())
    }

    @Test
    fun anUnknownInstallationNeverDefaultsToTheRecommendedImage() {
        val unknown = OneiosBugReport.Versions("1", 1, "phone", "device", "16", "build", statusKnown = false)
        assertEquals("unknown", unknown.imageLabel)
        assertEquals("unknown", unknown.runtimeLabel)
        assertEquals("iOS 16.5 (20F66)", unknown.copy(imageBuild = "20F66").imageLabel)
        assertEquals("iOS 27.0.1 (24A446)", unknown.copy(imageBuild = "24A446").imageLabel)
        assertEquals("iOS unknown (99Z999)", unknown.copy(imageBuild = "99Z999").imageLabel)
    }

    @Test
    fun publicReportUsesOnlyAllowlistedSwitchesAndValues() {
        val conf = OneiosConf.Show(
            path = "/data/private/device-id",
            text = "identity-imei=private",
            set = mapOf("display" to "drm", "identity-imei" to "private", "gpu-level" to "deadline",
                "scale" to "3", "display-hz" to "secret-here", "sensors-hz" to "99999999", "boot-args-add" to "not-public"),
            bootArgsAdd = mapOf("oneios-screenrec" to "1", "oneios-prewarm" to "account-secret", "token" to "not-public"),
            unknown = emptyList(),
            errors = emptyList(),
        )
        val settings = OneiosReportDraft.settings(conf)
        assertEquals(listOf("display=drm", "gpu-level=deadline", "scale=3", "oneios-screenrec=1"), settings)
        assertEquals(emptyList<String>(), OneiosReportDraft.settings(conf.copy(errors = listOf(OneiosConf.LineError(1, "private")))))
        val versions = OneiosBugReport.Versions("1", 1, "TestPhone", "test", "17", "test-build", "1", "27", "test-ios")
        val draft = OneiosReportDraft.markdown(versions, settings, "Boots", "Gets warm", "Since last week")
        for (expected in listOf("TestPhone", "iOS 27", "Boots", "Gets warm", "Since last week", "gpu-level=deadline"))
            assertTrue(expected, expected in draft)
        for (secret in listOf("identity-imei", "private", "secret-here", "account-secret", "not-public"))
            assertFalse(secret, secret in draft)
    }

    @Test
    fun macosGuestSwitchesAreAllowlistedWhileRootAndScratchPathsStayStripped() {
        val conf = OneiosConf.Show(
            path = "/data/local/tmp/oneios/config/xnuhost.conf",
            text = "",
            set = mapOf(
                "engine" to "ikernel",
                "ikernel-os" to "macos",
                "ikernel-input" to "trackpad",
                "ikernel-root" to "/data/local/tmp/oneios/ikernel-macos-root",
                "ikernel-scratch" to "/data/local/tmp/oneios/ikernel-macos-scratch",
            ),
            bootArgsAdd = emptyMap(),
            unknown = emptyList(),
            errors = emptyList(),
        )
        assertEquals(listOf("ikernel-os=macos", "ikernel-input=trackpad"), OneiosReportDraft.settings(conf))
        for (os in listOf("auto", "ios", "macos")) {
            assertTrue(os, "ikernel-os=$os" in OneiosReportDraft.settings(conf.copy(set = mapOf("ikernel-os" to os))))
        }
        for (input in listOf("auto", "trackpad", "touch-mouse")) {
            assertTrue(input, "ikernel-input=$input" in OneiosReportDraft.settings(conf.copy(set = mapOf("ikernel-input" to input))))
        }
        assertEquals(
            emptyList<String>(),
            OneiosReportDraft.settings(conf.copy(set = mapOf("ikernel-os" to "windows", "ikernel-input" to "/secret/path"))),
        )

        val sanitized = OneiosReportDraft.sanitizedConfSettings(conf)
        assertTrue("ikernel-os=macos" in sanitized)
        assertTrue("ikernel-input=trackpad" in sanitized)
        val joined = sanitized.joinToString("\n")
        assertFalse(joined.contains("ikernel-root"))
        assertFalse(joined.contains("ikernel-scratch"))
        assertFalse(joined.contains("ikernel-macos-root"))
    }

    @Test
    fun validatesIssueNumbersAndBoundsLocalHistory() {
        assertEquals(153, OneiosReportDraft.issueNumber(" #153 "))
        for (invalid in listOf("", "0", "-5", "5/../foo", "1?access_token=x", "1234567890")) {
            assertNull(invalid, OneiosReportDraft.issueNumber(invalid))
        }
        assertEquals(listOf(5, 1, 2, 3, 4, 6, 7, 8), OneiosReportDraft.rememberIssue((1..10).toList(), 5))
    }

    @Test
    fun sanitizedConfSettingsIncludesAllOperationalArgsAndStripsAllIdentityAndSecrets() {
        val conf = OneiosConf.Show(
            path = "/data/local/tmp/oneios/config/xnuhost.conf",
            text = "",
            set = mapOf(
                "engine" to "ikernel",
                "session-mode" to "takeover",
                "ikernel-features" to "-port-limit,-frame-hint",
                "ikernel-hdr" to "1",
                "display-hz" to "120",
                "ram" to "8G",
                "sensors" to "auto",
                "oneios-hid-lock-key-delay" to "0",
                // All of the following MUST be stripped:
                "identity" to "/data/local/tmp/id",
                "identity-serial" to "C02FAKE12345",
                "identity-mlb" to "C02MLB12345678901",
                "identity-imei" to "352099001761481",
                "identity-ecid" to "0x1234567890abcdef",
                "identity-model" to "iPhone18,2",
                "identity-udid-version" to "2",
                "identity-production-fuses" to "1",
                "ios16-serial" to "F2LSECRET999",
                "keystore-tee-alias" to "secret_alias_1",
                "host-props" to "/storage/emulated/0/props.txt",
                "host-root" to "/data/user/0/me",
                "ikernel-carplay-display-uuid" to "123e4567-e89b-12d3-a456-426614174000",
                "custom-email" to "owner@example.com",
            ),
            bootArgsAdd = mapOf(
                "oneios-screenrec" to "1",
                "oneios-hid-lock-key-delay" to "0",
                "identity-serial" to "LEAKED",
            ),
            unknown = emptyList(),
            errors = emptyList(),
        )
        val settings = OneiosReportDraft.sanitizedConfSettings(conf)
        for (expected in listOf(
            "engine=ikernel",
            "session-mode=takeover",
            "ikernel-features=-port-limit,-frame-hint",
            "ikernel-hdr=1",
            "display-hz=120",
            "ram=8G",
            "sensors=auto",
            "oneios-hid-lock-key-delay=0",
            "boot-args-add=oneios-hid-lock-key-delay=0 oneios-screenrec=1",
        )) {
            assertTrue("missing $expected in $settings", expected in settings)
        }
        val joined = settings.joinToString("\n")
        for (forbidden in listOf(
            "identity", "C02FAKE", "C02MLB", "352099001761481", "1234567890abcdef",
            "F2LSECRET", "secret_alias", "host-props", "host-root", "carplay-display-uuid",
            "owner@example.com", "LEAKED",
        )) {
            assertFalse("leaked $forbidden in $joined", forbidden in joined)
        }

        // Plain-text fallback works the same way.
        val plain = OneiosConf.Show.plain(
            """
            # comment
            engine=ikernel
            ikernel-features=-queued-present
            identity-serial=SECRET123
            boot-args-add=oneios-prewarm=1 serial=BAD
            """.trimIndent(),
        )
        val plainSettings = OneiosReportDraft.sanitizedConfSettings(plain)
        assertTrue("engine=ikernel" in plainSettings)
        assertTrue("ikernel-features=-queued-present" in plainSettings)
        assertTrue("boot-args-add=oneios-prewarm=1" in plainSettings)
        assertFalse(plainSettings.joinToString("\n").contains("SECRET123"))
        assertFalse(plainSettings.joinToString("\n").contains("BAD"))
    }

    @Test
    fun prefillFromFailureFormatsSanitizedOperationDetails() {
        val failure = OneiosFailure(
            step = "Gunyah setup",
            reason = "crosvm exited with code 1 at /storage/emulated/0/secret.bin",
            advice = "Check Gunyah logs",
            detail = "token=mysecretvalue123456",
        )
        val prefill = OneiosReportDraft.prefillFromFailure(failure, secret = "mysecretvalue123456")
        assertTrue(prefill.broken.contains("Operation failed: Gunyah setup"))
        assertTrue(prefill.broken.contains("Error: crosvm exited"))
        assertFalse(prefill.broken.contains("/storage/emulated/0/secret.bin"))
        assertFalse(prefill.broken.contains("mysecretvalue123456"))
    }

    @Test
    fun autoProfileSettingsParsesFold8BlockedStateAndHardwareFactsWhileStrippingUnsafeTokens() {
        val fold8HostInfo = "host-info: device=automatic takeover=untested engine=ikernel metal=required " +
            "form-factor=fold-book base=galaxy-fold7 base-by=fold-book-soc gpu-probe=kgsl-adreno " +
            "panel=2184x1968 panels=2184x1968+1080x2520 backend=samsung haptics=treble isa=armv9 " +
            "touch=sec_touchscreen ram-mib=12288 udmabuf=yes backlight=panel0-backlight wifi=wlan0 " +
            "soc=SM8850 platform=canoe"
        val fold8Facts = OneiosReportDraft.HardwareFacts(
            manufacturer = "samsung",
            brand = "samsung",
            model = "SM-F976B",
            device = "q8q",
            board = "canoe",
            hardware = "qcom",
            soc = "SM8850",
            socManufacturer = "QTI",
            abis64 = listOf("arm64-v8a"),
            ramMib = 12288L,
            vulkanVersion = "1.3.0",
            vulkanLevel = 1,
            panel = "2184x1968@120Hz",
            displays = listOf("2184x1968@120Hz/420dpi", "1080x2520@120Hz"),
        )
        val fold8 = OneiosReportDraft.autoProfileSettings(fold8HostInfo, automatic = true, facts = fold8Facts)
        for (expected in listOf(
            "auto-profile=yes",
            "auto-device=automatic",
            "auto-form-factor=fold-book",
            "auto-base=galaxy-fold7",
            "auto-base-by=fold-book-soc",
            "auto-gpu-probe=kgsl-adreno",
            "auto-panel=2184x1968",
            "auto-panels=2184x1968+1080x2520",
            "auto-backend=samsung",
            "auto-haptics=treble",
            "auto-isa=armv9",
            "auto-touch=sec_touchscreen",
            "auto-ram-mib=12288",
            "auto-udmabuf=yes",
            "auto-backlight=panel0-backlight",
            "auto-wifi=wlan0",
            "auto-soc=SM8850",
            "auto-platform=canoe",
            "auto-manufacturer=samsung",
            "auto-model=SM-F976B",
            "auto-codename=q8q",
            "auto-soc-vendor=QTI",
            "auto-board=canoe",
            "auto-hardware=qcom",
            "auto-abi=arm64-v8a",
            "auto-vulkan=1.3.0,level=1",
            "auto-android-displays=2184x1968@120Hz/420dpi+1080x2520@120Hz",
        )) {
            assertTrue("missing $expected in $fold8", expected in fold8)
        }
        assertFalse("same brand as manufacturer should not duplicate", fold8.any { it.startsWith("auto-brand=") })
        assertFalse("android panel omitted when host-info already has panels", fold8.any { it.startsWith("auto-android-panel=") })

        // Blocked host-device=none case (re #479): still emits blocked diagnostic and Android hardware facts.
        val blocked = OneiosReportDraft.autoProfileSettings(
            hostInfo = "host-info: device=none takeover=untested (host-device=none: detection off; set host-device=auto)",
            automatic = true,
            soc = "SM8850",
            board = "canoe",
            androidHardware = "qcom",
            panel = "1080x2520@120Hz",
        )
        assertTrue("auto-profile=blocked(host-device=none)" in blocked)
        assertTrue("auto-device=none" in blocked)
        assertTrue("auto-soc=SM8850" in blocked)
        assertTrue("auto-board=canoe" in blocked)
        assertTrue("auto-hardware=qcom" in blocked)
        assertTrue("auto-android-panel=1080x2520@120Hz" in blocked)

        // Older runtime with no host-info line on an automatic phone.
        val notDetected = OneiosReportDraft.autoProfileSettings(null, automatic = true, soc = "SM8850")
        assertEquals(listOf("auto-profile=not-detected", "auto-soc=SM8850"), notDetected)

        // Listed S24 Ultra produces zero auto-* noise.
        val listed = OneiosReportDraft.autoProfileSettings(
            hostInfo = "host-info: device=galaxy-s24-ultra takeover=yes engine=ikernel metal=required",
            automatic = false,
            facts = fold8Facts,
        )
        assertEquals(emptyList<String>(), listed)

        // Unsafe tokens, long numeric IDs, paths, URLs, unknown keys, and comment parens are strictly stripped.
        val unsafe = OneiosReportDraft.autoProfileSettings(
            hostInfo = "host-info: device=automatic form-factor=slab base=/data/user/0/secret " +
                "touch=https://evil.example/x soc=123456789012345 platform=storage/emulated/0/foo " +
                "serial=SECRET123 (ignored=comment-secret)",
            automatic = true,
            facts = OneiosReportDraft.HardwareFacts(
                soc = "owner@example.com",
                board = "123456789012345",
                panel = "owner@example.com",
                displays = listOf("1080x2400@120Hz", "evil/path"),
            ),
        )
        assertTrue("auto-profile=yes" in unsafe)
        assertTrue("auto-form-factor=slab" in unsafe)
        assertTrue("auto-android-displays=1080x2400@120Hz" in unsafe)
        val unsafeJoined = unsafe.joinToString("\n")
        for (forbidden in listOf("secret", "evil", "123456789012345", "SECRET123", "ignored", "example.com", "/data/")) {
            assertFalse("leaked $forbidden in $unsafeJoined", forbidden in unsafeJoined)
        }

        // Markdown renders Automatic host profile & hardware facts separately from Boot switches,
        // and deviceTest includes key auto-* facts right in works.
        val versions = OneiosBugReport.Versions("0.5.220", 350, "SM-F976B", "q8q", "17", "BUILD", "0.1.114", imageBuild = "24C69", engine = "ikernel")
        val merged = OneiosReportDraft.mergeSettings(fold8, listOf("display-hz=120"))
        val draft = OneiosReportDraft.deviceTest(
            "SM8850", "canoe", "qcom", DeviceCheck.entries.toSet(), GpuResult.ACCELERATED,
            automatic = true, panel = "2184x1968@120Hz", autoProfile = fold8,
        )
        val md = draft.markdown(versions, merged)
        assertTrue("### Automatic host profile & hardware facts" in md)
        assertTrue("`auto-form-factor=fold-book`" in md)
        assertTrue("`auto-base=galaxy-fold7`" in md)
        assertTrue("`auto-ram-mib=12288`" in md)
        assertTrue("`auto-udmabuf=yes`" in md)
        assertTrue("`auto-isa=armv9`" in md)
        assertTrue("`auto-backlight=panel0-backlight`" in md)
        assertTrue("`auto-wifi=wlan0`" in md)
        assertTrue("`display-hz=120`" in md)
        assertTrue("- auto-form-factor=fold-book" in draft.works)
        assertTrue("- auto-base=galaxy-fold7" in draft.works)
        assertTrue("- auto-panels=2184x1968+1080x2520" in draft.works)
        assertTrue("- auto-ram-mib=12288" in draft.works)

        // Prioritized ahead of generic config so auto-* entries survive the 64-entry tracker cap.
        val manyConf = (1..60).map { "opt-$it=1" }
        val payload = OneiosTrackerReport.payloadFrom(
            versions = versions,
            settings = OneiosReportDraft.mergeSettings(fold8, manyConf),
            works = draft.works,
            broken = draft.broken,
            changed = "",
        )
        assertEquals(64, payload.settings.size)
        assertTrue("auto-profile=yes" in payload.settings)
        assertTrue("auto-form-factor=fold-book" in payload.settings)
        assertTrue("auto-base=galaxy-fold7" in payload.settings)
        assertTrue("auto-ram-mib=12288" in payload.settings)
        assertTrue("auto-udmabuf=yes" in payload.settings)
        assertTrue("auto-wifi=wlan0" in payload.settings)
    }
}
