package com.dshpocket.agent

import com.dshpocket.agent.core.StreamableHttpMcpClient
import org.json.JSONArray
import org.json.JSONObject

// Remote MCP nodes: settings, connection test and the call history.

fun AgentRuntime.listMcpCalls(): JSONArray = mcpStore.listCalls()

fun AgentRuntime.listMcpNodes(): JSONArray = mcpStore.listJson()

fun AgentRuntime.saveMcpNode(
    id: String?,
    name: String,
    url: String,
    authToken: String?,
    clearToken: Boolean,
    headersJson: String?,
    enabled: Boolean,
    allowLanHttp: Boolean,
    allowAutonomousRead: Boolean,
): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return mcpStore.saveNode(
        id = id,
        name = name,
        url = url,
        authToken = authToken,
        clearToken = clearToken,
        headersJson = headersJson,
        enabled = enabled,
        allowLanHttp = allowLanHttp,
        allowAutonomousRead = allowAutonomousRead,
    ).also { refreshPrivateIndexes() }
}

fun AgentRuntime.setMcpNodeEnabled(id: String, enabled: Boolean): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return mcpStore.setEnabled(id, enabled)
}

fun AgentRuntime.deleteMcpNode(id: String): Boolean {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return mcpStore.deleteNode(id)
}

fun AgentRuntime.testMcpNode(id: String): JSONObject {
    val config = mcpStore.resolveNodeConfig(id)
        ?: throw IllegalArgumentException("MCP_NODE_NOT_FOUND")
    val discovery = StreamableHttpMcpClient(config).discover()
    val updatedNode = mcpStore.recordDiscovery(
        expected = config,
        result = discovery,
        persist = !isStorageDowngradeBlocked(),
    )
    return JSONObject()
        .put("ok", discovery.ok)
        .put("node", updatedNode)
        .put(
            "discovery",
            JSONObject()
                .put("ok", discovery.ok)
                .put("serverName", discovery.serverName ?: JSONObject.NULL)
                .put("serverVersion", discovery.serverVersion ?: JSONObject.NULL)
                .put("protocolVersion", discovery.protocolVersion ?: JSONObject.NULL)
                .put("latencyMs", discovery.latencyMs)
                .put("toolCount", discovery.tools.size)
                .put("errorCode", discovery.errorCode ?: JSONObject.NULL)
                .put("message", discovery.message ?: JSONObject.NULL),
        )
}
