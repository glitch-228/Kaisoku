package org.koitharu.kotatsu.settings.about.announcements

import org.json.JSONObject
import java.net.URI
import java.time.Instant

data class ProjectAnnouncement(
    val id: String,
    val title: String,
    val body: String,
    val publishedAt: Long,
    val expiresAt: Long?,
    val url: String?,
)

internal object AnnouncementFeed {
    const val MAX_BYTES = 256L * 1024
    fun parse(raw: String, now: Long, code: Int, unstable: Boolean): List<ProjectAnnouncement> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        val root = JSONObject(raw)
        require(root.optInt("format", 1) == 1)
        val entries = root.getJSONArray("announcements")
        require(entries.length() <= 50)
        val result = LinkedHashMap<String, ProjectAnnouncement>()
        for (index in 0 until entries.length()) {
            val item = entries.getJSONObject(index)
            val id = item.getString("id").trim()
            val title = item.getString("title").trim()
            val body = item.getString("body").trim()
            if (id.isEmpty() || id.length > 128 || title.isEmpty() || title.length > 240 ||
                body.isEmpty() || body.length > 8_000 || id in result) continue
            val audience = item.optString("audience", "all")
            if (audience !in setOf("all", if (unstable) "unstable" else "stable")) continue
            if (code < item.optInt("minCode", 0) || code > item.optInt("maxCode", Int.MAX_VALUE)) continue
            val published = runCatching { Instant.parse(item.getString("publishedAt")).toEpochMilli() }.getOrNull() ?: continue
            val rawExpiry = item.optString("expiresAt").takeIf { it.isNotBlank() && it != "null" }
            val expiry = if (rawExpiry == null) null else
                runCatching { Instant.parse(rawExpiry).toEpochMilli() }.getOrNull() ?: continue
            if (published > now || (expiry != null && expiry <= now)) continue
            val url = item.optString("url").takeIf { value ->
                runCatching { URI(value).let { it.scheme == "https" && !it.host.isNullOrEmpty() && it.userInfo == null } }
                    .getOrDefault(false)
            }
            result[id] = ProjectAnnouncement(id, title, body, published, expiry, url)
        }
        return result.values.sortedByDescending { it.publishedAt }
    }
}
