package com.rokid.hermes

import org.json.JSONObject

// ---------------------------------------------------------------------------
// ACP (Agent Client Protocol) — JSON-RPC 2.0
//
// Handshake:
//   1. Client  → initialize       (announce client, request protocol version)
//   2. Server  → result           (server capabilities)
//   3. Client  → resume_session   (if savedSessionId exists)
//            OR new_session       (fresh start)
//   4. Server  → result           (sessionId confirmed)
//
// Conversation:
//   5. Client  → prompt           (user speech text)
//   6. Server  → notifications/message (agent_message_chunk, repeating)
//   7. Server  → result           (stop_reason when stream ends)
//   8. Repeat from 5.
// ---------------------------------------------------------------------------

object HermesProtocol {

    const val PROTOCOL_VERSION = "0.13.0"

    fun buildInitialize(id: Int): String = rpc(id, "initialize") {
        put("protocol_version", PROTOCOL_VERSION)
        put("client_info", JSONObject().apply {
            put("name", "Rokid Hermes")
            put("version", "1.0")
        })
    }

    fun buildNewSession(id: Int): String = rpc(id, "new_session") {}

    fun buildResumeSession(id: Int, sessionId: String): String =
        rpc(id, "resume_session") { put("session_id", sessionId) }

    fun buildPrompt(id: Int, text: String, sessionId: String): String =
        rpc(id, "prompt") {
            put("session_id", sessionId)
            put("prompt", JSONObject().apply {
                put("type", "text")
                put("text",  text)
            })
        }

    fun buildCancel(id: Int, sessionId: String): String =
        rpc(id, "cancel") { put("session_id", sessionId) }

    // -----------------------------------------------------------------------

    private fun rpc(id: Int, method: String, params: JSONObject.() -> Unit): String =
        JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id",      id)
            put("method",  method)
            put("params",  JSONObject().apply(params))
        }.toString()
}

// ---------------------------------------------------------------------------
// Inbound message types
// ---------------------------------------------------------------------------

sealed class HermesMessage {
    /** Streaming text token from the agent. */
    data class AgentChunk(val content: String) : HermesMessage()
    /** Agent stream finished (stop_reason = end_turn / cancelled / …). */
    data class PromptResult(val id: Int, val stopReason: String) : HermesMessage()
    /** Session created or resumed; contains the session ID to use for prompts. */
    data class SessionReady(val id: Int, val sessionId: String) : HermesMessage()
    /** initialize() succeeded. */
    data class Initialized(val id: Int) : HermesMessage()
    /** JSON-RPC error response. */
    data class ErrorResponse(val id: Int?, val code: Int, val message: String) : HermesMessage()
    /** Anything we don't handle explicitly. */
    data class Unknown(val raw: String) : HermesMessage()
}

fun parseHermesMessage(json: String): HermesMessage? = try {
    val obj = JSONObject(json)
    val id  = if (obj.has("id") && !obj.isNull("id")) obj.getInt("id") else null

    when {
        // Error response
        obj.has("error") -> {
            val err = obj.getJSONObject("error")
            HermesMessage.ErrorResponse(
                id      = id,
                code    = err.optInt("code", -1),
                message = err.optString("message", "Unknown error")
            )
        }

        // Notification (no id → streaming event)
        obj.has("method") -> {
            val params = obj.optJSONObject("params") ?: JSONObject()
            when (obj.optString("method")) {
                "notifications/message" -> {
                    when (params.optString("type")) {
                        "agent_message_chunk" ->
                            HermesMessage.AgentChunk(params.optString("content", ""))
                        else -> HermesMessage.Unknown(json)
                    }
                }
                else -> HermesMessage.Unknown(json)
            }
        }

        // Result
        obj.has("result") && id != null -> {
            val result = obj.optJSONObject("result") ?: JSONObject()
            when {
                result.has("session_id")      ->
                    HermesMessage.SessionReady(id, result.getString("session_id"))
                result.has("stop_reason")     ->
                    HermesMessage.PromptResult(id, result.optString("stop_reason", "end_turn"))
                result.has("protocol_version") ->
                    HermesMessage.Initialized(id)
                else ->
                    HermesMessage.Initialized(id) // generic OK
            }
        }

        else -> HermesMessage.Unknown(json)
    }
} catch (e: Exception) {
    null
}
