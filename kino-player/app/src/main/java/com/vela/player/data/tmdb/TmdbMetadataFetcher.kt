package com.vela.player.data.tmdb

import android.content.Context
import com.vela.player.data.local.dao.SeriesDao
import com.vela.player.data.preferences.UserPreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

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
 * Optional, OFF-by-default metadata fetcher using the user's own free TMDB API key.
 * Zero network calls are ever made unless the user enables TMDB in Settings and pastes an API key.
 * All fetched images and metadata are cached locally to disk so the app stays offline afterwards.
 */
@Singleton
class TmdbMetadataFetcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val seriesDao: SeriesDao,
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json
) {
    private val cacheDir: File by lazy {
        File(context.filesDir, "tmdb_cache").apply { mkdirs() }
    }

    suspend fun fetchMissingSeriesMetadata(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = preferencesRepository.settingsFlow.first()
            if (!settings.tmdbEnabled || settings.tmdbApiKey.isBlank()) {
                return@runCatching 0
            }

            val apiKey = settings.tmdbApiKey.trim()
            val allSeries = seriesDao.getAllSnapshot()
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

                seriesDao.updateTmdbMetadata(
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

    private fun httpGetString(urlString: String): String? {
        return runCatching {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                requestMethod = "GET"
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun downloadImageToCache(urlString: String, fileName: String): String? {
        val dest = File(cacheDir, fileName)
        if (dest.exists() && dest.length() > 1024L) return dest.absolutePath
        return runCatching {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 10_000
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    }
                    dest.takeIf { it.exists() && it.length() > 1024L }?.absolutePath
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
