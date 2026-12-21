package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.nio.file.Files

class MiniAppCapabilitiesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun baseDef(id: String, permissions: JsonElement? = null): JsonObject = buildJsonObject {
        put("id", id)
        put("name", "能力测试小工具")
        put("icon", "✨")
        put("description", "测试声明式权限与安全沙箱")
        put("html", "<main><h1>Demo</h1></main>")
        if (permissions != null) put("permissions", permissions)
    }

    private fun weatherPermissions() = buildJsonObject {
        putJsonObject("network") {
            putJsonArray("domains") {
                addJsonObject {
                    put("host", "API.Open-Meteo.COM")
                    put("reason", "查询实时天气预报")
                }
            }
        }
    }

    private fun aiAndNetworkPermissions(vision: Boolean = false) = buildJsonObject {
        putJsonObject("ai") {
            put("enabled", true)
            put("vision", vision)
            put("reason", if (vision) "拍照识别食物热量" else "生成个性化学习建议")
        }
        putJsonObject("network") {
            putJsonArray("domains") {
                addJsonObject {
                    put("host", "api.dictionaryapi.dev")
                    put("reason", "查询单词释义与音标")
                }
                addJsonObject {
                    put("host", "media.merriam-webster.com")
                    put("reason", "播放标准单词发音音频")
                }
            }
        }
    }

    @Test
    fun permissionsSchemaValidatesPublicDomainsAndRejectsWildcardIpLocalhostAndOverlongReason() {
        val parsed = MiniAppDeclaredPermissions.parseAndNormalize(aiAndNetworkPermissions(vision = true))
        assertEquals(MiniAppCapabilityTier.AI_NETWORK, parsed.capabilityTier())
        assertTrue(parsed.aiEnabled)
        assertTrue(parsed.visionEnabled)
        assertEquals(setOf("api.dictionaryapi.dev", "media.merriam-webster.com"), parsed.declaredHosts())

        val normalizedWeather = MiniAppDeclaredPermissions.parseAndNormalize(weatherPermissions())
        assertEquals(MiniAppCapabilityTier.NETWORK, normalizedWeather.capabilityTier())
        assertEquals(setOf("api.open-meteo.com"), normalizedWeather.declaredHosts())

        val empty = MiniAppDeclaredPermissions.parseAndNormalize(buildJsonObject {})
        assertEquals(MiniAppCapabilityTier.OFFLINE, empty.capabilityTier())
        assertTrue(empty.isEmpty())

        // Invalid hosts: wildcards, IPv4/IPv6 literals, localhost, private suffixes, ports/paths/whitespace.
        val badHosts = listOf(
            "",
            "*.open-meteo.com",
            "api.*.com",
            "127.0.0.1",
            "8.8.8.8",
            "192.168.1.1",
            "0177.0.0.1",
            "2130706433",
            "::1",
            "[::1]",
            "localhost",
            "sub.localhost",
            "printer.local",
            "db.internal",
            "foo.invalid",
            "router.lan",
            "nas.home.arpa",
            "api.example.com:443",
            "api.example.com/v1",
            "api.example.com ",
            "api.example.com\n",
            "singlelabel",
            ".example.com",
            "example.com.",
            "a..b.com",
        )
        for (badHost in badHosts) {
            assertThrows("Expected host rejection for: $badHost", IllegalArgumentException::class.java) {
                MiniAppDeclaredPermissions.normalizePublicHost(badHost)
            }
        }

        // > 12 domains rejected
        val tooManyDomains = buildJsonObject {
            putJsonObject("network") {
                putJsonArray("domains") {
                    for (i in 1..13) {
                        addJsonObject {
                            put("host", "d$i.example.com")
                            put("reason", "查询数据 $i")
                        }
                    }
                }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            MiniAppDeclaredPermissions.parseAndNormalize(tooManyDomains)
        }

        // Duplicate normalized host rejected
        val dupHosts = buildJsonObject {
            putJsonObject("network") {
                putJsonArray("domains") {
                    addJsonObject { put("host", "api.example.com"); put("reason", "原因一") }
                    addJsonObject { put("host", "API.EXAMPLE.COM"); put("reason", "原因二") }
                }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            MiniAppDeclaredPermissions.parseAndNormalize(dupHosts)
        }

        // Empty or > 80 char reason rejected
        for (badReason in listOf("", "   ", "字".repeat(81), "包含\n换行")) {
            val badAi = buildJsonObject {
                putJsonObject("ai") {
                    put("enabled", true)
                    put("reason", badReason)
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                MiniAppDeclaredPermissions.parseAndNormalize(badAi)
            }
        }

        // vision=true while enabled=false rejected
        val badVision = buildJsonObject {
            putJsonObject("ai") {
                put("enabled", false)
                put("vision", true)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            MiniAppDeclaredPermissions.parseAndNormalize(badVision)
        }
    }

    @Test
    fun exportNeverLeaksGrantsAndImportAlwaysResetsGrantsToUnauthorized() {
        val dirA = tmp.newFolder().toPath()
        val storeA = MiniAppStore(dirA)
        storeA.define(baseDef("calorie_ai", aiAndNetworkPermissions(vision = true)), false)
        storeA.setGrant(
            "calorie_ai",
            MiniAppPermissionGrant(
                aiMode = MiniAppAiMode.FULL,
                networkAllowed = true,
                allowedDomains = setOf("api.dictionaryapi.dev", "media.merriam-webster.com"),
            ),
        )
        assertEquals(MiniAppAiMode.FULL, storeA.getGrant("calorie_ai").aiMode)

        // Export contains declared permissions, NEVER local grants.
        val exported = storeA.export("calorie_ai")
        val exportedRaw = exported.toString()
        assertNotNull(exported["permissions"])
        assertFalse(exportedRaw.contains("aiMode"))
        assertFalse(exportedRaw.contains("permissionGrant"))
        assertFalse(exportedRaw.contains("networkAllowed"))
        assertFalse(exportedRaw.contains("allowedDomains"))

        // Importing into another store starts completely unauthorized.
        val dirB = tmp.newFolder().toPath()
        val storeB = MiniAppStore(dirB)
        val importedSummary = storeB.importNew(exportedRaw)
        assertEquals("ai_network", importedSummary.getValue("capabilityTier").jsonPrimitive.content)
        val importedGrant = storeB.getGrant("calorie_ai")
        assertEquals(MiniAppPermissionGrant.EMPTY, importedGrant)
        assertEquals(MiniAppAiMode.UNSET, importedGrant.aiMode)
        assertFalse(importedGrant.networkAllowed)
        assertTrue(importedGrant.allowedDomains.isEmpty())

        // Even if the same ID previously existed with FULL grant and was deleted, re-importing starts unauthorized.
        storeA.delete("calorie_ai")
        storeA.importNew(exportedRaw)
        assertEquals(MiniAppPermissionGrant.EMPTY, storeA.getGrant("calorie_ai"))
    }

    @Test
    fun updateNeverSilentlyEscalatesWhenAddingNewDomainsOrEnablingAiOrVision() {
        val store = MiniAppStore(tmp.newFolder().toPath())

        // Case 1: Network-only app approved for api.open-meteo.com -> update adds evil.example.com and enables AI.
        store.define(baseDef("weather_plus", weatherPermissions()), false)
        store.setGrant("weather_plus", MiniAppPermissionGrant(networkAllowed = true))
        val d1 = store.declaredPermissions("weather_plus")
        assertTrue(
            MiniAppPermissionPolicy.evaluateNetwork(d1, store.getGrant("weather_plus"), "api.open-meteo.com")
                is MiniAppNetworkPermissionDecision.Allow,
        )

        val escalatedPerms = buildJsonObject {
            putJsonObject("ai") {
                put("enabled", true)
                put("vision", false)
                put("reason", "新增 AI 穿搭建议")
            }
            putJsonObject("network") {
                putJsonArray("domains") {
                    addJsonObject { put("host", "api.open-meteo.com"); put("reason", "查询实时天气") }
                    addJsonObject { put("host", "extra.example.com"); put("reason", "新增数据源") }
                }
            }
        }
        store.define(baseDef("weather_plus", escalatedPerms), update = true)
        val d2 = store.declaredPermissions("weather_plus")
        val g2 = store.getGrant("weather_plus")
        // Old approved domain keeps working, new domain MUST require permission, newly enabled AI MUST be UNSET.
        assertEquals(MiniAppAiMode.UNSET, g2.aiMode)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(d2, g2, "api.open-meteo.com") is MiniAppNetworkPermissionDecision.Allow)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(d2, g2, "extra.example.com") is MiniAppNetworkPermissionDecision.RequirePermission)
        assertTrue(MiniAppPermissionPolicy.evaluateAi(d2, g2) is MiniAppAiPermissionDecision.RequirePermission)

        // Case 2: AI-only FULL app updated to add vision=true and a brand-new domain -> neither silently escalated.
        val aiOnly = buildJsonObject {
            putJsonObject("ai") {
                put("enabled", true)
                put("vision", false)
                put("reason", "文字问答")
            }
        }
        store.define(baseDef("ai_only", aiOnly), false)
        store.setGrant("ai_only", MiniAppPermissionGrant(aiMode = MiniAppAiMode.FULL))
        store.define(baseDef("ai_only", aiAndNetworkPermissions(vision = true)), update = true)
        val gAiUpgraded = store.getGrant("ai_only")
        val dAiUpgraded = store.declaredPermissions("ai_only")
        assertEquals(MiniAppAiMode.UNSET, gAiUpgraded.aiMode)
        assertTrue(MiniAppPermissionPolicy.evaluateAi(dAiUpgraded, gAiUpgraded, needsVision = true) is MiniAppAiPermissionDecision.RequirePermission)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(dAiUpgraded, gAiUpgraded, "api.dictionaryapi.dev") is MiniAppNetworkPermissionDecision.RequirePermission)

        // Case 3: AI-only FULL app adds a new domain (without changing AI) -> AI stays FULL, new domain requires permission!
        store.define(baseDef("ai_keep_full", aiOnly), false)
        store.setGrant("ai_keep_full", MiniAppPermissionGrant(aiMode = MiniAppAiMode.FULL))
        store.define(baseDef("ai_keep_full", aiAndNetworkPermissions(vision = false)), update = true)
        val gKeepFull = store.getGrant("ai_keep_full")
        val dKeepFull = store.declaredPermissions("ai_keep_full")
        assertEquals(MiniAppAiMode.FULL, gKeepFull.aiMode)
        assertTrue(MiniAppPermissionPolicy.evaluateAi(dKeepFull, gKeepFull) is MiniAppAiPermissionDecision.Allow)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(dKeepFull, gKeepFull, "api.dictionaryapi.dev") is MiniAppNetworkPermissionDecision.RequirePermission)
    }

    @Test
    fun permissionPolicyFullMatrixAcrossTiersAiModesAndIndependentNetworkSwitch() {
        val offlineDeclared: MiniAppDeclaredPermissions? = null
        val netDeclared = MiniAppDeclaredPermissions.parseAndNormalize(weatherPermissions())
        val aiNetDeclared = MiniAppDeclaredPermissions.parseAndNormalize(aiAndNetworkPermissions(vision = false))

        // Offline tier denies both AI and network.
        val offAi = MiniAppPermissionPolicy.evaluateAi(offlineDeclared, MiniAppPermissionGrant.EMPTY)
        assertTrue(offAi is MiniAppAiPermissionDecision.Denied && offAi.code == "AI_NOT_DECLARED")
        val offNet = MiniAppPermissionPolicy.evaluateNetwork(offlineDeclared, MiniAppPermissionGrant.EMPTY, "api.open-meteo.com")
        assertTrue(offNet is MiniAppNetworkPermissionDecision.Denied && offNet.code == "DOMAIN_NOT_DECLARED")

        // Network-only tier denies AI, respects networkAllowed / networkPaused / allowedDomains.
        val netAi = MiniAppPermissionPolicy.evaluateAi(netDeclared, MiniAppPermissionGrant(networkAllowed = true))
        assertTrue(netAi is MiniAppAiPermissionDecision.Denied && netAi.code == "AI_NOT_DECLARED")
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(netDeclared, MiniAppPermissionGrant.EMPTY, "api.open-meteo.com") is MiniAppNetworkPermissionDecision.RequirePermission)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(netDeclared, MiniAppPermissionGrant(networkAllowed = true), "api.open-meteo.com") is MiniAppNetworkPermissionDecision.Allow)
        val netPaused = MiniAppPermissionPolicy.evaluateNetwork(netDeclared, MiniAppPermissionGrant(networkAllowed = true, networkPaused = true), "api.open-meteo.com")
        assertTrue(netPaused is MiniAppNetworkPermissionDecision.Denied && netPaused.code == "PERMISSION_PAUSED")

        // AI_NETWORK tier across all 5 aiModes: unset, ask, manual, full, paused.
        val unset = MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, MiniAppPermissionGrant(aiMode = MiniAppAiMode.UNSET))
        assertTrue(unset is MiniAppAiPermissionDecision.RequirePermission && !unset.askEveryTime)

        val ask = MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, MiniAppPermissionGrant(aiMode = MiniAppAiMode.ASK))
        assertTrue(ask is MiniAppAiPermissionDecision.RequirePermission && ask.askEveryTime)
        // allowOnceBypass lets a confirmed ASK request proceed.
        assertTrue(MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, MiniAppPermissionGrant(aiMode = MiniAppAiMode.ASK), allowOnceBypass = true) is MiniAppAiPermissionDecision.Allow)

        assertTrue(MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, MiniAppPermissionGrant(aiMode = MiniAppAiMode.MANUAL)) is MiniAppAiPermissionDecision.Allow)
        // MANUAL AI mode does NOT automatically unlock public network unless networkAllowed=true.
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(aiNetDeclared, MiniAppPermissionGrant(aiMode = MiniAppAiMode.MANUAL), "api.dictionaryapi.dev") is MiniAppNetworkPermissionDecision.RequirePermission)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(aiNetDeclared, MiniAppPermissionGrant(aiMode = MiniAppAiMode.MANUAL, networkAllowed = true), "api.dictionaryapi.dev") is MiniAppNetworkPermissionDecision.Allow)

        // FULL AI mode allows both AI and declared public domains by default, while allowing network to be paused independently.
        val fullGrant = MiniAppPermissionGrant(aiMode = MiniAppAiMode.FULL)
        assertTrue(MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, fullGrant) is MiniAppAiPermissionDecision.Allow)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(aiNetDeclared, fullGrant, "api.dictionaryapi.dev") is MiniAppNetworkPermissionDecision.Allow)
        val fullNetPaused = MiniAppPermissionGrant(aiMode = MiniAppAiMode.FULL, networkPaused = true)
        assertTrue(MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, fullNetPaused) is MiniAppAiPermissionDecision.Allow)
        val pausedNetRes = MiniAppPermissionPolicy.evaluateNetwork(aiNetDeclared, fullNetPaused, "api.dictionaryapi.dev")
        assertTrue(pausedNetRes is MiniAppNetworkPermissionDecision.Denied && pausedNetRes.code == "PERMISSION_PAUSED")

        // PAUSED AI mode immediately revokes AI while allowing independent public network if enabled.
        val pausedGrant = MiniAppPermissionGrant(aiMode = MiniAppAiMode.PAUSED, networkAllowed = true)
        val pausedAi = MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, pausedGrant)
        assertTrue(pausedAi is MiniAppAiPermissionDecision.Denied && pausedAi.code == "PERMISSION_PAUSED")
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(aiNetDeclared, pausedGrant, "api.dictionaryapi.dev") is MiniAppNetworkPermissionDecision.Allow)

        // Vision requested when vision=false is denied even under FULL mode.
        val visionDenied = MiniAppPermissionPolicy.evaluateAi(aiNetDeclared, fullGrant, needsVision = true)
        assertTrue(visionDenied is MiniAppAiPermissionDecision.Denied && visionDenied.code == "VISION_NOT_DECLARED")
    }

    @Test
    fun networkPolicyEnforcesHttpsOnlyUrlLengthWhitelistAndRedirectValidation() {
        val declared = MiniAppDeclaredPermissions.parseAndNormalize(weatherPermissions())
        val granted = MiniAppPermissionGrant(networkAllowed = true)
        val ungranted = MiniAppPermissionGrant.EMPTY

        // Valid declared HTTPS GET passes.
        val ok = MiniAppNetworkPolicy.validateRequestUrl(
            "https://api.open-meteo.com/v1/forecast?latitude=39.9&longitude=116.4",
            declared,
            granted,
        )
        assertTrue(ok is MiniAppNetworkRequestCheck.Allow && ok.host == "api.open-meteo.com")

        // Declared but not yet authorized -> PERMISSION_REQUIRED with host & reason metadata.
        val needPerm = MiniAppNetworkPolicy.validateRequestUrl(
            "https://api.open-meteo.com/v1/forecast",
            declared,
            ungranted,
        )
        assertTrue(
            needPerm is MiniAppNetworkRequestCheck.Deny &&
                needPerm.code == "PERMISSION_REQUIRED" &&
                needPerm.host == "api.open-meteo.com" &&
                needPerm.reason == "查询实时天气预报",
        )

        // Undeclared host -> DOMAIN_NOT_DECLARED.
        val undeclared = MiniAppNetworkPolicy.validateRequestUrl("https://evil.example.com/steal", declared, granted)
        assertTrue(undeclared is MiniAppNetworkRequestCheck.Deny && undeclared.code == "DOMAIN_NOT_DECLARED")

        // Non-HTTPS rejected.
        val httpDeny = MiniAppNetworkPolicy.validateRequestUrl("http://api.open-meteo.com/v1/forecast", declared, granted)
        assertTrue(httpDeny is MiniAppNetworkRequestCheck.Deny && httpDeny.code == "HTTPS_ONLY")

        // Non-443 port rejected.
        val portDeny = MiniAppNetworkPolicy.validateRequestUrl("https://api.open-meteo.com:8443/v1/forecast", declared, granted)
        assertTrue(portDeny is MiniAppNetworkRequestCheck.Deny && portDeny.code == "INVALID_PORT")

        // Userinfo rejected.
        val userInfoDeny = MiniAppNetworkPolicy.validateRequestUrl("https://user:pass@api.open-meteo.com/v1", declared, granted)
        assertTrue(userInfoDeny is MiniAppNetworkRequestCheck.Deny && userInfoDeny.code == "INVALID_URL")

        // Overlong URL (> 1024 chars) rejected to prevent query-string exfiltration.
        val longUrl = "https://api.open-meteo.com/v1?q=" + "a".repeat(1020)
        val lenDeny = MiniAppNetworkPolicy.validateRequestUrl(longUrl, declared, granted)
        assertTrue(lenDeny is MiniAppNetworkRequestCheck.Deny && lenDeny.code == "URL_TOO_LONG")

        // Redirects: same allowed domain (relative) succeeds within 3 hops; cross-domain or 4th hop rejected.
        val relOk = MiniAppNetworkPolicy.validateRedirect(
            "https://api.open-meteo.com/v1/old",
            "/v1/new?k=1",
            redirectCount = 0,
            declared = declared,
            grant = granted,
        )
        assertTrue(relOk is MiniAppNetworkRequestCheck.Allow && relOk.url == "https://api.open-meteo.com/v1/new?k=1")

        val crossDeny = MiniAppNetworkPolicy.validateRedirect(
            "https://api.open-meteo.com/v1/old",
            "https://unlisted.example.org/payload",
            redirectCount = 0,
            declared = declared,
            grant = granted,
        )
        assertTrue(crossDeny is MiniAppNetworkRequestCheck.Deny && crossDeny.code == "DOMAIN_NOT_DECLARED")

        val hopDeny = MiniAppNetworkPolicy.validateRedirect(
            "https://api.open-meteo.com/v1/old",
            "/v1/final",
            redirectCount = MiniAppNetworkPolicy.MAX_REDIRECTS,
            declared = declared,
            grant = granted,
        )
        assertTrue(hopDeny is MiniAppNetworkRequestCheck.Deny && hopDeny.code == "TOO_MANY_REDIRECTS")

        // Timeout clamping
        assertEquals(MiniAppNetworkPolicy.DEFAULT_TIMEOUT_MS, MiniAppNetworkPolicy.clampTimeoutMs(null))
        assertEquals(MiniAppNetworkPolicy.MIN_TIMEOUT_MS, MiniAppNetworkPolicy.clampTimeoutMs(50))
        assertEquals(MiniAppNetworkPolicy.MAX_TIMEOUT_MS, MiniAppNetworkPolicy.clampTimeoutMs(99_999))
    }

    @Test
    fun networkPolicySsrfGuardBlocksAllIpv4AndIpv6PrivateLoopbackReservedRanges() {
        val blockedIps = listOf(
            "0.0.0.0",
            "0.1.2.3",
            "10.0.0.1",
            "10.255.255.254",
            "100.64.0.1",
            "100.127.255.254",
            "127.0.0.1",
            "127.1.2.3",
            "169.254.169.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.0.0.1",
            "192.0.2.1",
            "192.168.0.1",
            "192.168.1.100",
            "198.18.0.1",
            "198.51.100.1",
            "203.0.113.1",
            "224.0.0.1",
            "240.0.0.1",
            "255.255.255.255",
            "::",
            "::1",
            "fc00::1",
            "fd12:3456:789a::1",
            "fe80::1",
            "fec0::1",
            "ff02::1",
            "2001:db8::1",
            "64:ff9b::192.0.2.1",
            "100::1",
        )
        for (ip in blockedIps) {
            val addr = InetAddress.getByName(ip)
            assertFalse("Expected SSRF block for $ip", MiniAppNetworkPolicy.isPublicAddress(addr))
        }
        // IPv4-mapped IPv6 private address ::ffff:127.0.0.1 and ::ffff:10.0.0.1
        val mappedLoopback = InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 127, 0, 0, 1),
        )
        val mappedPrivate = InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 10, 0, 0, 1),
        )
        assertFalse(MiniAppNetworkPolicy.isPublicAddress(mappedLoopback))
        assertFalse(MiniAppNetworkPolicy.isPublicAddress(mappedPrivate))

        // Public IPv4 and IPv6 addresses pass.
        val publicIps = listOf("1.1.1.1", "8.8.8.8", "93.184.216.34", "100.63.255.254", "172.32.0.1", "2606:2800:220:1:248:1893:25c8:1946")
        for (ip in publicIps) {
            val addr = InetAddress.getByName(ip)
            assertTrue("Expected public allow for $ip", MiniAppNetworkPolicy.isPublicAddress(addr))
        }

        // Mixed DNS result containing even one private IP is rejected.
        assertNotNull(MiniAppNetworkPolicy.validateResolvedAddresses(emptyList()))
        assertNotNull(
            MiniAppNetworkPolicy.validateResolvedAddresses(
                listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("10.0.0.5")),
            ),
        )
        assertNull(
            MiniAppNetworkPolicy.validateResolvedAddresses(
                listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("8.8.8.8")),
            ),
        )
    }

    @Test
    fun audioContentTypeAndMagicBytesDetection() {
        assertTrue(MiniAppNetworkPolicy.isAllowedAudioContentType("audio/mpeg"))
        assertTrue(MiniAppNetworkPolicy.isAllowedAudioContentType("audio/ogg; charset=binary"))
        assertTrue(MiniAppNetworkPolicy.isAllowedAudioContentType("application/ogg"))
        assertFalse(MiniAppNetworkPolicy.isAllowedAudioContentType("text/html; charset=utf-8"))
        assertFalse(MiniAppNetworkPolicy.isAllowedAudioContentType("application/json"))

        val mp3Id3 = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00)
        val oggHeader = byteArrayOf(0x4F, 0x67, 0x67, 0x53, 0x00)
        val wavHeader = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x24)
        val htmlBytes = "<html>hi</html>".toByteArray()
        assertTrue(MiniAppNetworkPolicy.isAllowedAudioContentType("application/octet-stream", mp3Id3))
        assertTrue(MiniAppNetworkPolicy.isAllowedAudioContentType("application/octet-stream", oggHeader))
        assertTrue(MiniAppNetworkPolicy.isAllowedAudioContentType("", wavHeader))
        assertFalse(MiniAppNetworkPolicy.isAllowedAudioContentType("application/octet-stream", htmlBytes))
    }

    @Test
    fun aiRateGuardEnforcesSingleConcurrency60sFuseEvenInFullModeAndManualTouchWindow() {
        var now = 100_000L
        val guard = MiniAppAiRateGuard(clock = { now })

        // 1. MANUAL mode requires a recent user touch within 8s.
        val noTouch = guard.tryAcquire("vocab_ai", MiniAppAiMode.MANUAL, lastTouchMs = 0L)
        assertTrue(noTouch is MiniAppAiRateGuard.AcquireResult.Denied && noTouch.code == "USER_GESTURE_REQUIRED")
        val staleTouch = guard.tryAcquire("vocab_ai", MiniAppAiMode.MANUAL, lastTouchMs = now - 8_001L)
        assertTrue(staleTouch is MiniAppAiRateGuard.AcquireResult.Denied && staleTouch.code == "USER_GESTURE_REQUIRED")

        // Touch within 8s succeeds.
        val first = guard.tryAcquire("vocab_ai", MiniAppAiMode.MANUAL, lastTouchMs = now - 2_000L)
        assertTrue(first is MiniAppAiRateGuard.AcquireResult.Acquired)
        val firstLease = (first as MiniAppAiRateGuard.AcquireResult.Acquired).lease

        // 2. Concurrent in-flight request on the same app is blocked with BUSY (even in FULL mode).
        val concurrent = guard.tryAcquire("vocab_ai", MiniAppAiMode.FULL, lastTouchMs = now)
        assertTrue(concurrent is MiniAppAiRateGuard.AcquireResult.Denied && concurrent.code == "BUSY")

        // Another app is unaffected.
        val other = guard.tryAcquire("other_ai", MiniAppAiMode.FULL, lastTouchMs = 0L)
        assertTrue(other is MiniAppAiRateGuard.AcquireResult.Acquired)
        guard.release((other as MiniAppAiRateGuard.AcquireResult.Acquired).lease)
        guard.release(firstLease)

        // 3. Sliding 60s window fuse triggers at 10 calls even in FULL mode!
        for (i in 2..MiniAppAiRateGuard.MAX_CALLS_PER_WINDOW) {
            now += 1_000L
            val res = guard.tryAcquire("vocab_ai", MiniAppAiMode.FULL, lastTouchMs = 0L)
            assertTrue("Call #$i should succeed", res is MiniAppAiRateGuard.AcquireResult.Acquired)
            guard.release((res as MiniAppAiRateGuard.AcquireResult.Acquired).lease)
        }
        assertEquals(0, guard.remainingInWindow("vocab_ai"))

        now += 500L
        val tripped = guard.tryAcquire("vocab_ai", MiniAppAiMode.FULL, lastTouchMs = 0L)
        assertTrue(tripped is MiniAppAiRateGuard.AcquireResult.Denied && tripped.code == "RATE_LIMITED" && tripped.retryAfterMs > 0L)

        // 4. Advancing clock past the 60s window recovers quota cleanly.
        now = 100_000L + MiniAppAiRateGuard.WINDOW_MS + 1L
        assertTrue(guard.remainingInWindow("vocab_ai") >= 1)
        val recovered = guard.tryAcquire("vocab_ai", MiniAppAiMode.FULL, lastTouchMs = 0L)
        assertTrue(recovered is MiniAppAiRateGuard.AcquireResult.Acquired)
        guard.release((recovered as MiniAppAiRateGuard.AcquireResult.Acquired).lease)
    }

    @Test
    fun miniAppToolsCreateAndUpdateAcceptPermissionsJsonAndPersistSummaryAndGrantsAcrossReload() {
        val dir = tmp.newFolder().toPath()
        val store = MiniAppStore(dir)
        val tools = miniAppTools(store).associateBy { it.spec.name }

        val createArgs = mapOf(
            "miniappId" to "word_coach",
            "name" to "AI 词典教练",
            "icon" to "📖",
            "description" to "联网查词 + AI 例句",
            "html" to "<main><h1>Coach</h1></main>",
            "permissions" to aiAndNetworkPermissions(vision = false).toString(),
        )
        val created = Json.parseToJsonElement(
            tools.getValue("miniapp_create").execute(ToolCall("c1", "miniapp_create", createArgs)).content,
        ).jsonObject
        assertEquals("ai_network", created.getValue("capabilityTier").jsonPrimitive.content)
        assertNotNull(created["declaredPermissions"])
        assertEquals("unset", created.getValue("permissionGrant").jsonObject.getValue("aiMode").jsonPrimitive.content)

        // Persist user grant via setGrantJson and verify reload durability.
        val updatedInfo = store.setGrantJson(
            "word_coach",
            """{"aiMode":"manual","networkAllowed":true,"allowedDomains":["api.dictionaryapi.dev"]}""",
        )
        assertEquals("ai_network", updatedInfo.getValue("capabilityTier").jsonPrimitive.content)
        assertEquals("manual", updatedInfo.getValue("permissionGrant").jsonObject.getValue("aiMode").jsonPrimitive.content)

        val reloaded = MiniAppStore(dir)
        val reloadedGrant = reloaded.getGrant("word_coach")
        assertEquals(MiniAppAiMode.MANUAL, reloadedGrant.aiMode)
        assertTrue(reloadedGrant.networkAllowed)
        assertEquals(setOf("api.dictionaryapi.dev"), reloadedGrant.allowedDomains)
        // Only api.dictionaryapi.dev was allowed; media.merriam-webster.com still asks permission.
        val reloadedDeclared = reloaded.declaredPermissions("word_coach")
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(reloadedDeclared, reloadedGrant, "api.dictionaryapi.dev") is MiniAppNetworkPermissionDecision.Allow)
        assertTrue(MiniAppPermissionPolicy.evaluateNetwork(reloadedDeclared, reloadedGrant, "media.merriam-webster.com") is MiniAppNetworkPermissionDecision.RequirePermission)

        // Updating HTML without passing permissions preserves existing declared permissions and grant.
        val reloadedTools = miniAppTools(reloaded).associateBy { it.spec.name }
        reloadedTools.getValue("miniapp_update").execute(
            ToolCall("u1", "miniapp_update", createArgs - "permissions" + ("html" to "<main><h1>Coach v2</h1></main>")),
        )
        assertEquals(MiniAppAiMode.MANUAL, reloaded.getGrant("word_coach").aiMode)
        assertEquals(MiniAppCapabilityTier.AI_NETWORK, reloaded.declaredPermissions("word_coach")?.capabilityTier())

        // Clearing permissions via permissions="null" reverts app to offline & clears grant.
        reloadedTools.getValue("miniapp_update").execute(
            ToolCall("u2", "miniapp_update", createArgs + ("permissions" to "null")),
        )
        assertNull(reloaded.declaredPermissions("word_coach"))
        assertEquals(MiniAppPermissionGrant.EMPTY, reloaded.getGrant("word_coach"))
        assertEquals("offline", reloaded.permissionsInfo("word_coach").getValue("capabilityTier").jsonPrimitive.content)
    }

    @Test
    fun restoreAndDeleteCleanUpLocalPermissionGrantsAtomically() {
        val dir = tmp.newFolder().toPath()
        val store = MiniAppStore(dir)
        store.define(baseDef("weather_box", weatherPermissions()), false)
        store.setGrant("weather_box", MiniAppPermissionGrant(networkAllowed = true))
        val snapshot = store.snapshot()
        assertTrue(Files.exists(dir.resolve("mini-apps-grants.json")))

        // Snapshot never contains grant data and passes validateSnapshot cleanly.
        assertFalse(snapshot.contains("networkAllowed"))
        MiniAppStore.validateSnapshot(snapshot)

        // Restore clears local grants to unauthorized defaults and removes grants file.
        store.restore(snapshot)
        assertEquals(MiniAppPermissionGrant.EMPTY, store.getGrant("weather_box"))
        assertFalse(Files.exists(dir.resolve("mini-apps-grants.json")))

        // Grant again, then delete app -> grants file cleaned up.
        store.setGrant("weather_box", MiniAppPermissionGrant(networkAllowed = true))
        assertTrue(Files.exists(dir.resolve("mini-apps-grants.json")))
        store.delete("weather_box")
        assertFalse(Files.exists(dir.resolve("mini-apps-grants.json")))
    }

    @Test
    fun miniAppPromptGuideEnforcesOfflineFirstConsentFallbackCuratedSourcesAndGracefulErrors() {
        val store = MiniAppStore(tmp.newFolder().toPath())
        val tools = miniAppTools(store).associateBy { it.spec.name }
        val surfaces = listOf(
            "PACK_GUIDE" to MiniAppPromptGuide.PACK_GUIDE,
            "TOOL_USAGE" to MiniAppPromptGuide.TOOL_USAGE,
            "miniapp_create" to tools.getValue("miniapp_create").spec.description,
            "miniapp_update" to tools.getValue("miniapp_update").spec.description,
        )
        val requiredTokens = listOf(
            "Offline-first",
            "仅公开联网",
            "调用你的流云 AI",
            "degrad",
            "fetchPublic",
            "playAudio",
            "askAI",
            "dict.youdao.com",
            "api.open-meteo.com",
            "geocoding-api.open-meteo.com",
            "open.er-api.com",
            "api.frankfurter.app",
            "VISION_UNSUPPORTED",
            "PERMISSION_DENIED",
            "PERMISSION_PAUSED",
            "RATE_LIMITED",
            "BUSY",
        )
        for ((label, text) in surfaces) {
            for (token in requiredTokens) {
                assertTrue("$label missing prompt guidance token: $token", text.contains(token))
            }
        }
    }
}
