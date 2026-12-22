package com.dshpocket.agent

import android.content.Context
import android.content.ContextWrapper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentSkillStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private class TestContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }

    private val digest = "short-video-digest"
    private fun skillFile(dir: File) = File(dir, "agent-skill-packages/$digest/SKILL.md")

    /** A phone on which the built-in packages are installed; the file may be newer than the stored description. */
    private fun phone(): File = folder.newFolder().also { dir ->
        skillFile(dir).run { parentFile!!.mkdirs(); writeText("---\nname: $digest\ndescription: 新版说明\n---\n正文") }
        val row = JSONObject().put("id", "builtin-$digest").put("slug", digest).put("name", digest).put("title", digest)
            .put("description", "旧版说明").put("prompt", "Use the skill.").put("category", "phone").put("builtin", true)
            .put("format", "standard").put("packageDir", digest).put("files", JSONArray(listOf("SKILL.md"))).put("scope", "global").put("enabled", true)
        File(dir, "agent-skills.json").writeText(JSONObject().put("version", 1).put("skills", JSONArray(listOf(row))).toString())
    }

    private fun rows(store: AgentSkillStore) = store.list().let { list -> (0 until list.length()).map(list::getJSONObject) }

    @Test fun aBackupCanBeRestoredOnAPhoneWithTheBuiltInSkillPackages() {
        val dir = phone()
        val store = AgentSkillStore(TestContext(dir))
        val all = rows(store).filter { it.getBoolean("builtin") }
        assertTrue(all.any { it.getString("slug") == digest })
        store.restoreCustom(all.onEach { if (it.getString("slug") == digest) it.put("enabled", false) })
        val restored = rows(AgentSkillStore(TestContext(dir))).single { it.getString("slug") == digest }
        assertFalse(restored.getBoolean("enabled"))
        assertTrue(skillFile(dir).readText().endsWith("正文"))
        assertEquals(all.map { it.getString("id") }.toSet(), rows(store).map { it.getString("id") }.toSet())
    }

    @Test fun onlyRealBuiltInPackagesMayComeWithoutFiles() {
        val store = AgentSkillStore(TestContext(phone()))
        val row = rows(store).single { it.getString("slug") == digest }
        val own = JSONObject(row.toString()).put("id", "mine").put("slug", "mine").put("name", "mine").put("packageDir", "mine")
        assertThrows(IllegalArgumentException::class.java) { store.validateBackup(listOf(JSONObject(own.toString()).put("builtin", false))) }
        assertThrows(IllegalArgumentException::class.java) { store.validateBackup(listOf(own)) }
    }
}
