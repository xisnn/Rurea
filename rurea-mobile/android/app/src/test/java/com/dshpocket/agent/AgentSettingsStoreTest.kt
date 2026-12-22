package com.dshpocket.agent

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

class AgentSettingsStoreTest {
    @get:Rule val folder = TemporaryFolder()

    /** Settings kept in memory; every put is saved at once. */
    private val values = HashMap<String, Any?>()
    private val editor: SharedPreferences.Editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
        when {
            method.name.startsWith("put") -> { values[args[0] as String] = args[1]; self }
            method.name == "commit" -> true
            else -> self
        }
    } as SharedPreferences.Editor
    private val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
        if (method.name == "edit") editor else values.getOrDefault(args[0] as String, args[1])
    } as SharedPreferences

    private inner class TestContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
        override fun getSharedPreferences(name: String, mode: Int) = prefs
    }

    @Test fun systemAssistantComesBackFromABackupWhetherItWasOnOrOff() {
        val store = AgentSettingsStore(TestContext(folder.root))
        store.restoreSystemAssistant(JSONObject().put("enabled", true).put("foregroundFallback", true).put("customPackage", "com.example.app"))
        assertTrue(store.systemAssistantEnabled() && store.systemAssistantForegroundFallback())
        store.restoreSystemAssistant(JSONObject())
        assertTrue(store.systemAssistantEnabled())
        assertEquals("com.example.app", store.systemAssistantCustomPackage())
        store.restoreSystemAssistant(JSONObject().put("enabled", false).put("foregroundFallback", false).put("customPackage", ""))
        assertFalse(store.systemAssistantEnabled() || store.systemAssistantForegroundFallback())
        assertEquals("", store.systemAssistantCustomPackage())
    }
}
