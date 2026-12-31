package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** No user-supplied string is ever resolved as a filesystem path. */
class MiniAppStore(private val directory: Path, private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        // Generous OOM-safety ceilings only; no small artificial quotas or item-count caps.
        const val PACKAGE_BYTES = 16 * 1024 * 1024
        const val HTML_MAX_CHARS = 16 * 1024 * 1024
        const val VALUE_BYTES = 4 * 1024 * 1024
        const val DATA_BYTES = 64 * 1024 * 1024
        const val TOTAL_BYTES = 256 * 1024 * 1024
        const val BRIDGE_CALL_BYTES = 8 * 1024 * 1024
        const val MAX_MEDIA_BYTES = 16 * 1024 * 1024
        const val MEDIA_DIR_NAME = "miniapps-media"
        const val HISTORY_DIR_NAME = "miniapps-history"
        /** Older versions kept for each app. */
        const val HISTORY_VERSIONS = 10
        const val HISTORY_BYTES = 24L * 1024 * 1024
        const val NOTE_CHARS = 80
        private const val MAX_JSON_DEPTH = 64

        private val identifier = Regex("[a-z][a-z0-9_-]{0,47}")
        private val keyPattern = Regex("[A-Za-z0-9_-]{1,64}")
        private val mediaIdPattern = Regex("[A-Za-z0-9_-]{1,64}")
        private val mediaPathPattern = Regex("^/media/([A-Za-z0-9_-]{1,64})\\.jpg$")

        fun id(value: String) = value.also { require(identifier.matches(it)) { "无效的小工具 ID" } }
        fun key(value: String) = value.also { require(keyPattern.matches(it)) { "无效的数据键" } }
        fun mediaId(value: String) = value.also { require(mediaIdPattern.matches(it)) { "无效的媒体 ID" } }
        fun parseMediaPath(path: String?): String? {
            if (path.isNullOrEmpty()) return null
            val match = mediaPathPattern.matchEntire(path) ?: return null
            return runCatching { mediaId(match.groupValues[1]) }.getOrNull()
        }

        fun parse(raw: String, cap: Int): JsonElement {
            require(raw.length <= cap && raw.toByteArray().size <= cap) { "内容超出安全解析上限" }
            var depth = 0
            var quoted = false
            var escaped = false
            for (ch in raw) {
                if (escaped) escaped = false
                else if (quoted && ch == '\\') escaped = true
                else if (ch == '"') quoted = !quoted
                else if (!quoted && (ch == '{' || ch == '[')) require(++depth <= MAX_JSON_DEPTH) { "结构嵌套过深" }
                else if (!quoted && (ch == '}' || ch == ']')) depth--
            }
            return Json.parseToJsonElement(raw)
        }
        private fun string(row: JsonObject, field: String, max: Int, min: Int = 1): String {
            val p = row[field] as? JsonPrimitive
            require(p != null && p.isString && p.content.length in min..max) { "字段无效：$field" }
            return p.content
        }
        private fun positive(row: JsonObject, field: String): Long {
            val p = row[field] as? JsonPrimitive
            require(p != null && !p.isString && (p.longOrNull ?: 0) > 0) { "字段无效：$field" }
            return p.long
        }
        private val jsonNumber = Regex("-?(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?")
        private val editable = setOf("id", "name", "icon", "description", "html")
        private val optionalDefKeys = setOf("iconMediaId", "sourceSessionId", "sourceBuddyId", "permissions")
        private const val GRANTS_FILE_NAME = "mini-apps-grants.json"
        private const val MAX_GRANTS_BYTES = 1 * 1024 * 1024
        private val historyFile = Regex("([1-9][0-9]{0,9})\\.json")
        /** What an update can change and a restore brings back. The photo icon and the data stay as they are. */
        private val versioned = listOf("name", "icon", "description", "html", "permissions")
        private fun sessionMeta(value: String, field: String): String {
            require(value.isNotBlank() && value.length <= 128 && value.none { it.isISOControl() }) { "字段无效：$field" }
            return value
        }
        private fun definition(row: JsonObject): JsonObject {
            val required = editable + setOf("createdAt", "updatedAt", "version")
            require(row.keys.containsAll(required) && (required + optionalDefKeys).containsAll(row.keys)) { "定义包字段不匹配" }
            id(string(row, "id", 48)); string(row, "name", 64); string(row, "icon", 16)
            string(row, "description", 240, 0); string(row, "html", HTML_MAX_CHARS)
            if ("iconMediaId" in row) {
                mediaId(string(row, "iconMediaId", 64))
            }
            if ("sourceSessionId" in row) {
                sessionMeta(string(row, "sourceSessionId", 128), "sourceSessionId")
            }
            if ("sourceBuddyId" in row) {
                sessionMeta(string(row, "sourceBuddyId", 128), "sourceBuddyId")
            }
            if ("permissions" in row) {
                MiniAppDeclaredPermissions.parseAndNormalize(row.getValue("permissions"))
            }
            require(positive(row, "updatedAt") >= positive(row, "createdAt"))
            require(positive(row, "version") < Int.MAX_VALUE)
            require(row.toString().toByteArray().size <= PACKAGE_BYTES) { "定义包超出安全上限" }
            return row
        }
        private fun boundedValue(v: JsonElement) = parse(v.toString(), VALUE_BYTES).also { value ->
            fun depth(e: JsonElement, n: Int) {
                require(n <= MAX_JSON_DEPTH) { "数据嵌套过深" }
                when (e) {
                    is JsonObject -> e.values.forEach { depth(it, n + 1) }
                    is JsonArray -> e.forEach { depth(it, n + 1) }
                    is JsonPrimitive -> require(e.isString || e === JsonNull || e.booleanOrNull != null ||
                        jsonNumber.matches(e.content) && e.doubleOrNull?.isFinite() == true) { "数据须是有效的 JSON 值" }
                }
            }
            depth(value, 1)
        }
        private fun validateData(data: JsonObject) {
            require(data.keys == setOf("kv", "records") && data.toString().toByteArray().size <= DATA_BYTES) { "数据超出安全容量上限" }
            val kv = data.getValue("kv").jsonObject
            kv.forEach { (k, v) -> key(k); boundedValue(v) }
            val records = data.getValue("records").jsonArray
            require(records.distinctBy { it.jsonObject["id"] }.size == records.size)
            records.forEach { element ->
                val record = element.jsonObject
                require(record.keys == setOf("id", "at", "value"))
                key(string(record, "id", 64)); positive(record, "at"); boundedValue(record.getValue("value"))
            }
        }
        fun validateSnapshot(raw: String): JsonObject = parse(raw, TOTAL_BYTES).jsonObject.also { apps ->
            apps.forEach { (k, value) ->
                val row = value.jsonObject
                require(row.keys == setOf("definition", "data"))
                require(definition(row.getValue("definition").jsonObject)["id"] == JsonPrimitive(id(k)))
                validateData(row.getValue("data").jsonObject)
            }
        }
        private fun capabilityFields(def: JsonObject, grant: MiniAppPermissionGrant? = null): Map<String, JsonElement> {
            val declared = MiniAppDeclaredPermissions.fromDefinition(def)
            val tier = declared?.capabilityTier() ?: MiniAppCapabilityTier.OFFLINE
            val extra = LinkedHashMap<String, JsonElement>()
            extra["capabilityTier"] = JsonPrimitive(tier.wire)
            if (declared != null && !declared.isEmpty()) {
                extra["declaredPermissions"] = declared.toJson()
                extra["permissionGrant"] = (grant ?: MiniAppPermissionGrant.EMPTY).toJson()
            }
            return extra
        }
        private fun emptyData() = buildJsonObject { put("kv", JsonObject(emptyMap())); put("records", JsonArray(emptyList())) }
        fun summary(def: JsonObject, grant: MiniAppPermissionGrant? = null) = JsonObject((def - "html") + capabilityFields(def, grant))
        fun summary(def: JsonObject, data: JsonObject, grant: MiniAppPermissionGrant? = null): JsonObject = JsonObject(
            (def - "html") + mapOf(
                "kvCount" to JsonPrimitive(data.getValue("kv").jsonObject.size),
                "recordCount" to JsonPrimitive(data.getValue("records").jsonArray.size),
            ) + capabilityFields(def, grant)
        )
    }

    private val file = directory.resolve("mini-apps.json")
    private val grantsFile = directory.resolve(GRANTS_FILE_NAME)
    private val mediaRoot: Path = directory.resolve(MEDIA_DIR_NAME).normalize()
    // One small file per version: mini-apps.json is rewritten on every data write and must stay light.
    private val historyRoot: Path = directory.resolve(HISTORY_DIR_NAME).normalize()
    private var apps = if (Files.exists(file)) {
        val bytes = if (Files.size(file) <= TOTAL_BYTES) Files.readAllBytes(file) else null
        try {
            validateSnapshot(requireNotNull(bytes).decodeToString(throwOnInvalidSequence = true))
        } catch (badSnapshot: Exception) {
            // Keep the damaged source for recovery. Never overwrite on an I/O failure.
            if (StorageMigrator.quarantineCorruptFile(file) == null) throw badSnapshot
            JsonObject(emptyMap())
        }
    } else JsonObject(emptyMap())
    private var grants: MutableMap<String, MiniAppPermissionGrant> = loadGrants()
    private val leases = mutableMapOf<String, Any>()

    private fun loadGrants(): MutableMap<String, MiniAppPermissionGrant> {
        if (!Files.exists(grantsFile)) return mutableMapOf()
        val bytes = if (Files.size(grantsFile) <= MAX_GRANTS_BYTES) Files.readAllBytes(grantsFile) else null
        return try {
            val root = parse(requireNotNull(bytes).decodeToString(throwOnInvalidSequence = true), MAX_GRANTS_BYTES).jsonObject
            val parsed = mutableMapOf<String, MiniAppPermissionGrant>()
            root.forEach { (appId, value) ->
                if (apps.containsKey(appId)) {
                    val declared = MiniAppDeclaredPermissions.fromDefinition(apps[appId]?.jsonObject?.get("definition")?.jsonObject)
                    val grant = MiniAppPermissionPolicy.sanitizeGrantForDeclared(declared, MiniAppPermissionGrant.fromJson(value))
                    if (!grant.isDefaultEmpty()) {
                        parsed[appId] = grant
                    }
                }
            }
            parsed
        } catch (_: Exception) {
            // Fail closed on corrupt grant file: quarantine and revert to unauthorized defaults.
            runCatching { StorageMigrator.quarantineCorruptFile(grantsFile) }
            mutableMapOf()
        }
    }

    private fun persistGrants() {
        if (grants.isEmpty()) {
            runCatching { Files.deleteIfExists(grantsFile) }
            return
        }
        val payload = buildJsonObject {
            grants.toSortedMap().forEach { (appId, grant) ->
                if (!grant.isDefaultEmpty()) {
                    put(appId, grant.toJson())
                }
            }
        }
        if (payload.isEmpty()) {
            runCatching { Files.deleteIfExists(grantsFile) }
            return
        }
        val bytes = payload.toString().toByteArray()
        require(bytes.size <= MAX_GRANTS_BYTES) { "权限授权记录超出安全上限" }
        Files.createDirectories(directory)
        StorageMigrator.atomicWriteBytes(grantsFile, bytes, ".mini-grants-", requireAtomicMove = true)
    }

    private fun clearGrantLocked(appId: String) {
        if (grants.remove(appId) != null) {
            persistGrants()
        }
    }

    private fun persist(next: JsonObject) {
        val bytes = next.toString().toByteArray()
        require(bytes.size <= TOTAL_BYTES) { "小工具总数据超出安全上限" }
        Files.createDirectories(directory)
        StorageMigrator.atomicWriteBytes(file, bytes, ".mini-", requireAtomicMove = true)
        apps = next
    }
    private fun row(appId: String) = apps[id(appId)]?.jsonObject ?: error("找不到小工具")

    private fun resolvedAppMediaDir(appId: String): Path {
        val safeId = id(appId)
        val dir = mediaRoot.resolve(safeId).normalize()
        check(dir.parent == mediaRoot) { "非法媒体目录" }
        return dir
    }

    private fun resolvedMediaFile(appId: String, mediaId: String): Path {
        val dir = resolvedAppMediaDir(appId)
        val safeMedia = mediaId(mediaId)
        val target = dir.resolve("$safeMedia.jpg").normalize()
        check(target.parent == dir) { "非法媒体路径" }
        return target
    }

    private fun deleteDirectoryRecursively(dir: Path) {
        if (!Files.exists(dir)) return
        Files.walk(dir).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { path ->
                runCatching { Files.deleteIfExists(path) }
            }
        }
    }

    private fun historyDir(appId: String): Path {
        val dir = historyRoot.resolve(id(appId)).normalize()
        check(dir.parent == historyRoot) { "非法历史目录" }
        return dir
    }

    /** Newest first. A file for the current version is left over from an update that was not saved. */
    private fun history(appId: String): List<Pair<Long, Path>> {
        val dir = historyDir(appId)
        if (!Files.isDirectory(dir)) return emptyList()
        val current = positive(export(appId), "version")
        return Files.list(dir).use { files ->
            files.collect(java.util.stream.Collectors.toList()).mapNotNull { path ->
                historyFile.matchEntire(path.fileName.toString())?.groupValues?.get(1)?.toLong()?.let { it to path }
            }
        }.filter { it.first < current }.sortedByDescending { it.first }
    }

    private fun readVersion(path: Path): JsonObject? = runCatching {
        require(Files.size(path) <= PACKAGE_BYTES + 4_096L)
        val saved = parse(Files.readAllBytes(path).decodeToString(throwOnInvalidSequence = true), PACKAGE_BYTES + 4_096).jsonObject
        saved.also { definition(it.getValue("definition").jsonObject) }
    }.getOrNull()

    private fun keepVersion(previous: JsonObject, note: String?, restored: Long?) {
        val appId = previous.getValue("id").jsonPrimitive.content
        val dir = historyDir(appId)
        val bytes = buildJsonObject {
            put("definition", previous)
            note?.map { if (it.isISOControl()) ' ' else it }?.joinToString("")?.trim()?.take(NOTE_CHARS)?.takeIf(String::isNotEmpty)?.let { put("note", it) }
            restored?.let { put("restored", it) }
        }.toString().toByteArray()
        Files.createDirectories(dir)
        StorageMigrator.atomicWriteBytes(dir.resolve("${positive(previous, "version")}.json"), bytes, ".version-", requireAtomicMove = true)
        var total = bytes.size.toLong()
        // The file just written is not in history() yet: the app is still on that version.
        history(appId).forEachIndexed { index, (_, path) ->
            total += Files.size(path)
            if (index >= HISTORY_VERSIONS - 1 || total > HISTORY_BYTES) runCatching { Files.deleteIfExists(path) }
        }
    }

    /** Older versions, newest first, without their code. [note] says what the change after that version did. */
    @Synchronized fun versions(appId: String): JsonArray = JsonArray(history(id(appId)).mapNotNull { (version, path) ->
        val saved = readVersion(path) ?: return@mapNotNull null
        val def = saved.getValue("definition").jsonObject
        buildJsonObject {
            put("version", version); put("name", def.getValue("name")); put("updatedAt", def.getValue("updatedAt"))
            put("chars", def.getValue("html").jsonPrimitive.content.length)
            saved["note"]?.let { put("note", it) }
        }
    })

    /** The definition fields that bring back [version]. Without one: a step back, and further back after each restore. */
    @Synchronized fun versionFields(appId: String, version: Long? = null): Pair<Long, JsonObject> {
        val saved = history(id(appId)).asSequence().mapNotNull { (number, path) -> readVersion(path)?.let { number to it } }.toList()
        val before = if (version == null) (saved.firstOrNull()?.second?.get("restored") as? JsonPrimitive)?.longOrNull else null
        val found = saved.firstOrNull { (number, _) -> if (version != null) number == version else before == null || number < before }
            ?: throw IllegalArgumentException(if (version == null) "没有更早的版本可以恢复了" else "找不到第 $version 版，可能已经太旧被清掉了")
        return found.first to fieldsOf(found.second.getValue("definition").jsonObject)
    }
    private fun fieldsOf(def: JsonObject) = buildJsonObject {
        put("id", def.getValue("id"))
        versioned.forEach { put(it, def[it] ?: JsonNull) }
    }
    /** The current fields with [changes] on top, ready for [define]. */
    @Synchronized fun currentFields(appId: String, changes: Map<String, JsonElement> = emptyMap()) = JsonObject(fieldsOf(export(id(appId))) + changes)

    /** Data and the photo icon stay. The version being replaced goes into the history, so this can be undone too. */
    @Synchronized fun restoreVersion(appId: String, version: Long? = null): JsonObject {
        val (number, fields) = versionFields(appId, version)
        return define(fields, true, "恢复到第 $number 版", restored = number)
    }

    /** One app with its records in a store of its own, for trying the page out. Photos stay here, permissions are not taken along. */
    @Synchronized fun copyTo(appId: String, directory: Path): MiniAppStore =
        MiniAppStore(directory, clock).also { it.persist(JsonObject(mapOf(appId to row(appId)))) }

    @Synchronized fun snapshot() = apps.toString()
    @Synchronized fun restore(raw: String) {
        val validated = validateSnapshot(raw)
        persist(validated)
        leases.clear()
        // Version numbers now follow the backup, so older local versions no longer line up.
        deleteDirectoryRecursively(historyRoot)
        if (grants.isNotEmpty()) {
            grants.clear()
            persistGrants()
        }
        if (Files.isDirectory(mediaRoot)) {
            Files.list(mediaRoot).use { entries ->
                entries.forEach { child ->
                    val name = child.fileName?.toString()
                    if (name == null || !validated.containsKey(name)) {
                        deleteDirectoryRecursively(child)
                    }
                }
            }
        }
    }
    @Synchronized fun list() = JsonArray(apps.values.map {
        val entry = it.jsonObject
        val def = entry.getValue("definition").jsonObject
        val appId = def.getValue("id").jsonPrimitive.content
        val older = history(appId).size
        val row = summary(def, entry.getValue("data").jsonObject, grants[appId])
        if (older > 0) JsonObject(row + ("olderVersions" to JsonPrimitive(older))) else row
    })
    @Synchronized fun export(appId: String) = row(appId).getValue("definition").jsonObject
    @Synchronized fun data(appId: String) = row(appId).getValue("data").jsonObject
    @Synchronized fun declaredPermissions(appId: String): MiniAppDeclaredPermissions? =
        MiniAppDeclaredPermissions.fromDefinition(export(appId))
    @Synchronized fun getGrant(appId: String): MiniAppPermissionGrant {
        val safeId = id(appId)
        row(safeId)
        return grants[safeId] ?: MiniAppPermissionGrant.EMPTY
    }
    @Synchronized fun permissionsInfo(appId: String): JsonObject {
        val safeId = id(appId)
        val declared = declaredPermissions(safeId)
        val tier = declared?.capabilityTier() ?: MiniAppCapabilityTier.OFFLINE
        val grant = grants[safeId] ?: MiniAppPermissionGrant.EMPTY
        return buildJsonObject {
            put("id", safeId)
            put("capabilityTier", tier.wire)
            if (declared != null && !declared.isEmpty()) {
                put("declaredPermissions", declared.toJson())
                put("permissionGrant", grant.toJson())
            }
        }
    }
    @Synchronized fun setGrant(appId: String, grant: MiniAppPermissionGrant): JsonObject {
        val safeId = id(appId)
        val declared = declaredPermissions(safeId)
        val sanitized = MiniAppPermissionPolicy.sanitizeGrantForDeclared(declared, grant)
        if (sanitized.isDefaultEmpty()) {
            grants.remove(safeId)
        } else {
            grants[safeId] = sanitized
        }
        persistGrants()
        return permissionsInfo(safeId)
    }
    @Synchronized fun setGrantJson(appId: String, grantJson: String): JsonObject {
        val parsed = MiniAppPermissionGrant.fromJson(parse(grantJson, 16_384))
        return setGrant(appId, parsed)
    }
    @Synchronized fun importNew(raw: String): JsonObject {
        val parsed = definition(parse(raw, PACKAGE_BYTES).jsonObject)
        val normalized = if ("permissions" in parsed) {
            val perms = MiniAppDeclaredPermissions.parseAndNormalize(parsed.getValue("permissions"))
            buildJsonObject {
                parsed.forEach { (k, v) -> if (k != "permissions") put(k, v) }
                if (!perms.isEmpty()) put("permissions", perms.toJson())
            }
        } else {
            parsed
        }
        val appId = normalized.getValue("id").jsonPrimitive.content
        // Always start imported packages completely unauthorized.
        clearGrantLocked(appId)
        return save(definition(normalized), false)
    }
    /** [baseVersion] refuses the update when the app changed since the caller read it. */
    @Synchronized fun define(fields: JsonObject, update: Boolean, note: String? = null, baseVersion: Long? = null, restored: Long? = null): JsonObject {
        require(fields.keys.containsAll(editable) && (editable + optionalDefKeys).containsAll(fields.keys))
        val appId = id(string(fields, "id", 48))
        val previous = if (update) export(appId) else null
        check(baseVersion == null || previous != null && positive(previous, "version") == baseVersion) { "小工具刚刚被改过，请重新读取代码再改" }
        val oldDeclared = MiniAppDeclaredPermissions.fromDefinition(previous)
        val now = maxOf(clock(), previous?.let { positive(it, "updatedAt") } ?: 1L)
        val def = buildJsonObject {
            fields.forEach { (k, v) ->
                if (k != "permissions") put(k, v)
            }
            if ("permissions" in fields) {
                val rawPerms = fields.getValue("permissions")
                if (rawPerms !== JsonNull) {
                    val normalizedPerms = MiniAppDeclaredPermissions.parseAndNormalize(rawPerms)
                    if (!normalizedPerms.isEmpty()) {
                        put("permissions", normalizedPerms.toJson())
                    }
                }
            } else {
                previous?.get("permissions")?.let { put("permissions", it) }
            }
            if ("iconMediaId" !in fields) {
                previous?.get("iconMediaId")?.let { put("iconMediaId", it) }
            }
            if ("sourceSessionId" !in fields) {
                previous?.get("sourceSessionId")?.let { put("sourceSessionId", it) }
            }
            if ("sourceBuddyId" !in fields) {
                previous?.get("sourceBuddyId")?.let { put("sourceBuddyId", it) }
            }
            put("createdAt", previous?.getValue("createdAt") ?: JsonPrimitive(now)); put("updatedAt", now)
            put("version", 1L + (previous?.let { positive(it, "version") } ?: 0L))
        }
        val validated = definition(def)
        if (previous != null && versioned.any { previous[it] != validated[it] }) keepVersion(previous, note, restored)
        if (update) {
            val newDeclared = MiniAppDeclaredPermissions.fromDefinition(validated)
            val existingGrant = grants[appId] ?: MiniAppPermissionGrant.EMPTY
            val reconciled = MiniAppPermissionPolicy.reconcileOnUpdate(oldDeclared, newDeclared, existingGrant)
            if (reconciled != existingGrant) {
                if (reconciled.isDefaultEmpty()) grants.remove(appId) else grants[appId] = reconciled
                persistGrants()
            }
        } else {
            clearGrantLocked(appId)
        }
        return save(validated, update)
    }
    @Synchronized fun setIconPhoto(appId: String, jpegBytes: ByteArray): JsonObject {
        val safeId = id(appId)
        val previous = export(safeId)
        val oldMediaId = previous["iconMediaId"]?.let { (it as? JsonPrimitive)?.contentOrNull }
        val newMediaId = savePhoto(safeId, jpegBytes, "icon_" + UUID.randomUUID().toString().replace("-", "").take(16))
        val now = maxOf(clock(), positive(previous, "updatedAt"))
        val updatedDef = buildJsonObject {
            previous.forEach { (k, v) ->
                if (k != "iconMediaId" && k != "updatedAt" && k != "version") put(k, v)
            }
            put("iconMediaId", newMediaId)
            put("updatedAt", now)
            put("version", 1L + positive(previous, "version"))
        }
        val res = save(definition(updatedDef), update = true)
        if (oldMediaId != null && oldMediaId != newMediaId) {
            runCatching { deletePhoto(safeId, oldMediaId) }
        }
        return res
    }
    private fun save(def: JsonObject, update: Boolean): JsonObject {
        val appId = def.getValue("id").jsonPrimitive.content
        require(update || !apps.containsKey(appId)) { "此 ID 已存在" }
        if (!update) deleteDirectoryRecursively(historyDir(appId))
        val row = buildJsonObject { put("definition", def); put("data", if (update) data(appId) else emptyData()) }
        persist(JsonObject(apps + (appId to row))); leases.remove(appId)
        return summary(def, grants[appId])
    }
    @Synchronized fun delete(appId: String) {
        val safeId = id(appId)
        row(safeId)
        persist(JsonObject(apps - safeId))
        leases.remove(safeId)
        clearGrantLocked(safeId)
        deleteDirectoryRecursively(resolvedAppMediaDir(safeId))
        deleteDirectoryRecursively(historyDir(safeId))
    }
    private fun setData(appId: String, data: JsonObject) {
        validateData(data)
        persist(JsonObject(apps + (appId to JsonObject(row(appId) + ("data" to data)))))
    }
    @Synchronized fun clear(appId: String) {
        val safeId = id(appId)
        val keepIconId = export(safeId)["iconMediaId"]?.let { (it as? JsonPrimitive)?.contentOrNull }
        setData(safeId, emptyData())
        leases.remove(safeId)
        val dir = resolvedAppMediaDir(safeId)
        if (keepIconId == null) {
            deleteDirectoryRecursively(dir)
        } else if (Files.isDirectory(dir)) {
            val keepFile = "$keepIconId.jpg"
            Files.list(dir).use { stream ->
                stream.forEach { child ->
                    if (child.fileName?.toString() != keepFile) {
                        deleteDirectoryRecursively(child)
                    }
                }
            }
        }
    }
    @Synchronized fun set(appId: String, k: String, value: JsonElement, replace: Boolean) {
        val data = data(appId)
        val kv = data.getValue("kv").jsonObject
        require(replace || !kv.containsKey(key(k))) { "已有值，替换需要确认" }
        setData(appId, JsonObject(data + ("kv" to JsonObject(kv + (key(k) to boundedValue(value))))))
    }
    @Synchronized fun append(appId: String, value: JsonElement): JsonObject {
        val data = data(appId)
        val record = buildJsonObject { put("id", UUID.randomUUID().toString()); put("at", clock()); put("value", boundedValue(value)) }
        setData(appId, JsonObject(data + ("records" to JsonArray(data.getValue("records").jsonArray + record))))
        return record
    }
    @Synchronized fun appendMany(appId: String, values: List<JsonElement>): JsonObject {
        require(values.isNotEmpty()) { "批量写入数组不能为空" }
        val data = data(appId)
        val existing = data.getValue("records").jsonArray
        val now = clock()
        val added = values.map { value ->
            buildJsonObject {
                put("id", UUID.randomUUID().toString())
                put("at", now)
                put("value", boundedValue(value))
            }
        }
        val combined = JsonArray(existing + added)
        setData(appId, JsonObject(data + ("records" to combined)))
        return buildJsonObject {
            put("addedCount", added.size)
            put("totalRecords", combined.size)
            put("firstId", added.first().getValue("id"))
            put("lastId", added.last().getValue("id"))
        }
    }
    @Synchronized fun removeRecord(appId: String, recordId: String) {
        val data = data(appId)
        val records = data.getValue("records").jsonArray
        val remaining = records.filterNot { it.jsonObject["id"] == JsonPrimitive(key(recordId)) }
        require(remaining.size != records.size) { "找不到记录" }
        setData(appId, JsonObject(data + ("records" to JsonArray(remaining))))
    }

    @Synchronized fun savePhoto(appId: String, jpegBytes: ByteArray, customMediaId: String? = null): String {
        val safeId = id(appId)
        row(safeId)
        require(jpegBytes.size in 3..MAX_MEDIA_BYTES) { "图片大小超出安全范围" }
        require(jpegBytes[0] == 0xFF.toByte() && jpegBytes[1] == 0xD8.toByte()) { "仅支持 JPEG 图片保存" }
        val mid = customMediaId?.let(::mediaId) ?: ("img_" + UUID.randomUUID().toString().replace("-", "").take(20))
        val target = resolvedMediaFile(safeId, mid)
        Files.createDirectories(target.parent)
        StorageMigrator.atomicWriteBytes(target, jpegBytes, ".img-", requireAtomicMove = true)
        return mid
    }

    @Synchronized fun resolvePhoto(appId: String, mediaId: String): Path? {
        val safeId = id(appId)
        if (!apps.containsKey(safeId)) return null
        val target = resolvedMediaFile(safeId, mediaId)
        return if (Files.isRegularFile(target)) target else null
    }

    @Synchronized fun listPhotos(appId: String): JsonArray {
        val safeId = id(appId)
        row(safeId)
        val dir = resolvedAppMediaDir(safeId)
        if (!Files.isDirectory(dir)) return JsonArray(emptyList())
        val items = mutableListOf<Pair<Long, JsonObject>>()
        Files.list(dir).use { stream ->
            stream.forEach { path ->
                if (!Files.isRegularFile(path)) return@forEach
                val fileName = path.fileName?.toString() ?: return@forEach
                if (!fileName.endsWith(".jpg")) return@forEach
                val mid = fileName.removeSuffix(".jpg")
                if (!mediaIdPattern.matches(mid)) return@forEach
                val mtime = runCatching { Files.getLastModifiedTime(path).toMillis() }.getOrDefault(0L)
                val size = runCatching { Files.size(path) }.getOrDefault(0L)
                items += mtime to buildJsonObject {
                    put("id", mid)
                    put("url", "/media/$mid.jpg")
                    put("size", size)
                }
            }
        }
        return JsonArray(items.sortedBy { it.first }.map { it.second })
    }

    @Synchronized fun deletePhoto(appId: String, mediaId: String): Boolean {
        val safeId = id(appId)
        row(safeId)
        val target = resolvedMediaFile(safeId, mediaId)
        return Files.deleteIfExists(target)
    }

    /** A replacement, removal or restore revokes handles held by already-open pages. */
    @Synchronized fun open(appId: String): Pair<JsonObject, Any> = export(appId) to leases.getOrPut(appId) { Any() }
    @Synchronized fun <T> withPage(appId: String, lease: Any, action: MiniAppStore.() -> T): T {
        check(leases[id(appId)] === lease) { "小工具已变更，请重新打开" }
        return action()
    }
}

object MiniAppShortcutContract {
    const val ACTION_OPEN_MINIAPP = "com.dshpocket.action.OPEN_MINIAPP"
    const val EXTRA_MINIAPP_ID = "rurea_miniapp_id"
    const val URI_SCHEME = "rurea-miniapp"
    const val URI_HOST = "open"
    const val SHORTCUT_ID_PREFIX = "miniapp-"
    val HAPTIC_STYLES = setOf("light", "medium", "success")

    fun shortcutId(appId: String): String = SHORTCUT_ID_PREFIX + MiniAppStore.id(appId)

    fun buildUri(appId: String): String = "$URI_SCHEME://$URI_HOST/${MiniAppStore.id(appId)}"

    fun parseLaunchId(action: String?, uriString: String?, extraId: String?): String? {
        val uriMatch = uriString?.let { raw ->
            val prefix = "$URI_SCHEME://$URI_HOST/"
            if (raw.startsWith(prefix)) raw.removePrefix(prefix).substringBefore('?').substringBefore('#') else null
        }
        val candidate = when {
            !uriMatch.isNullOrEmpty() -> uriMatch
            action == ACTION_OPEN_MINIAPP && !extraId.isNullOrEmpty() -> extraId
            else -> null
        } ?: return null
        return runCatching { MiniAppStore.id(candidate) }.getOrNull()
    }

    fun normalizeHapticStyle(style: String?): String {
        if (style == null || style.isEmpty()) return "light"
        require(style in HAPTIC_STYLES) { "不支持的触感类型：$style" }
        return style
    }
}

enum class ShortcutPinPermission(val wire: String) {
    ALLOWED("allowed"),
    ASK("ask"),
    DENIED("denied"),
    UNKNOWN("unknown"),
}

/**
 * Pure-JVM classifier for Xiaomi HyperOS / MIUI private `OP_INSTALL_SHORTCUT` (10017)
 * AppOps permission checks so silent rejections are detected before calling requestPinShortcut.
 */
object MiniAppShortcutPermissionPolicy {
    const val MIUI_OP_INSTALL_SHORTCUT = 10017
    const val APP_OPS_MODE_ALLOWED = 0
    const val APP_OPS_MODE_IGNORED = 1
    const val APP_OPS_MODE_ERRORED = 2
    const val APP_OPS_MODE_DEFAULT = 3
    const val APP_OPS_MODE_ASK = 5

    private val XIAOMI_BRANDS = setOf("xiaomi", "redmi", "poco")

    fun isXiaomiRom(manufacturer: String?, brand: String?, miuiVersion: String?): Boolean {
        val m = manufacturer?.trim()?.lowercase().orEmpty()
        val b = brand?.trim()?.lowercase().orEmpty()
        val v = miuiVersion?.trim().orEmpty()
        return v.isNotEmpty() || m in XIAOMI_BRANDS || b in XIAOMI_BRANDS
    }

    fun classifyMiuiOpMode(opMode: Int?): ShortcutPinPermission = when (opMode) {
        APP_OPS_MODE_ALLOWED -> ShortcutPinPermission.ALLOWED
        APP_OPS_MODE_IGNORED, APP_OPS_MODE_ERRORED -> ShortcutPinPermission.DENIED
        APP_OPS_MODE_ASK -> ShortcutPinPermission.ASK
        else -> ShortcutPinPermission.UNKNOWN
    }
}
