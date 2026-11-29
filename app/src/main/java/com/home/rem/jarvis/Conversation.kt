package com.home.rem.jarvis

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

internal data class ChatMessage(val text: String, val fromUser: Boolean)

/** Shared by the chat and the listener; only the main thread writes history. */
internal object Conversation {
    private const val LIMIT = 48
    private const val MAX_TEXT = 1_200
    private var preferences: SharedPreferences? = null
    var messages by mutableStateOf(emptyList<ChatMessage>())
        private set
    var revision by mutableStateOf(0)
        private set

    fun initialize(context: Context) {
        if (preferences != null) return
        val store = context.getSharedPreferences("local_conversation", Context.MODE_PRIVATE)
        preferences = store
        messages = runCatching {
            val records = JSONArray(store.getString("messages", "[]"))
            ((records.length() - LIMIT).coerceAtLeast(0) until records.length()).mapNotNull { index ->
                val record = records.optJSONObject(index) ?: return@mapNotNull null
                ChatMessage(record.optString("text").take(MAX_TEXT), record.optBoolean("user"))
            }
        }.getOrDefault(emptyList())
    }

    fun add(text: String, fromUser: Boolean = false) {
        messages = (messages + ChatMessage(text.take(MAX_TEXT), fromUser)).takeLast(LIMIT)
        revision++
        store()
    }

    fun clear() {
        messages = emptyList()
        revision++
        store()
    }

    private fun store() {
        val records = JSONArray()
        for (message in messages) records.put(JSONObject().put("text", message.text).put("user", message.fromUser))
        preferences?.edit()?.putString("messages", records.toString())?.apply()
    }
}
