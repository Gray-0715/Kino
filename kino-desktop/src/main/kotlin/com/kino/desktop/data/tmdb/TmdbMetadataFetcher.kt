package com.kino.desktop.data.tmdb

import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.local.KinoDatabase
import com.kino.desktop.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

@Serializable
private data class TmdbSearchResponse(
    val results: List<TmdbTvResult> = emptyList()
)

@Serializable
private data class TmdbTvResult(
    val id: Int,
    val name: String = "",
    val overview: String = "",
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null
)

/**
 * Optional, OFF-by-default metadata fetcher using the user's own free TMDB v3 API key.
 * Zero network calls are ever made unless explicitly enabled in Settings.
 */
class TmdbMetadataFetcher(
    private val database: KinoDatabase,
    private val preferencesRepository: UserPreferencesRepository,
    private val cacheDir: File = AppPaths.tmdbCacheDir,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    suspend fun fetchMissingSeriesMetadata(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = preferencesRepository.current()
            if (!settings.tmdbEnabled || settings.tmdbApiKey.isBlank()) {
                return@runCatching 0
            }

            val apiKey = settings.tmdbApiKey.trim()
            val allSeries = database.getAllSeriesSnapshot()
            var updatedCount = 0

            for (series in allSeries) {
                if (series.tmdbId != null && !series.overview.isNullOrBlank()) continue
                val encodedQuery = URLEncoder.encode(series.title, "UTF-8")
                val searchUrl = "https://api.themoviedb.org/3/search/tv?api_key=$apiKey&query=$encodedQuery"
                val body = httpGetString(searchUrl) ?: continue
                val parsed = runCatching { json.decodeFromString<TmdbSearchResponse>(body) }.getOrNull() ?: continue
                val match = parsed.results.firstOrNull() ?: continue

                val localPoster = match.posterPath?.let { path ->
                    downloadImageToCache("https://image.tmdb.org/t/p/w500$path", "${series.seriesId}_poster.jpg")
                }
                val localBackdrop = match.backdropPath?.let { path ->
                    downloadImageToCache("https://image.tmdb.org/t/p/w780$path", "${series.seriesId}_backdrop.jpg")
                }

                database.updateTmdbMetadata(
                    seriesId = series.seriesId,
                    posterPath = localPoster ?: series.posterPath,
                    backdropPath = localBackdrop ?: series.backdropPath,
                    overview = match.overview.takeIf { it.isNotBlank() } ?: series.overview,
                    tmdbId = match.id
                )
                updatedCount++
            }
            updatedCount
        }
    }

    private fun httpGetString(urlString: String): String? = runCatching {
        val conn = (URI(urlString).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            requestMethod = "GET"
        }
        try {
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun downloadImageToCache(urlString: String, fileName: String): String? {
        cacheDir.mkdirs()
        val dest = File(cacheDir, fileName)
        if (dest.exists() && dest.length() > 1024L) return dest.absolutePath
        return runCatching {
            val conn = (URI(urlString).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 10_000
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { input -> dest.outputStream().use { out -> input.copyTo(out) } }
                    dest.takeIf { it.exists() && it.length() > 1024L }?.absolutePath
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
