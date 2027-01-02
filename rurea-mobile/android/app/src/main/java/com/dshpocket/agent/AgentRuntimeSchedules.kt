package com.dshpocket.agent

import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.LocalMoment
import com.dshpocket.agent.core.ScheduledCondition
import com.dshpocket.agent.core.ScheduledTask
import com.dshpocket.agent.core.ScheduledTaskJson
import com.dshpocket.agent.core.ScheduledTaskKind
import com.dshpocket.agent.core.TaskSchedule
import com.dshpocket.agent.core.UrlConnectionTransport
import com.dshpocket.agent.core.WebSearchMode
import com.dshpocket.agent.core.WebUrlPolicy
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject

// Reminders and scheduled tasks.

fun AgentRuntime.listReminders(): JSONArray = reminders.list()

internal fun AgentRuntime.readScheduledObservation(condition: ScheduledCondition): String {
    condition.workspacePath?.let { return readWorkspaceFile(it).getString("content") }
    check(AgentSettingsStore(app).webSearchConfig().mode == WebSearchMode.AUTO) {
        ActionSafetyPolicy.UNATTENDED_APPROVAL_UNAVAILABLE
    }
    val (_, response) = WebUrlPolicy.executeSafeGetWithRedirects(UrlConnectionTransport(cancelled = ::isRunStopped),
        requireNotNull(condition.publicUrl), maxBytes = 64 * 1024)
    check(response.status in 200..299) { "HTTP ${response.status}" }
    val field = condition.jsonField ?: return response.body
    val value = field.split('.').fold(Json.parseToJsonElement(response.body)) { current, key ->
        requireNotNull(when (current) {
            is JsonObject -> current[key]
            is JsonArray -> key.toIntOrNull()?.let(current::getOrNull)
            else -> null
        }) { "JSON field not found" }
    }
    return requireNotNull((value as? JsonPrimitive)?.contentOrNull) { "JSON field must contain one scalar" }
}

internal fun AgentRuntime.manageScheduledTasks(op: String, args: JSONObject, ownerThreadId: String? = null): JSONObject {
    check(!isStorageDowngradeBlocked()) { "STORAGE_DOWNGRADE_BLOCKED" }
    schedules.initialize()
    val store = schedules.store
    val now = System.currentTimeMillis()
    fun authorized(task: ScheduledTask) = ownerThreadId == null || ownerThreadId == task.threadId
    fun wire(task: ScheduledTask) = JSONObject(ScheduledTaskJson.encode(task).toString())
    if (ownerThreadId == null && op == "quietHours") return schedules.quietSettings()
    if (ownerThreadId == null && op == "saveQuietHours") return schedules.quietSettings(args)
    if (op == "list") return JSONObject().put("tasks", JSONArray(store.list().filter(::authorized).map(::wire)))
    val task = synchronized(store) {
        val existing = if (op == "create") null else {
            requireNotNull(store.get(args.getString("id"))?.takeIf(::authorized)) { "scheduled plan not found" }
        }
        when (op) {
            "create", "edit" -> {
                val schedule = args.optJSONObject("schedule")?.let { rule ->
                    if (rule.optString("type") == "once" && rule.has("delaySeconds")) {
                        val delay = rule.getLong("delaySeconds")
                        require(!rule.has("at") && delay in 5L..604800L) { "choose one future time or a 5–604800 second delay" }
                        rule.put("at", now + delay * 1_000L)
                    }
                    if (rule.optString("type") == "once" && rule.opt("at") is String) rule.put("at", LocalMoment.parse(rule.getString("at"), "at"))
                    ScheduledTaskJson.decodeSchedule(Json.parseToJsonElement(rule.toString()).jsonObject, now, ZoneId.systemDefault())
                } ?: requireNotNull(existing?.schedule) { "schedule is required" }
                if (schedule is TaskSchedule.Once) {
                    require(schedule.at < now + 5L * 366 * 86_400_000) { "choose a date within five years" }
                }
                val condition = if (!args.has("condition")) existing?.condition else args.optJSONObject("condition")?.let { rule ->
                    ScheduledTaskJson.decodeCondition(Json.parseToJsonElement(rule.toString()).jsonObject)
                        .also { it.workspacePath?.let(workspace::resolve) }
                }
                val title = args.optString("title", existing?.title.orEmpty()).trim()
                val goal = args.optString("goal", existing?.goal.orEmpty()).trim()
                if (existing != null) {
                    store.edit(existing.id, title, goal, schedule, condition, now)
                } else {
                    val kind = ScheduledTaskKind.valueOf(args.optString("kind", "task").uppercase())
                    val origin = ownerThreadId ?: thread.activeSessionId()
                    store.create(ScheduledTask(UUID.randomUUID().toString(), title, goal, origin, schedule, now, kind,
                        condition = condition), now)
                }
            }
            "pause", "resume" -> store.setEnabled(requireNotNull(existing).id, op == "resume", now)
            "runNow" -> store.runNow(requireNotNull(existing).id, now)
            "delete" -> {
                requireNotNull(existing)
                require(existing.pending?.startedAt == null) { "wait for this run to finish before deleting" }
                check(store.delete(existing.id)) { "scheduled plan not found" }
                existing
            }
            else -> throw IllegalArgumentException("invalid schedule operation")
        }
    }
    if (op == "runNow") schedules.startWakeJob() else schedules.rearm()
    return JSONObject().put("task", wire(task))
}

fun AgentRuntime.scheduleReminder(title: String, body: String, delaySeconds: Long): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return reminders.schedule(title, body, delaySeconds)
}

fun AgentRuntime.scheduleSkillRoutine(
    skillSlug: String,
    title: String,
    prompt: String,
    delaySeconds: Long?,
    repeatDaily: Boolean,
    dailyHour: Int?,
    dailyMinute: Int?,
): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return reminders.scheduleSkillRoutine(
        skillSlug = skillSlug,
        title = title,
        prompt = prompt,
        delaySeconds = delaySeconds,
        repeatDaily = repeatDaily,
        dailyHour = dailyHour,
        dailyMinute = dailyMinute,
        threadId = thread.activeSessionId(),
    )
}

fun AgentRuntime.cancelReminder(id: String): Boolean {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return reminders.cancel(id)
}
