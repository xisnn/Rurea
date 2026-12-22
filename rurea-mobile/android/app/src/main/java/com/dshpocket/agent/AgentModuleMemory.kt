package com.dshpocket.agent

import com.facebook.react.bridge.Promise
import org.json.JSONObject

/** What Rurea remembers: long-term memory, people and its own persona. */
internal class AgentModuleMemory(host: AgentModule) : AgentModulePart(host) {
    fun getSoulPersona(promise: Promise) = packageExecutor.execute {
        try {
            val persona = AgentRuntime.get(react, "library-public").soul.read()
            promise.resolve(JSONObject().put("enabled", persona.enabled).put("text", persona.text)
                .put("limit", com.dshpocket.agent.core.SoulPersonaPolicy.LIMIT)
                .put("templates", JSONObject(com.dshpocket.agent.core.SoulPersonaPolicy.templates)).toString())
        } catch (failure: Exception) { fail(promise, failure) }
    }

    fun saveSoulPersona(enabled: Boolean, text: String, promise: Promise) = packageExecutor.execute {
        try {
            val lane = AgentRuntime.get(react, "library-public")
            lane.soul.save(enabled, text)
            runCatching { lane.rebuildWelcomeCache() }
            promise.resolve(true)
        }
        catch (failure: Exception) { fail(promise, failure) }
    }

    fun getPeopleContext(promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentPeopleStore(react).snapshotJson().toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun savePersonContext(
        id: String?,
        displayName: String,
        relationship: String,
        toneNote: String,
        aliasesJson: String?,
        promise: Promise,
    ) = packageExecutor.execute {
        try {
            val aliases = if (aliasesJson.isNullOrBlank()) {
                emptyList()
            } else {
                val arr = org.json.JSONArray(aliasesJson)
                (0 until arr.length()).mapNotNull { arr.optString(it)?.trim()?.takeIf(String::isNotEmpty) }
            }
            val result = AgentPeopleStore(react).upsert(
                id = id,
                displayName = displayName,
                relationship = relationship,
                toneNote = toneNote,
                aliases = aliases,
            )
            promise.resolve(result.toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun deletePersonContext(id: String, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentPeopleStore(react).deletePerson(id).toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun deletePersonFact(id: String, index: Int, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentPeopleStore(react).deleteFact(id, index).toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun clearPersonFacts(id: String, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentPeopleStore(react).clearFacts(id).toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun setPeopleAutoRecord(enabled: Boolean, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentPeopleStore(react).setAutoRecordFacts(enabled).toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun setSelfStyleProfile(profile: String, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(AgentPeopleStore(react).setSelfStyleProfile(profile).toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun getMemory(promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).getMemory().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun getMemoryBudget(promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).getMemoryBudget().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveMemory(id: String?, key: String, value: String, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).saveMemory(id, key, value).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveMemoryEntry(
        id: String?,
        key: String,
        value: String,
        kind: String,
        pinned: Boolean,
        enabled: Boolean,
        promise: Promise,
    ) {
        try {
            promise.resolve(AgentRuntime.get(react).saveMemoryEntry(id, key, value, kind, pinned, enabled).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun bindMemoryProject(id: String, name: String, promise: Promise) {
        try { AgentRuntime.get(react).bindMemoryProject(id, name); promise.resolve(true) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun saveScopedMemory(id: String?, key: String, value: String, kind: String, pinned: Boolean, enabled: Boolean,
                        scope: String, project: String?, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react).saveMemoryEntry(id, key, value, kind, pinned, enabled, scope, project).toString()) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun deleteMemory(id: String, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).deleteMemory(id))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }
}
