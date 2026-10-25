package org.petalos.assistant

import android.content.Context
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteDatabase
import android.content.ContentValues
import org.json.JSONArray
import org.json.JSONObject

data class Message(val role: String, val text: String)
/** A raw tool-call object kept in the LLM history but never shown to the user. */
fun Message.isToolCall() = role == "assistant" && text.trimStart().let { it.startsWith("{") || it.startsWith("```") } && text.contains("\"tool\"")

object Prompts {
    fun messages(history: List<Message>, systemPrompt: String): String {
        require(systemPrompt.isNotBlank() && systemPrompt.length <= 8000) { "System prompt must contain 1–8000 characters" }
        val array = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
        // Bound history by characters as well as turns; the native tokenizer enforces the final budget.
        var budget = 5500
        val recent = history.takeLast(8).asReversed().mapNotNull {
            if (budget <= 0) null else it.copy(text = it.text.take(minOf(budget, 2000))).also { m -> budget -= m.text.length }
        }.asReversed()
        recent.forEach { array.put(JSONObject().put("role", it.role).put("content", it.text)) }
        return array.toString()
    }
    fun chatTemplate(json: String): String {
        val messages = JSONArray(json)
        require(messages.length() in 1..12)
        val output = StringBuilder()
        for (i in 0 until messages.length()) {
            val m = messages.getJSONObject(i)
            val role = m.getString("role")
            require(role in listOf("system", "user", "assistant", "tool"))
            require(role != "system" || i == 0)
            // Untrusted text cannot introduce ChatML control tokens, even in tool results/history.
            val content = m.getString("content").replace("<|", "< |")
            output.append("<|im_start|>").append(role).append('\n').append(content).append("<|im_end|>\n")
        }
        return output.append("<|im_start|>assistant\n<think>\n\n</think>\n\n").toString()
    }
}

class PromptFiles(private val context: Context) {
    private fun read(name: String) = context.assets.open("prompts/$name.txt").bufferedReader().use { it.readText().trim() }
    val system = read("system.compact")
    val agent = read("agent")
    val tools = read("tools")
    val result = read("tool_result")
    val answer = read("answer")
    fun forTurn(allowTools: Boolean, hasResult: Boolean = false, used: List<String> = emptyList(), directive: String = ""): String {
        val counts = used.groupingBy { it }.eachCount()
        val summary = counts.entries.joinToString(", ") { (name, n) -> if (n > 1) "$name x$n" else name }
        val usedNote = if (used.isEmpty()) "" else "\nAlready used this turn: $summary. Do not repeat the same call. If fewer than two web searches have run and the question still needs outside facts, run one more web_search with a different query; otherwise choose a different tool or none."
        val extra = if (directive.isBlank()) "" else "\n" + directive
        return when {
            // Device routing uses a dedicated agent prompt so the tool set is unmistakable.
            allowTools && hasResult -> agent + usedNote + extra + "\n" + tools + "\n" + result
            allowTools -> agent + extra + "\n" + tools
            // Plain answer pass: answer the exact question from the gathered results.
            hasResult -> system + "\n" + answer
            else -> system
        }
    }
}

class History(context: Context) : SQLiteOpenHelper(context, "conversation.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY, role TEXT NOT NULL, text TEXT NOT NULL)") }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
    fun read(): List<Message> = readableDatabase.rawQuery("SELECT role,text FROM (SELECT * FROM messages ORDER BY id DESC LIMIT 200) ORDER BY id", null).use { c ->
        buildList { while (c.moveToNext()) add(Message(c.getString(0), c.getString(1))) }
    }
    fun append(message: Message) {
        writableDatabase.insertOrThrow("messages", null, ContentValues().apply { put("role", message.role); put("text", message.text) })
        writableDatabase.execSQL("DELETE FROM messages WHERE id NOT IN (SELECT id FROM messages ORDER BY id DESC LIMIT 200)")
    }
    fun clear() { writableDatabase.delete("messages", null, null) }
    fun search(query: String): List<Message> {
        val escaped = query.take(100).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return readableDatabase.rawQuery("SELECT role,text FROM messages WHERE text LIKE ? ESCAPE '\\' ORDER BY id DESC LIMIT 20", arrayOf("%$escaped%")).use { c ->
            buildList { while (c.moveToNext()) add(Message(c.getString(0), c.getString(1))) }
        }
    }
}
