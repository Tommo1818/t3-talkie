package io.github.tommo1818.t3talkie.core

import org.json.JSONArray
import org.json.JSONObject

/** What happened on a walk, for when the user is back at their desk. */
data class Recap(val startedAt: Long, val endedAt: Long, val checkIns: Int, val threads: List<Item>, val sent: List<Sent>, val unsent: List<Sent> = emptyList()) {
    /** [needs] is what the thread waits for, [news] the last thing it finished with. */
    data class Item(val id: String, val title: String, val needs: String? = null, val news: String? = null, val working: Boolean = false)
    data class Sent(val title: String, val text: String)

    val minutes get() = ((endedAt - startedAt) / 60_000).toInt()

    fun toJson(): String = JSONObject().put("startedAt", startedAt).put("endedAt", endedAt).put("checkIns", checkIns)
        .put("threads", JSONArray(threads.map { JSONObject().put("id", it.id).put("title", it.title).put("needs", it.needs).put("news", it.news).put("working", it.working) }))
        .put("sent", sent.json()).put("unsent", unsent.json()).toString()

    private fun List<Sent>.json() = JSONArray(map { JSONObject().put("title", it.title).put("text", it.text) })

    companion object {
        fun parse(json: String): Recap? = runCatching {
            val o = JSONObject(json)
            Recap(
                o.getLong("startedAt"), o.getLong("endedAt"), o.getInt("checkIns"),
                o.getJSONArray("threads").objects().map { Item(it.getString("id"), it.getString("title"), it.text("needs"), it.text("news"), it.optBoolean("working")) },
                o.getJSONArray("sent").objects().map { Sent(it.getString("title"), it.getString("text")) },
                o.optJSONArray("unsent").objects().map { Sent(it.getString("title"), it.getString("text")) },
            )
        }.getOrNull()
    }
}
