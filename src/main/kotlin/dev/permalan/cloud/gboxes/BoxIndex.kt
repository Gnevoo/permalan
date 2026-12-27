// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * Index of a GBoxes share: the Drive folder id, its `dir` marker box and the box ids inside it.
 *
 * The index file is shared on Drive as "anyone with the link: reader", so it can be fetched
 * anonymously (no token) with [Companion.fetchPublic]. Ids are Drive file ids
 * (`[A-Za-z0-9_-]{10,100}`).
 */
data class BoxIndex(val v: Int, val folder: String, val dir: String, val boxes: List<String>) {

    /** Every Drive id the share contains: the `dir` marker first, then the boxes. */
    fun allIds(): List<String> = listOf(dir) + boxes

    companion object {

        private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
        private val ID: Regex = Regex("[A-Za-z0-9_-]{10,100}")
        private const val MAX_BOXES = 400

        /** Parses and validates an index document; anything unexpected is an [IOException]. */
        fun parse(json: String): BoxIndex {
            val parsed = try {
                gson.fromJson(json, BoxIndex::class.java)
            } catch (e: Exception) {
                throw IOException("bad index json", e)
            } ?: throw IOException("bad index json: empty")
            if (parsed.v != 1) throw IOException("unsupported index version: ${parsed.v}")
            val folder = parsed.folder ?: throw IOException("bad index: missing folder")
            val dir = parsed.dir ?: throw IOException("bad index: missing dir")
            val boxes = parsed.boxes ?: throw IOException("bad index: missing boxes")
            if (folder.isBlank() || dir.isBlank()) throw IOException("bad index: blank folder/dir")
            if (boxes.isEmpty()) throw IOException("bad index: no boxes")
            if (boxes.size > MAX_BOXES) throw IOException("bad index: too many boxes (${boxes.size})")
            requireId(folder, "folder")
            requireId(dir, "dir")
            for (box in boxes) requireId(box, "box")
            return BoxIndex(1, folder, dir, boxes)
        }

        fun toJson(i: BoxIndex): String = gson.toJson(i)

        /** Reads a link-shared (anyone: reader) file WITHOUT any token. */
        fun fetchPublic(
            indexId: String,
            http: HttpClient = defaultHttp,
            baseUrl: String = "https://drive.usercontent.google.com",
        ): BoxIndex {
            val id = URLEncoder.encode(indexId, StandardCharsets.UTF_8)
            val url = "$baseUrl/download?id=$id&export=download"
            val request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build()
            val response = try {
                http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("index fetch interrupted", e)
            } catch (e: Exception) {
                throw IOException("index fetch failed", e)
            }
            if (response.statusCode() != 200) {
                throw IOException("index not readable: HTTP ${response.statusCode()}")
            }
            return parse(response.body())
        }

        private fun requireId(value: String, what: String) {
            if (!ID.matches(value)) throw IOException("bad index $what id")
        }

        private val defaultHttp: HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
    }
}
