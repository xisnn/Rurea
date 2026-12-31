package com.dshpocket.agent

import com.facebook.react.bridge.Promise

/** Skills: listing, previewing, installing and running them on a schedule. */
internal class AgentModuleSkills(host: AgentModule) : AgentModulePart(host) {
    fun listSkills(promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).listSkills().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun listSkillsForBuddy(buddyId: String?, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).listSkillsForBuddy(buddyId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun previewSkill(id: String, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).previewSkill(id).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun previewSkillFile(fileUri: String, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentRuntime.get(react).previewSkillFile(fileUri).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun previewSkillUrl(url: String, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentRuntime.get(react).previewSkillUrl(url).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun installPreparedSkill(token: String, scope: String, buddyId: String?, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentRuntime.get(react).installPreparedSkill(token, scope, buddyId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun importSkillMarkdown(markdown: String, scope: String, buddyId: String?, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).importSkillMarkdown(markdown, scope, buddyId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setSkillScope(id: String, scope: String, buddyId: String?, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).setSkillScope(id, scope, buddyId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setSkillEnabled(id: String, enabled: Boolean, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).setSkillEnabled(id, enabled).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveSkill(
        id: String?,
        slug: String,
        title: String,
        description: String,
        prompt: String,
        category: String,
        toolHintsJson: String?,
        enabled: Boolean,
        promise: Promise,
    ) {
        try {
            val hints = mutableListOf<String>()
            if (!toolHintsJson.isNullOrBlank()) {
                val arr = org.json.JSONArray(toolHintsJson)
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) hints += item
                }
            }
            promise.resolve(
                AgentRuntime.get(react).saveSkill(
                    id = id,
                    slug = slug,
                    title = title,
                    description = description,
                    prompt = prompt,
                    category = category,
                    toolHints = hints,
                    enabled = enabled,
                ).toString(),
            )
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun deleteSkill(id: String, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).deleteSkill(id))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun scheduleSkillRoutine(
        skillSlug: String,
        title: String,
        prompt: String,
        delaySeconds: Double,
        repeatDaily: Boolean,
        dailyHour: Double,
        dailyMinute: Double,
        promise: Promise,
    ) {
        try {
            promise.resolve(
                AgentRuntime.get(react).scheduleSkillRoutine(
                    skillSlug = skillSlug,
                    title = title,
                    prompt = prompt,
                    delaySeconds = if (delaySeconds > 0) delaySeconds.toLong() else null,
                    repeatDaily = repeatDaily,
                    dailyHour = if (dailyHour >= 0) dailyHour.toInt() else null,
                    dailyMinute = if (dailyMinute >= 0) dailyMinute.toInt() else null,
                ).toString(),
            )
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun consumePendingJournal(promise: Promise) = promise.resolve(AgentRuntime.pendingJournal.getAndSet(null))

    fun consumePendingSkillLaunch(promise: Promise) {
        try {
            val payload = AgentRuntime.consumePendingSkillLaunch()
            promise.resolve(payload?.toString() ?: "")
        } catch (error: Exception) {
            fail(promise, error)
        }
    }
}
