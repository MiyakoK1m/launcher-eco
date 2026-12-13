package kz.minimal.launcher

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime

/**
 * Лимиты Claude (окно 5 часов и неделя) — те же цифры, что на claude.ai → Настройки → Использование.
 * Официального API нет: берём их тем же запросом, что делает сайт, с cookie вашей сессии
 * из встроенного браузера (ClaudeLoginActivity). Cookie никуда не передаются, кроме claude.ai.
 */
data class ClaudeLimits(
    val fivePct: Int,
    val fiveReset: Long,
    val weekPct: Int,
    val weekReset: Long,
    val at: Long,
)

object ClaudeUsage {
    const val BASE = "https://claude.ai"
    private const val STALE_MS = 3 * 60_000L

    enum class Status { OK, NO_LOGIN, AUTH, NETWORK }

    class Req(val cookie: String, val ua: String)

    fun loggedIn(): Boolean = try {
        CookieManager.getInstance().getCookie(BASE)?.contains("sessionKey=") == true
    } catch (_: Exception) {
        false
    }

    /** Вызывать на главном потоке: собирает cookie и User-Agent встроенного браузера. */
    fun request(ctx: Context): Req? {
        val cookie = try { CookieManager.getInstance().getCookie(BASE) } catch (_: Exception) { null }
        if (cookie == null || !cookie.contains("sessionKey=")) return null
        val ua = try {
            WebSettings.getDefaultUserAgent(ctx)
        } catch (_: Exception) {
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        }
        return Req(cookie, ua)
    }

    fun isStale(ctx: Context): Boolean =
        System.currentTimeMillis() - (cached(ctx)?.at ?: 0L) > STALE_MS

    /** Фоновый поток. */
    fun refresh(ctx: Context, req: Req): Status {
        val headers = mapOf(
            "Cookie" to req.cookie,
            "User-Agent" to req.ua,
            "Accept" to "application/json",
            "Referer" to "$BASE/",
            "anthropic-client-platform" to "web_claude_ai",
        )
        return try {
            var org = Prefs.claudeOrg(ctx)
            if (org.isEmpty()) {
                val (code, body) = Http.get("$BASE/api/organizations", headers)
                if (code == 401 || code == 403) return Status.AUTH
                if (code != 200) return Status.NETWORK
                org = pickOrg(JSONArray(body)) ?: return Status.AUTH
                Prefs.setClaudeOrg(ctx, org)
            }
            val (code, body) = Http.get("$BASE/api/organizations/$org/usage", headers)
            when (code) {
                200 -> {}
                401, 403 -> return Status.AUTH
                404 -> { Prefs.setClaudeOrg(ctx, ""); return Status.NETWORK }
                else -> return Status.NETWORK
            }
            val js = JSONObject(body)
            val five = js.optJSONObject("five_hour")
            val week = js.optJSONObject("seven_day")
            val lim = ClaudeLimits(
                fivePct = pct(five), fiveReset = reset(five),
                weekPct = pct(week), weekReset = reset(week),
                at = System.currentTimeMillis(),
            )
            Prefs.setClaudeCache(ctx, toJson(lim))
            Status.OK
        } catch (_: Exception) {
            Status.NETWORK
        }
    }

    fun cached(ctx: Context): ClaudeLimits? = try {
        val s = Prefs.claudeCache(ctx)
        if (s.isEmpty()) null else JSONObject(s).let {
            ClaudeLimits(it.getInt("fp"), it.getLong("fr"), it.getInt("wp"), it.getLong("wr"), it.getLong("at"))
        }
    } catch (_: Exception) {
        null
    }

    fun logout(ctx: Context) {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        Prefs.setClaudeOrg(ctx, "")
        Prefs.setClaudeCache(ctx, "")
        Prefs.setClaudeStatus(ctx, "")
    }

    private fun pickOrg(arr: JSONArray): String? {
        var first: String? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uuid = o.optString("uuid").takeIf { it.isNotEmpty() } ?: continue
            if (first == null) first = uuid
            val caps = o.optJSONArray("capabilities") ?: continue
            for (j in 0 until caps.length()) if (caps.optString(j) == "chat") return uuid
        }
        return first
    }

    private fun pct(o: JSONObject?): Int {
        if (o == null) return -1
        val u = o.optDouble("utilization", -1.0)
        return if (u.isNaN() || u < 0) -1 else Math.round(u).toInt().coerceIn(0, 100)
    }

    private fun reset(o: JSONObject?): Long {
        val s = o?.optString("resets_at").orEmpty()
        if (s.isEmpty() || s == "null") return 0L
        return try { OffsetDateTime.parse(s).toInstant().toEpochMilli() } catch (_: Exception) { 0L }
    }

    private fun toJson(l: ClaudeLimits) = JSONObject()
        .put("fp", l.fivePct).put("fr", l.fiveReset)
        .put("wp", l.weekPct).put("wr", l.weekReset)
        .put("at", l.at).toString()
}
