package com.dshpocket.agent

import android.net.Uri
import android.provider.OpenableColumns
import com.dshpocket.agent.AgentRuntime.Companion.BUDDY_SCOPE
import com.dshpocket.agent.AgentRuntime.Companion.GLOBAL_SCOPE
import com.dshpocket.agent.AgentRuntime.Companion.MAX_PREPARED_SKILLS
import com.dshpocket.agent.AgentRuntime.Companion.PREPARED_SKILL_TTL_MS
import com.dshpocket.agent.core.AppCatalog
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

// Skills of the conversation: listing, previewing, installing and their scope.

fun AgentRuntime.listSkills(): JSONArray = skills.list()

fun AgentRuntime.visibleSkillPackageDirectories(sessionId: String?): List<File> {
    val owner = if (sessionId == null) {
        null
    } else {
        require(thread.hasSession(sessionId)) { "SESSION_DELETED" }
        thread.buddyOf(sessionId)
    }
    return skills.visiblePackageDirectories(owner)
}

fun AgentRuntime.visibleSkillPackageMounts(sessionId: String?): List<com.dshpocket.agent.core.SandboxSkillMount> {
    val owner = if (sessionId == null) {
        null
    } else {
        require(thread.hasSession(sessionId)) { "SESSION_DELETED" }
        thread.buddyOf(sessionId)
    }
    return skills.visiblePackageMounts(owner)
}

fun AgentRuntime.listSkillsForBuddy(buddyId: String?): JSONArray {
    val owner = validateSkillScope(if (buddyId.isNullOrBlank()) GLOBAL_SCOPE else BUDDY_SCOPE, buddyId)
    return skills.listForBuddy(owner)
}

fun AgentRuntime.previewSkill(id: String): JSONObject = skills.preview(id)

fun AgentRuntime.previewSkillFile(fileUri: String): JSONObject {
    val uri = Uri.parse(fileUri)
    require(uri.scheme == "content") { "choose a skill file from the system picker" }
    val displayName = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty()
    val importer = com.dshpocket.agent.core.SkillPackageImporter()
    val result = app.contentResolver.openInputStream(uri)?.use { input ->
        when {
            displayName.endsWith(".zip", ignoreCase = true) -> importer.previewZip(input)
            displayName.endsWith(".md", ignoreCase = true) -> importer.previewMarkdown(input, displayName)
            else -> throw IllegalArgumentException("choose a SKILL.md file or a ZIP package")
        }
    } ?: throw IllegalArgumentException("could not open selected skill file")
    val source = if (displayName.endsWith(".zip", ignoreCase = true)) "zip" else "local"
    return prepareSkillImport(result.copy(source = source))
}

fun AgentRuntime.previewSkillUrl(
    url: String,
    importer: com.dshpocket.agent.core.SkillPackageImporter = com.dshpocket.agent.core.SkillPackageImporter(),
): JSONObject = prepareSkillImport(importer.previewUrl(url).copy(source = "github"))

fun AgentRuntime.installPreparedSkill(token: String, scope: String, buddyId: String?): JSONObject {
    val cleanToken = token.trim()
    require(cleanToken.isNotEmpty()) { "skill preview expired" }
    val owner = validateSkillScope(scope, buddyId)
    synchronized(process.preparedSkillImports) {
        val prepared = process.preparedSkillImports[cleanToken] ?: throw IllegalArgumentException("skill preview expired")
        if (System.currentTimeMillis() - prepared.second > PREPARED_SKILL_TTL_MS) {
            process.preparedSkillImports.remove(cleanToken)
            throw IllegalArgumentException("skill preview expired")
        }
        val result = prepared.first
        val installed = skills.installStandardPackage(
            markdown = result.skillMarkdown,
            files = result.files,
            source = result.source,
            scope = if (owner == null) GLOBAL_SCOPE else BUDDY_SCOPE,
            buddyId = owner,
        )
        process.preparedSkillImports.remove(cleanToken)
        return installed
    }
}

fun AgentRuntime.importSkillMarkdown(markdown: String, scope: String, buddyId: String?): JSONObject {
    val owner = validateSkillScope(scope, buddyId)
    return skills.installStandardPackage(
        markdown = markdown,
        files = mapOf("SKILL.md" to markdown.toByteArray(Charsets.UTF_8)),
        source = "local",
        scope = if (owner == null) GLOBAL_SCOPE else BUDDY_SCOPE,
        buddyId = owner,
    )
}

fun AgentRuntime.setSkillScope(id: String, scope: String, buddyId: String?): JSONObject {
    val owner = validateSkillScope(scope, buddyId)
    return skills.setScope(id, if (owner == null) GLOBAL_SCOPE else BUDDY_SCOPE, owner)
}

fun AgentRuntime.setSkillEnabled(id: String, enabled: Boolean): JSONObject = skills.setEnabled(id, enabled)

private fun AgentRuntime.validateSkillScope(scope: String, buddyId: String?): String? {
    require(scope == GLOBAL_SCOPE || scope == BUDDY_SCOPE) { "invalid skill scope" }
    if (scope == GLOBAL_SCOPE) return null
    val owner = buddyId?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("a buddy must be selected")
    require(thread.hasSession(owner) && thread.buddyOf(owner) == owner) { "unknown buddy" }
    return owner
}

private fun AgentRuntime.prepareSkillImport(
    input: com.dshpocket.agent.core.SkillPackageImportResult,
): JSONObject {
    val manifest = com.dshpocket.agent.core.SkillManifestParser.parse(input.skillMarkdown)
    val slug = com.dshpocket.agent.core.SkillNamePolicy.normalize(input.slug)
    require(input.name == manifest.name && input.description == manifest.description && slug == manifest.name) {
        "skill preview metadata does not match SKILL.md"
    }
    require(input.files.size in 1..128) { "skill package entry limit exceeded" }
    var totalBytes = 0L
    val checkedFiles = linkedMapOf<String, ByteArray>()
    for ((rawPath, content) in input.files) {
        val path = com.dshpocket.agent.core.SkillPathPolicy.normalizeRelativePath(rawPath)
        require(content.size <= 512 * 1024) { "skill package file is too large" }
        totalBytes += content.size
        require(totalBytes <= 4L * 1024 * 1024) { "skill package is too large" }
        require(checkedFiles.put(path, content.copyOf()) == null) { "duplicate skill package path" }
    }
    val markdownBytes = input.skillMarkdown.toByteArray(Charsets.UTF_8)
    require(checkedFiles["SKILL.md"]?.contentEquals(markdownBytes) == true) { "skill package document mismatch" }
    val now = System.currentTimeMillis()
    return synchronized(process.preparedSkillImports) {
        process.preparedSkillImports.entries.filter { now - it.value.second > PREPARED_SKILL_TTL_MS }
            .forEach { process.preparedSkillImports.remove(it.key, it.value) }
        if (process.preparedSkillImports.size >= MAX_PREPARED_SKILLS) {
            process.preparedSkillImports.entries.minByOrNull { it.value.second }?.let {
                process.preparedSkillImports.remove(it.key, it.value)
            }
        }
        val token = UUID.randomUUID().toString()
        val safeResult = input.copy(files = checkedFiles)
        process.preparedSkillImports[token] = safeResult to now
        JSONObject()
            .put("token", token)
            .put("slug", slug)
            .put("name", manifest.name)
            .put("description", manifest.description)
            .put("files", JSONArray(checkedFiles.keys.sorted()))
            .put("markdown", input.skillMarkdown)
            .put("source", input.source?.let { if (it == "github") "github" else if (it == "zip") "zip" else "local" })
    }
}

internal fun AgentRuntime.saveDemonstratedSkill(draft: com.dshpocket.agent.core.DemonstrationDraft): JSONObject {
    val reviewId = draft.reviewId ?: UUID.randomUUID().toString()
    check(!isStorageDowngradeBlocked()) { "本机技能库需要升级后才能保存" }
    val settings = AgentSettingsStore(app)
    require(draft.steps.all { it.packageName !in settings.blockedPackages() }) { "应用访问权限已变更，请删去对应步骤" }
    val slug = "teach-" + reviewId.take(12)
    val rules = mutableMapOf<AppCatalog.InstalledApp, MutableList<com.dshpocket.agent.core.PlaybookRule>>()
    val installed = installedApps().associateBy { it.packageName }
    val prompt = buildString {
        appendLine("示范目标：${draft.goal}")
        appendLine("以下是待试用的语义参考。先核对当前界面及条件，找不到对应控件就停止并询问。")
        draft.steps.forEachIndexed { index, step ->
            val name = draft.goal.take(32) + "·" + reviewId.take(5) + "·" + (index + 1)
            if (step.tool == null) appendLine("${index + 1}. [${step.packageName}] ${step.text}") else {
                val rule = com.dshpocket.agent.core.PlaybookRule.parse(mapOf("name" to name, "startCondition" to step.startCondition,
                    "target" to step.target, "resourceId" to step.resourceId, "postCheck" to step.postCheck,
                    "postPackage" to step.postPackage, "stopCondition" to step.stopCondition))
                val app = requireNotNull(installed[step.packageName]) { "示范应用已卸载" }
                rules.getOrPut(app) { mutableListOf() }.add(rule)
                appendLine("[" + step.packageName + "] " + step.text + " · phone_do_steps rule=" + name + " tool=" + step.tool)
            }
        }
        if (rules.isNotEmpty()) appendLine("用本次条目构造 route.item，输入参数使用 route.value={{value}}。按手册逐步核验。")
    }
    require(prompt.length <= 2000) { "技能内容过长，请缩短或删去部分步骤" }
    appPlaybooks.addDemonstratedSteps(rules)
    val existing = skills.list()
    for (i in 0 until existing.length()) if (existing.getJSONObject(i).optString("slug") == slug) return existing.getJSONObject(i)
    return skills.save(null, slug, draft.goal.take(60),
        "用户确认的本机示范 · 待试用", prompt, "phone", source = draft.source)
}

fun AgentRuntime.saveSkill(
    id: String?,
    slug: String,
    title: String,
    description: String,
    prompt: String,
    category: String,
    toolHints: List<String>,
    enabled: Boolean,
): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return skills.save(id, slug, title, description, prompt, category, toolHints, enabled)
}

fun AgentRuntime.deleteSkill(id: String): Boolean {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return skills.delete(id)
}
