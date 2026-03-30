package iad1tya.echo.music.utils

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.util.Base64

object SpotifyImportHelper {
    private const val TAG = "SpotifyImportHelper"
    private const val SPOTIFY_CLIENT_ID = "00d701940e8d48e9a047f07c8f424776"
    private const val SPOTIFY_CLIENT_SECRET = "5dacda92bc364a7c8ad18ec63e146e04"
    private val gson = Gson()
    private val client = OkHttpClient()

    data class ImportProgress(
        val playlistName: String,
        val totalTracks: Int,
        val processedTracks: Int,
        val foundSongIds: List<String>,
        val failedTracks: List<String>,
    )

    data class SpotifyUserPlaylist(
        val id: String,
        val name: String,
        val trackCount: Int,
        val imageUrl: String?,
        val owner: String,
        val url: String,
    )

    private val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    suspend fun getPlaylistSongs(
        url: String,
        spDcCookie: String? = null,
        directAccessToken: String? = null,
        refreshToken: String? = null,
        onAccessTokenRefreshed: ((String) -> Unit)? = null,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): Pair<String, List<Pair<String, String>>> =
        withContext(Dispatchers.IO) {
            val playlistId = extractPlaylistId(url)
            if (playlistId == null) {
                Log.e(TAG, "Could not extract playlist ID from: $url")
                return@withContext "Spotify Import" to emptyList()
            }

            var effectiveToken = directAccessToken?.takeIf { it.isNotBlank() }

            if (!effectiveToken.isNullOrBlank()) {
                Log.i(TAG, "Strategy 1a: validating supplied token")
                if (!isTokenValid(effectiveToken)) {
                    Log.w(TAG, "Supplied token invalid/expired, trying refresh/cookie fallback")
                    val refreshed = refreshToken?.takeIf { it.isNotBlank() }?.let(::refreshAccessToken)
                    if (!refreshed.isNullOrBlank()) {
                        effectiveToken = refreshed
                        onAccessTokenRefreshed?.invoke(refreshed)
                    } else if (!spDcCookie.isNullOrBlank()) {
                        effectiveToken = getUserTokenFromSpDc(spDcCookie)
                    } else {
                        effectiveToken = null
                    }
                }
            } else if (!spDcCookie.isNullOrBlank()) {
                Log.i(TAG, "Strategy 1b: deriving user token from sp_dc")
                effectiveToken = getUserTokenFromSpDc(spDcCookie)
            }

            if (!effectiveToken.isNullOrBlank()) {
                val result = fetchWithSingleToken(playlistId, effectiveToken, onProgress)
                if (result.second.isNotEmpty()) {
                    Log.i(TAG, "Strategy 1 -> ${result.second.size} songs")
                    return@withContext result
                }
                Log.w(TAG, "Strategy 1 returned 0 tracks. Falling through.")
            }

            Log.i(TAG, "Strategy 2: per-offset fresh anonymous tokens")
            val result2 = fetchWithPerOffsetTokens(playlistId)
            if (result2.second.isNotEmpty()) {
                Log.i(TAG, "Strategy 2 -> ${result2.second.size} songs")
                return@withContext result2
            }

            Log.i(TAG, "Strategy 3: embed scraping")
            val result3 = scrapeEmbed(playlistId)
            if (result3.second.isNotEmpty()) {
                Log.i(TAG, "Strategy 3 -> ${result3.second.size} songs")
                return@withContext result3
            }

            Log.e(TAG, "All strategies failed for $playlistId")
            "Spotify Import" to emptyList()
        }

    suspend fun getUserPlaylists(token: String): List<SpotifyUserPlaylist> =
        withContext(Dispatchers.IO) {
            val result = mutableListOf<SpotifyUserPlaylist>()

            try {
                val meta = apiGet("https://api.spotify.com/v1/me/tracks?limit=1", token)
                val total = meta?.get("total")?.asInt ?: 0
                if (total > 0) {
                    result.add(
                        SpotifyUserPlaylist(
                            id = "liked_songs",
                            name = "Liked Songs",
                            trackCount = total,
                            imageUrl = "https://misc.scdn.co/liked-songs/liked-songs-300.png",
                            owner = "You",
                            url = "https://open.spotify.com/collection/tracks",
                        ),
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed getting Liked Songs count", e)
            }

            var url: String? = "https://api.spotify.com/v1/me/playlists?limit=50"
            while (url != null) {
                val json = apiGetOrThrow(url, token)
                val itemsElement = json.get("items")
                if (itemsElement == null || !itemsElement.isJsonArray) break

                for (item in itemsElement.asJsonArray) {
                    val obj = item?.asJsonObject ?: continue
                    val id = obj.get("id")?.asString ?: continue
                    val name = obj.get("name")?.asString ?: continue

                    val tracksElement = obj.get("tracks")
                    val total =
                        if (tracksElement != null && tracksElement.isJsonObject) {
                            tracksElement.asJsonObject.get("total")?.asInt ?: 0
                        } else {
                            0
                        }

                    val imagesElement = obj.get("images")
                    val img =
                        if (imagesElement != null && imagesElement.isJsonArray && imagesElement.asJsonArray.size() > 0) {
                            val firstImg = imagesElement.asJsonArray.get(0)
                            if (firstImg.isJsonObject) firstImg.asJsonObject.get("url")?.asString else null
                        } else {
                            null
                        }

                    val ownerElement = obj.get("owner")
                    val owner =
                        if (ownerElement != null && ownerElement.isJsonObject) {
                            ownerElement.asJsonObject.get("display_name")?.asString ?: ""
                        } else {
                            ""
                        }

                    val href = "https://open.spotify.com/playlist/$id"
                    result.add(SpotifyUserPlaylist(id, name, total, img, owner, href))
                }
                val next = json.get("next")
                url = if (next != null && !next.isJsonNull && next.asString.isNotBlank()) next.asString else null
            }
            Log.i(TAG, "getUserPlaylists: ${result.size} playlists")
            result
        }

    suspend fun searchYouTubeForSong(title: String, artist: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val query = "$title $artist"
                val result = com.echo.innertube.YouTube.search(query, com.echo.innertube.YouTube.SearchFilter.FILTER_SONG)
                result
                    .getOrNull()
                    ?.items
                    ?.filterIsInstance<com.echo.innertube.models.SongItem>()
                    ?.firstOrNull()
                    ?.id
            } catch (e: Exception) {
                Log.e(TAG, "YouTube search failed for '$title - $artist': ${e.message}")
                null
            }
        }

    private fun extractPlaylistId(url: String): String? {
        listOf(
            Regex("playlist/([a-zA-Z0-9]+)"),
            Regex("playlist%2F([a-zA-Z0-9]+)"),
        ).forEach { pattern ->
            pattern.find(url)?.groupValues?.get(1)?.let { return it }
        }
        return null
    }

    private fun normalizeSpDcCookie(raw: String): String? {
        val value = raw.trim()
        if (value.isBlank()) return null
        return when {
            value.startsWith("sp_dc=") -> value.substringAfter("sp_dc=").substringBefore(";").trim()
            else -> value.substringBefore(";").trim()
        }.takeIf { it.isNotBlank() }
    }

    private fun getAnonymousToken(): String? {
        return try {
            val body =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("https://open.spotify.com/get_access_token?reason=transport&productType=web_player")
                            .header("User-Agent", DESKTOP_UA)
                            .header("Accept", "application/json")
                            .header("Referer", "https://open.spotify.com/")
                            .build(),
                    ).execute()
                    .body
                    ?.string() ?: return null
            gson.fromJson(body, JsonObject::class.java).get("accessToken")?.asString
        } catch (e: Exception) {
            Log.e(TAG, "getAnonymousToken: ${e.message}")
            null
        }
    }

    private fun getUserTokenFromSpDc(spDcCookie: String): String? {
        return try {
            val normalizedCookie = normalizeSpDcCookie(spDcCookie) ?: return null
            val body =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("https://open.spotify.com/get_access_token?reason=transport&productType=web_player")
                            .header("User-Agent", DESKTOP_UA)
                            .header("Accept", "application/json")
                            .header("Referer", "https://open.spotify.com/")
                            .header("Cookie", "sp_dc=$normalizedCookie")
                            .build(),
                    ).execute()
                    .body
                    ?.string() ?: return null

            val json = gson.fromJson(body, JsonObject::class.java)
            val isAnonymous = json.get("isAnonymous")?.asBoolean ?: true
            if (isAnonymous) {
                Log.w(TAG, "sp_dc exchange returned anonymous token")
            }
            json.get("accessToken")?.asString
        } catch (e: Exception) {
            Log.e(TAG, "getUserTokenFromSpDc failed: ${e.message}")
            null
        }
    }

    private fun isTokenValid(token: String): Boolean =
        try {
            apiGetOrThrow("https://api.spotify.com/v1/me", token)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Token validation failed: ${e.message}")
            false
        }

    private fun refreshAccessToken(refreshToken: String): String? {
        return try {
            val body =
                FormBody
                    .Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", refreshToken)
                    .build()

            val authHeader =
                "Basic " +
                    Base64
                        .getEncoder()
                        .encodeToString("$SPOTIFY_CLIENT_ID:$SPOTIFY_CLIENT_SECRET".toByteArray(Charsets.UTF_8))

            val request =
                Request
                    .Builder()
                    .url("https://accounts.spotify.com/api/token")
                    .post(body)
                    .header("Authorization", authHeader)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: return null

            if (!response.isSuccessful) {
                Log.e(TAG, "refreshAccessToken failed: HTTP ${response.code} $responseBody")
                return null
            }

            gson.fromJson(responseBody, JsonObject::class.java).get("access_token")?.asString
        } catch (e: Exception) {
            Log.e(TAG, "refreshAccessToken failed: ${e.message}")
            null
        }
    }

    @Throws(Exception::class)
    private fun apiGetOrThrow(url: String, token: String): JsonObject {
        val resp =
            client.newCall(
                Request
                    .Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .build(),
            ).execute()
        val body = resp.body?.string() ?: throw Exception("Empty response body")
        if (!resp.isSuccessful) {
            Log.e(TAG, "API Error: HTTP ${resp.code} - $body")
            throw Exception("HTTP ${resp.code}: $body")
        }
        return gson.fromJson(body, JsonObject::class.java)
    }

    private fun apiGet(url: String, token: String): JsonObject? {
        return try {
            val resp =
                client.newCall(
                    Request
                        .Builder()
                        .url(url)
                        .header("Authorization", "Bearer $token")
                        .header("Accept", "application/json")
                        .build(),
                ).execute()
            val body = resp.body?.string() ?: return null
            if (resp.code == 401 || resp.code == 403) {
                Log.w(TAG, "apiGet ${resp.code} for $url")
                return null
            }
            gson.fromJson(body, JsonObject::class.java)
        } catch (e: Exception) {
            Log.e(TAG, "apiGet failed: ${e.message}")
            null
        }
    }

    private fun parseItems(json: JsonObject): List<Pair<String, String>> {
        val songs = mutableListOf<Pair<String, String>>()
        val items = json.getAsJsonArray("items") ?: return songs
        for (item in items) {
            val obj = item?.asJsonObject ?: continue
            if (obj.get("track")?.isJsonNull == true) continue
            val track = obj.getAsJsonObject("track") ?: continue
            val name = track.get("name")?.asString?.takeIf { it.isNotBlank() } ?: continue
            val artists =
                track
                    .getAsJsonArray("artists")
                    ?.mapNotNull { it?.asJsonObject?.get("name")?.asString?.takeIf { a -> a.isNotBlank() } }
                    ?.joinToString(", ") ?: ""
            songs.add(name to artists)
        }
        return songs
    }

    private suspend fun fetchWithSingleToken(
        playlistId: String,
        token: String,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): Pair<String, List<Pair<String, String>>> {
        val songs = mutableListOf<Pair<String, String>>()
        var playlistName = ""
        var total = 0
        var trackEndpoint = ""

        try {
            if (playlistId == "liked_songs") {
                playlistName = "Liked Songs"
                val meta = apiGetOrThrow("https://api.spotify.com/v1/me/tracks?limit=1", token)
                total = meta.get("total")?.asInt ?: 0
                trackEndpoint = "https://api.spotify.com/v1/me/tracks"
            } else {
                val meta = apiGetOrThrow("https://api.spotify.com/v1/playlists/$playlistId?fields=name,tracks.total", token)
                playlistName = meta.get("name")?.asString ?: ""
                total = meta.getAsJsonObject("tracks")?.get("total")?.asInt ?: 0
                trackEndpoint = "https://api.spotify.com/v1/playlists/$playlistId/tracks"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed metadata fetch", e)
            return playlistName to songs
        }

        Log.i(TAG, "fetchWithSingleToken: '$playlistName', initial total=$total")

        var offset = 0
        val limit = 50
        var emptyConsecutivePages = 0

        while (offset < total.coerceAtLeast(1) || emptyConsecutivePages < 2) {
            val url = "$trackEndpoint?offset=$offset&limit=$limit"
            val json = apiGet(url, token) ?: break
            if (json.has("error")) {
                Log.e(TAG, "API error: ${json.getAsJsonObject("error")}")
                break
            }
            val page = parseItems(json)
            songs.addAll(page)
            Log.d(TAG, "offset=$offset -> ${page.size} items extracted, total so far: ${songs.size}")

            onProgress?.invoke(songs.size, total)
            kotlinx.coroutines.delay(100)

            if (page.isEmpty() && offset >= total) {
                emptyConsecutivePages++
            } else {
                emptyConsecutivePages = 0
            }

            val next = json.get("next")
            val hasNext = next != null && !next.isJsonNull && next.asString.isNotBlank()

            offset += limit
            if (!hasNext && offset >= total) break
        }
        return playlistName to songs
    }

    private fun fetchWithPerOffsetTokens(playlistId: String): Pair<String, List<Pair<String, String>>> {
        val songs = mutableListOf<Pair<String, String>>()

        val initToken = getAnonymousToken() ?: return "" to emptyList()
        val meta = apiGet("https://api.spotify.com/v1/playlists/$playlistId?fields=name,tracks.total", initToken) ?: return "" to emptyList()

        val playlistName = meta.get("name")?.asString ?: ""
        val total = meta.getAsJsonObject("tracks")?.get("total")?.asInt ?: 0
        Log.i(TAG, "fetchWithPerOffsetTokens: '$playlistName', total=$total")

        if (total == 0) return playlistName to emptyList()

        val limit = 100
        var offset = 0
        while (offset < total) {
            val pageToken = getAnonymousToken()
            if (pageToken == null) {
                Log.e(TAG, "Could not get fresh token for offset=$offset")
                break
            }
            val url = "https://api.spotify.com/v1/playlists/$playlistId/tracks?offset=$offset&limit=$limit"
            Log.d(TAG, "Fetching offset=$offset with fresh token ${pageToken.take(12)}...")
            val json = apiGet(url, pageToken)
            if (json == null || json.has("error")) {
                Log.e(TAG, "offset=$offset failed: ${json?.getAsJsonObject("error")}")
                break
            }
            val page = parseItems(json)
            songs.addAll(page)
            Log.i(TAG, "offset=$offset -> ${page.size} items, total so far: ${songs.size}")
            if (page.isEmpty()) break
            offset += limit
        }

        return playlistName to songs
    }

    private fun scrapeEmbed(playlistId: String): Pair<String, List<Pair<String, String>>> {
        val songs = mutableListOf<Pair<String, String>>()
        return try {
            val doc =
                Jsoup
                    .connect("https://open.spotify.com/embed/playlist/$playlistId")
                    .userAgent(DESKTOP_UA)
                    .timeout(20_000)
                    .get()
            val scriptEl = doc.select("script#__NEXT_DATA__").first() ?: return "" to emptyList()
            val entity =
                gson
                    .fromJson(scriptEl.html(), JsonObject::class.java)
                    .getAsJsonObject("props")
                    ?.getAsJsonObject("pageProps")
                    ?.getAsJsonObject("state")
                    ?.getAsJsonObject("data")
                    ?.getAsJsonObject("entity") ?: return "" to emptyList()
            val playlistName = entity.get("name")?.asString ?: ""
            entity.getAsJsonArray("trackList")?.forEach { el ->
                val t = el.asJsonObject ?: return@forEach
                val title = t.get("title")?.asString?.takeIf { it.isNotBlank() } ?: return@forEach
                val subtitle = t.get("subtitle")?.asString ?: ""
                songs.add(title to subtitle)
            }
            playlistName to songs
        } catch (e: Exception) {
            Log.e(TAG, "scrapeEmbed failed: ${e.message}")
            "" to emptyList()
        }
    }
}
