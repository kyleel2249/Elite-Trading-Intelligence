package com.scalper.bot.council

import org.json.JSONArray
import org.json.JSONObject

/** JSON form of the council's standing state. Unknown or damaged records are skipped, never guessed. */
object CouncilCodec {
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    fun encode(s: CouncilState): String = JSONObject()
        .put("reviewedTo", s.reviewedToMs)
        .put("rulings", JSONArray(s.rulings.values.map { r ->
            JSONObject().put("subject", r.subject).put("ruling", r.ruling.name).put("previous", r.previous?.name ?: JSONObject.NULL)
                .put("reason", r.reason).put("benchedAt", r.benchedAtMs ?: JSONObject.NULL)
                .put("votes", JSONArray(r.votes.map { JSONObject().put("member", it.member.name).put("vote", it.vote.name).put("evidence", it.evidence) }))
        }))
        .put("actions", JSONArray(s.actions.map { JSONObject().put("key", it.key).put("owner", it.owner.name).put("text", it.text).put("open", it.sessionsOpen) }))
        .put("scores", JSONArray(s.scores.map { JSONObject().put("end", it.endMs).put("live", it.liveNetPct).put("liveN", it.liveTrades) }))
        .toString()

    private inline fun <T> safe(read: () -> T): T? = try { read() } catch (_: Exception) { null }

    fun decode(text: String?): CouncilState {
        val j = safe { JSONObject(text!!) } ?: return CouncilState()
        val rulings = j.optJSONArray("rulings")?.objects().orEmpty().mapNotNull { r ->
            safe {
                StrategyRuling(
                    r.getString("subject"), Ruling.valueOf(r.getString("ruling")),
                    if (r.isNull("previous")) null else Ruling.valueOf(r.getString("previous")), r.optString("reason"),
                    r.optJSONArray("votes")?.objects().orEmpty().mapNotNull { v ->
                        safe { MemberVote(CouncilMember.valueOf(v.getString("member")), Vote.valueOf(v.getString("vote")), v.optString("evidence")) }
                    },
                    if (r.isNull("benchedAt")) null else r.getLong("benchedAt")
                )
            }
        }
        val actions = j.optJSONArray("actions")?.objects().orEmpty().mapNotNull { a ->
            safe { ActionItem(a.getString("key"), CouncilMember.valueOf(a.getString("owner")), a.getString("text"), a.getInt("open")) }
        }
        val scores = j.optJSONArray("scores")?.objects().orEmpty().mapNotNull { c ->
            safe { SessionScore(c.getLong("end"), c.getDouble("live"), c.getInt("liveN")) }
        }
        return CouncilState(rulings.associateBy { it.subject }, actions, scores, j.optLong("reviewedTo"))
    }
}
