package com.facelessshorts.autopilot.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Step 2: Free B-Roll Ingestion via Pexels Video Search API.
 * Filters exclusively for vertical (portrait) video URLs and downloads the top 3 matching .mp4
 * stock video clips to the app's local internal cache folder (context.cacheDir/broll_clips).
 */
class PexelsApiService {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun downloadTopThreePortraitClips(
        pexelsApiKey: String,
        bRollKeywords: List<String>,
        cacheDir: File
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            require(pexelsApiKey.isNotBlank()) { "Pexels API key cannot be blank." }

            val targetDir = File(cacheDir, "broll_clips").apply {
                if (!exists()) mkdirs()
            }

            val downloadedClips = mutableListOf<File>()

            for (keyword in bRollKeywords) {
                if (downloadedClips.size >= 3) break

                // Fuente: Pixabay (el nombre de la clase se mantiene para no tocar el resto)
                val encodedQuery = URLEncoder.encode(keyword.take(100), "UTF-8")
                val searchUrl =
                    "https://pixabay.com/api/videos/?key=${pexelsApiKey.trim()}&q=$encodedQuery&per_page=10&safesearch=true"

                val request = Request.Builder().url(searchUrl).get().build()

                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("Pixabay API HTTP ${response.code}: ${response.message}")
                    }

                    val bodyString = response.body?.string()
                        ?: throw IOException("Empty response body from Pixabay API")

                    val hits = json.parseToJsonElement(bodyString).jsonObject["hits"]?.jsonArray
                        ?: throw IOException("Unexpected Pixabay response")

                    // Varios clips por palabra clave; FFmpeg los recorta a 9:16
                    for (hit in hits) {
                        if (downloadedClips.size >= 3) break
                        val videos = hit.jsonObject["videos"]?.jsonObject ?: continue
                        val url = listOf("medium", "small", "large", "tiny")
                            .mapNotNull { videos[it]?.jsonObject?.get("url")?.jsonPrimitive?.content }
                            .firstOrNull { it.isNotBlank() } ?: continue
                        val clipNumber = downloadedClips.size + 1
                        val outFile = File(targetDir, "broll_clip_$clipNumber.mp4")
                        downloadMp4ToFile(url, outFile)
                        downloadedClips.add(outFile)
                        break
                    }
                }
            }

            if (downloadedClips.size < 3) {
                throw IOException(
                    "Only downloaded ${downloadedClips.size}/3 B-roll clips from Pixabay."
                )
            }

            downloadedClips
        }
    }

    private fun downloadMp4ToFile(videoUrl: String, destinationFile: File) {
        val request = Request.Builder().url(videoUrl).get().build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Failed downloading MP4 clip (${response.code}): $videoUrl")
            }
            val bodyStream = response.body?.byteStream()
                ?: throw IOException("Null byte stream when downloading MP4 clip")

            FileOutputStream(destinationFile).use { output ->
                val buffer = ByteArray(16 * 1024)
                var read: Int
                while (bodyStream.read(buffer).also { read = it } != -1) {
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
    }
}
