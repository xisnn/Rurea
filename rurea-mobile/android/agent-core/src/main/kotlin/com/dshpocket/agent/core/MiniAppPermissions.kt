package com.dshpocket.agent.core

import kotlinx.serialization.json.*

/**
 * Three explicit capability tiers for Mini Apps.
 * - OFFLINE: zero AI and zero declared public domains (zero permission prompts).
 * - NETWORK: read-only public HTTPS GET domains only (does not spend user AI quota).
 * - AI_NETWORK: invokes user's configured AI model (always network + AI quota; may also declare public domains).
 */
enum class MiniAppCapabilityTier(val wire: String) {
    OFFLINE("offline"),
    NETWORK("network"),
    AI_NETWORK("ai_network"),
    ;

    companion object {
        fun fromWire(value: String?): MiniAppCapabilityTier? =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

/** Local user authorization mode for a Mini App's `askAI` capability. */
enum class MiniAppAiMode(val wire: String) {
    UNSET("unset"),
    ASK("ask"),
    MANUAL("manual"),
    FULL("full"),
    PAUSED("paused"),
    ;

    companion object {
        fun fromWire(value: String?): MiniAppAiMode? =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

data class MiniAppAiDeclaration(
    val enabled: Boolean,
    val vision: Boolean = false,
    val reason: String = "",
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("enabled", enabled)
        put("vision", vision)
        if (reason.isNotEmpty()) put("reason", reason)
    }
}

data class MiniAppDomainDeclaration(
    val host: String,
    val reason: String,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("host", host)
        put("reason", reason)
    }
}

data class MiniAppNetworkDeclaration(
    val domains: List<MiniAppDomainDeclaration>,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("domains", JsonArray(domains.map { it.toJson() }))
    }
}

data class MiniAppDeclaredPermissions(
    val ai: MiniAppAiDeclaration? = null,
    val network: MiniAppNetworkDeclaration? = null,
) {
    val aiEnabled: Boolean get() = ai?.enabled == true
    val visionEnabled: Boolean get() = ai?.enabled == true && ai.vision
    val domains: List<MiniAppDomainDeclaration> get() = network?.domains.orEmpty()

    fun declaredHosts(): Set<String> = domains.mapTo(linkedSetOf()) { it.host }

    fun domainForHost(host: String): MiniAppDomainDeclaration? {
        val normalized = host.trim().lowercase()
        return domains.firstOrNull { it.host == normalized }
    }

    fun capabilityTier(): MiniAppCapabilityTier = when {
        aiEnabled -> MiniAppCapabilityTier.AI_NETWORK
        domains.isNotEmpty() -> MiniAppCapabilityTier.NETWORK
        else -> MiniAppCapabilityTier.OFFLINE
    }

    fun isEmpty(): Boolean = capabilityTier() == MiniAppCapabilityTier.OFFLINE

    fun toJson(): JsonObject = buildJsonObject {
        ai?.takeIf { it.enabled }?.let { put("ai", it.toJson()) }
        if (domains.isNotEmpty()) {
            put("network", MiniAppNetworkDeclaration(domains).toJson())
        }
    }

    companion object {
        const val MAX_DOMAINS = 12
        const val MAX_REASON_LENGTH = 80
        const val MAX_HOST_LENGTH = 253

        private val DNS_LABEL = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        private val HAS_ASCII_LETTER = Regex("[a-z]")
        private val FORBIDDEN_EXACT_HOSTS = setOf("localhost", "localhost.localdomain")
        private val FORBIDDEN_SUFFIXES = listOf(
            ".localhost",
            ".local",
            ".internal",
            ".invalid",
            ".lan",
            ".home.arpa",
            ".localdomain",
            ".arpa",
        )

        /**
         * Normalizes and validates a public DNS hostname (lowercase, no wildcard, no IP literal,
         * no localhost/private suffixes, no port/path/control chars).
         */
        fun normalizePublicHost(raw: String): String {
            require(raw.none { it.isISOControl() || it.isWhitespace() }) { "域名不能包含空白或控制字符" }
            val host = raw.lowercase()
            require(host.isNotEmpty() && host.length <= MAX_HOST_LENGTH) { "域名长度无效" }
            require('*' !in host) { "不允许通配符域名" }
            require(':' !in host && '/' !in host && '?' !in host && '#' !in host && '@' !in host && '%' !in host && '[' !in host && ']' !in host) {
                "域名不能包含端口、路径或特殊字符"
            }
            require(!host.startsWith('.') && !host.endsWith('.') && ".." !in host) { "域名格式无效" }
            require(host !in FORBIDDEN_EXACT_HOSTS) { "不允许访问本机地址" }
            require(FORBIDDEN_SUFFIXES.none { host.endsWith(it) }) { "不允许内网或保留域名后缀" }
            val labels = host.split('.')
            require(labels.size >= 2) { "必须填写完整的公网域名" }
            for (label in labels) {
                require(DNS_LABEL.matches(label)) { "域名包含非法字符：$label" }
            }
            // Requiring at least one ASCII letter in TLD rejects IPv4 literals (127.0.0.1, 0177.0.0.1, etc.)
            require(HAS_ASCII_LETTER.containsMatchIn(labels.last())) { "不允许使用 IP 地址，请填写公网域名" }
            return host
        }

        private fun parseReason(raw: String, field: String, allowEmpty: Boolean = false): String {
            require(raw.none { it.isISOControl() }) { "权限说明不能包含控制字符：$field" }
            val trimmed = raw.trim()
            if (!allowEmpty) {
                require(trimmed.isNotEmpty()) { "权限说明不能为空：$field" }
            }
            require(trimmed.length <= MAX_REASON_LENGTH) { "权限说明过长（最多 $MAX_REASON_LENGTH 字）：$field" }
            return trimmed
        }

        private fun boolField(obj: JsonObject, field: String, default: Boolean? = null): Boolean {
            val elem = obj[field]
            if (elem == null) {
                return default ?: throw IllegalArgumentException("缺少必填字段：$field")
            }
            val prim = elem as? JsonPrimitive
            require(prim != null && !prim.isString && prim.booleanOrNull != null) { "字段须为布尔值：$field" }
            return prim.boolean
        }

        private fun stringField(obj: JsonObject, field: String): String {
            val prim = obj[field] as? JsonPrimitive
            require(prim != null && prim.isString) { "字段须为字符串：$field" }
            return prim.content
        }

        fun parseAndNormalize(element: JsonElement): MiniAppDeclaredPermissions {
            val obj = element as? JsonObject ?: throw IllegalArgumentException("permissions 须为 JSON 对象")
            val allowedRoot = setOf("ai", "network")
            require(allowedRoot.containsAll(obj.keys)) { "permissions 包含不支持的字段" }

            val aiDecl = obj["ai"]?.let { aiElem ->
                val aiObj = aiElem as? JsonObject ?: throw IllegalArgumentException("permissions.ai 须为 JSON 对象")
                require(setOf("enabled", "vision", "reason").containsAll(aiObj.keys)) { "permissions.ai 包含不支持的字段" }
                val enabled = boolField(aiObj, "enabled")
                val vision = boolField(aiObj, "vision", default = false)
                require(enabled || !vision) { "未开启 AI 权限时不能单独声明 vision" }
                val reason = if (enabled) {
                    parseReason(stringField(aiObj, "reason"), "ai.reason", allowEmpty = false)
                } else {
                    aiObj["reason"]?.let {
                        val prim = it as? JsonPrimitive
                        require(prim != null && prim.isString) { "字段须为字符串：ai.reason" }
                        parseReason(prim.content, "ai.reason", allowEmpty = true)
                    } ?: ""
                }
                MiniAppAiDeclaration(enabled = enabled, vision = vision, reason = reason)
            }

            val netDecl = obj["network"]?.let { netElem ->
                val netObj = netElem as? JsonObject ?: throw IllegalArgumentException("permissions.network 须为 JSON 对象")
                require(setOf("domains").containsAll(netObj.keys) && "domains" in netObj) { "permissions.network 仅允许 domains 字段" }
                val arr = netObj["domains"] as? JsonArray ?: throw IllegalArgumentException("permissions.network.domains 须为数组")
                require(arr.size <= MAX_DOMAINS) { "声明的公开域名数量不能超过 $MAX_DOMAINS 个" }
                val seen = LinkedHashSet<String>()
                val list = arr.map { item ->
                    val itemObj = item as? JsonObject ?: throw IllegalArgumentException("域名规则须为 JSON 对象")
                    require(itemObj.keys == setOf("host", "reason")) { "域名规则仅允许 host 和 reason 字段" }
                    val host = normalizePublicHost(stringField(itemObj, "host"))
                    require(seen.add(host)) { "重复声明了域名：$host" }
                    val reason = parseReason(stringField(itemObj, "reason"), "domains[$host].reason", allowEmpty = false)
                    MiniAppDomainDeclaration(host = host, reason = reason)
                }
                MiniAppNetworkDeclaration(domains = list)
            }

            return MiniAppDeclaredPermissions(
                ai = aiDecl?.takeIf { it.enabled },
                network = netDecl?.takeIf { it.domains.isNotEmpty() },
            )
        }

        fun fromDefinition(def: JsonObject?): MiniAppDeclaredPermissions? {
            val raw = def?.get("permissions") ?: return null
            if (raw === JsonNull) return null
            return parseAndNormalize(raw).takeIf { !it.isEmpty() }
        }
    }
}

/**
 * Local-only permission grant persisted on device.
 * NEVER exported in `MiniAppStore.export()` and ALWAYS reset on `MiniAppStore.importNew()`.
 */
data class MiniAppPermissionGrant(
    val aiMode: MiniAppAiMode = MiniAppAiMode.UNSET,
    val networkAllowed: Boolean = false,
    val allowedDomains: Set<String> = emptySet(),
    val networkPaused: Boolean = false,
    val domainScopeRestricted: Boolean = false,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("aiMode", aiMode.wire)
        put("networkAllowed", networkAllowed)
        put("allowedDomains", JsonArray(allowedDomains.sorted().map { JsonPrimitive(it) }))
        put("networkPaused", networkPaused)
        if (domainScopeRestricted) {
            put("domainScopeRestricted", true)
        }
    }

    fun isDefaultEmpty(): Boolean =
        aiMode == MiniAppAiMode.UNSET &&
            !networkAllowed &&
            allowedDomains.isEmpty() &&
            !networkPaused &&
            !domainScopeRestricted

    companion object {
        val EMPTY = MiniAppPermissionGrant()

        fun fromJson(element: JsonElement): MiniAppPermissionGrant {
            val obj = element as? JsonObject ?: throw IllegalArgumentException("授权记录须为 JSON 对象")
            val allowedKeys = setOf("aiMode", "networkAllowed", "allowedDomains", "networkPaused", "domainScopeRestricted")
            require(allowedKeys.containsAll(obj.keys)) { "授权记录包含不支持的字段" }
            val aiMode = obj["aiMode"]?.let { el ->
                val prim = el as? JsonPrimitive
                require(prim != null && prim.isString) { "aiMode 须为字符串" }
                MiniAppAiMode.fromWire(prim.content) ?: throw IllegalArgumentException("无效的 aiMode：${prim.content}")
            } ?: MiniAppAiMode.UNSET
            val networkAllowed = obj["networkAllowed"]?.let { el ->
                val prim = el as? JsonPrimitive
                require(prim != null && !prim.isString && prim.booleanOrNull != null) { "networkAllowed 须为布尔值" }
                prim.boolean
            } ?: false
            val networkPaused = obj["networkPaused"]?.let { el ->
                val prim = el as? JsonPrimitive
                require(prim != null && !prim.isString && prim.booleanOrNull != null) { "networkPaused 须为布尔值" }
                prim.boolean
            } ?: false
            val domainScopeRestricted = obj["domainScopeRestricted"]?.let { el ->
                val prim = el as? JsonPrimitive
                require(prim != null && !prim.isString && prim.booleanOrNull != null) { "domainScopeRestricted 须为布尔值" }
                prim.boolean
            } ?: false
            val domains = obj["allowedDomains"]?.let { el ->
                val arr = el as? JsonArray ?: throw IllegalArgumentException("allowedDomains 须为数组")
                arr.mapTo(linkedSetOf()) { item ->
                    val prim = item as? JsonPrimitive
                    require(prim != null && prim.isString) { "allowedDomains 元素须为字符串" }
                    MiniAppDeclaredPermissions.normalizePublicHost(prim.content)
                }
            } ?: emptySet()
            return MiniAppPermissionGrant(
                aiMode = aiMode,
                networkAllowed = networkAllowed,
                allowedDomains = domains,
                networkPaused = networkPaused,
                domainScopeRestricted = domainScopeRestricted,
            )
        }
    }
}

sealed interface MiniAppAiPermissionDecision {
    data object Allow : MiniAppAiPermissionDecision
    data class RequirePermission(val reason: String, val askEveryTime: Boolean, val vision: Boolean) : MiniAppAiPermissionDecision
    data class Denied(val code: String, val message: String) : MiniAppAiPermissionDecision
}

sealed interface MiniAppNetworkPermissionDecision {
    data class Allow(val host: String, val reason: String) : MiniAppNetworkPermissionDecision
    data class RequirePermission(val host: String, val reason: String) : MiniAppNetworkPermissionDecision
    data class Denied(val code: String, val message: String, val host: String? = null) : MiniAppNetworkPermissionDecision
}

object MiniAppPermissionPolicy {
    fun evaluateAi(
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
        needsVision: Boolean = false,
        allowOnceBypass: Boolean = false,
    ): MiniAppAiPermissionDecision {
        val ai = declared?.ai
        if (ai == null || !ai.enabled) {
            return MiniAppAiPermissionDecision.Denied("AI_NOT_DECLARED", "该小工具未声明 AI 能力，已被安全沙箱拦截")
        }
        if (needsVision && !ai.vision) {
            return MiniAppAiPermissionDecision.Denied("VISION_NOT_DECLARED", "该小工具未声明识图能力，无法发送图片给 AI")
        }
        if (allowOnceBypass) {
            return MiniAppAiPermissionDecision.Allow
        }
        return when (grant.aiMode) {
            MiniAppAiMode.UNSET -> MiniAppAiPermissionDecision.RequirePermission(
                reason = ai.reason,
                askEveryTime = false,
                vision = needsVision || ai.vision,
            )
            MiniAppAiMode.ASK -> MiniAppAiPermissionDecision.RequirePermission(
                reason = ai.reason,
                askEveryTime = true,
                vision = needsVision || ai.vision,
            )
            MiniAppAiMode.PAUSED -> MiniAppAiPermissionDecision.Denied(
                code = "PERMISSION_PAUSED",
                message = "该小工具的 AI 权限已暂停，可在权限设置中重新开启",
            )
            MiniAppAiMode.MANUAL, MiniAppAiMode.FULL -> MiniAppAiPermissionDecision.Allow
        }
    }

    fun evaluateNetwork(
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
        rawHost: String,
        allowOnceBypass: Boolean = false,
    ): MiniAppNetworkPermissionDecision {
        val host = runCatching { MiniAppDeclaredPermissions.normalizePublicHost(rawHost) }.getOrElse {
            return MiniAppNetworkPermissionDecision.Denied("INVALID_HOST", it.message ?: "无效的域名")
        }
        val rule = declared?.domainForHost(host)
            ?: return MiniAppNetworkPermissionDecision.Denied(
                code = "DOMAIN_NOT_DECLARED",
                message = "该域名未在小工具权限清单中声明：$host",
                host = host,
            )
        if (allowOnceBypass) {
            return MiniAppNetworkPermissionDecision.Allow(host = host, reason = rule.reason)
        }
        if (grant.networkPaused) {
            return MiniAppNetworkPermissionDecision.Denied(
                code = "PERMISSION_PAUSED",
                message = "该小工具的公开联网权限已暂停，可在权限设置中重新开启",
                host = host,
            )
        }
        val hasNetworkPrivilege = grant.networkAllowed || grant.aiMode == MiniAppAiMode.FULL
        if (!hasNetworkPrivilege) {
            return MiniAppNetworkPermissionDecision.RequirePermission(host = host, reason = rule.reason)
        }
        val hostAllowed = if (grant.domainScopeRestricted || grant.allowedDomains.isNotEmpty()) {
            host in grant.allowedDomains
        } else {
            true
        }
        return if (hostAllowed) {
            MiniAppNetworkPermissionDecision.Allow(host = host, reason = rule.reason)
        } else {
            MiniAppNetworkPermissionDecision.RequirePermission(host = host, reason = rule.reason)
        }
    }

    /**
     * Reconciles local grants when a mini app definition is updated so adding a new domain
     * or newly enabling AI / vision NEVER silently escalates privileges.
     */
    fun reconcileOnUpdate(
        oldDeclared: MiniAppDeclaredPermissions?,
        newDeclared: MiniAppDeclaredPermissions?,
        existing: MiniAppPermissionGrant,
    ): MiniAppPermissionGrant {
        if (newDeclared == null || newDeclared.isEmpty()) {
            return MiniAppPermissionGrant.EMPTY
        }
        val oldAiEnabled = oldDeclared?.aiEnabled == true
        val newAiEnabled = newDeclared.aiEnabled
        val oldVision = oldDeclared?.visionEnabled == true
        val newVision = newDeclared.visionEnabled

        val nextAiMode = when {
            !newAiEnabled -> MiniAppAiMode.UNSET
            !oldAiEnabled -> MiniAppAiMode.UNSET
            !oldVision && newVision && existing.aiMode in setOf(MiniAppAiMode.MANUAL, MiniAppAiMode.FULL) -> MiniAppAiMode.UNSET
            else -> existing.aiMode
        }

        val oldHosts = oldDeclared?.declaredHosts().orEmpty()
        val newHosts = newDeclared.declaredHosts()
        val addedHosts = newHosts - oldHosts

        if (newHosts.isEmpty()) {
            return existing.copy(
                aiMode = nextAiMode,
                networkAllowed = false,
                allowedDomains = emptySet(),
                networkPaused = false,
                domainScopeRestricted = false,
            )
        }

        val previouslyEffectiveHosts: Set<String> = when {
            existing.networkPaused -> emptySet()
            existing.domainScopeRestricted || existing.allowedDomains.isNotEmpty() ->
                if (existing.networkAllowed || existing.aiMode == MiniAppAiMode.FULL) existing.allowedDomains intersect newHosts else emptySet()
            existing.networkAllowed || existing.aiMode == MiniAppAiMode.FULL -> oldHosts intersect newHosts
            else -> emptySet()
        }

        return if (addedHosts.isNotEmpty()) {
            // Keep existing approved domains working, but strictly block newly added domains until approved.
            existing.copy(
                aiMode = nextAiMode,
                networkAllowed = existing.networkAllowed && previouslyEffectiveHosts.isNotEmpty(),
                allowedDomains = previouslyEffectiveHosts,
                domainScopeRestricted = true,
            )
        } else {
            val prunedAllowed = existing.allowedDomains intersect newHosts
            existing.copy(
                aiMode = nextAiMode,
                allowedDomains = prunedAllowed,
                domainScopeRestricted = existing.domainScopeRestricted && prunedAllowed.isNotEmpty(),
            )
        }
    }

    /** Sanitizes a user-submitted grant update against the app's declared permissions. */
    fun sanitizeGrantForDeclared(
        declared: MiniAppDeclaredPermissions?,
        grant: MiniAppPermissionGrant,
    ): MiniAppPermissionGrant {
        if (declared == null || declared.isEmpty()) return MiniAppPermissionGrant.EMPTY
        val hosts = declared.declaredHosts()
        val cleanAiMode = if (declared.aiEnabled) grant.aiMode else MiniAppAiMode.UNSET
        val cleanDomains = grant.allowedDomains.filterTo(linkedSetOf()) { it in hosts }
        val cleanNetworkAllowed = hosts.isNotEmpty() && grant.networkAllowed && !grant.networkPaused
        val cleanNetworkPaused = hosts.isNotEmpty() && grant.networkPaused
        val restricted = hosts.isNotEmpty() && (grant.domainScopeRestricted || (cleanDomains.isNotEmpty() && cleanDomains.size < hosts.size))
        return MiniAppPermissionGrant(
            aiMode = cleanAiMode,
            networkAllowed = cleanNetworkAllowed,
            allowedDomains = cleanDomains,
            networkPaused = cleanNetworkPaused,
            domainScopeRestricted = restricted,
        )
    }
}
