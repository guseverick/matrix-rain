// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.content.Context
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/** Android equivalent of matrixrain/ingest.py — pulls headlines into a local
 * cache that MatrixRenderer mixes into TextLayer's quotes pool. Unlike the
 * desktop side there's no SQLite db: just a capped, deduped JSON blob in
 * SharedPreferences, purged by age on every write.
 *
 * RSS runs unconditionally (public feeds, safe to ship in a shared APK).
 * The optional relay is a second, personal source: this app never talks to
 * any messaging service directly — it just GETs a plain JSON list from a
 * small server you run yourself (see oracle-relay/README.md). Empty
 * url/passphrase (the default for anyone who didn't fill them in by hand in
 * Settings) means that step is simply skipped. */
object HeadlineFetcher {
    private const val PREFS_NAME = "matrixrain_headlines"
    private const val KEY_CACHE = "cache" // JSON array of {"title":..., "at":millis}
    private const val MAX_ENTRIES = 200
    private const val PURGE_MS = 48L * 60 * 60 * 1000 // matches desktop's ingest.purge_hours default
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_RESPONSE_BYTES = 1_000_000 // one hostile/huge feed shouldn't OOM the worker
    private const val MAX_TITLES_PER_SOURCE = 50
    private const val MAX_TITLE_LENGTH = 200

    /** Titles currently in the cache, newest first — mixed into TextLayer's
     * quotes pool by MatrixRenderer. Safe to call from any thread. */
    fun cachedHeadlines(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CACHE, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getJSONObject(it).getString("title") }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Fetches RSS (always) and the optional relay (only if configured),
     * merges with the existing cache, purges anything older than PURGE_MS,
     * caps to MAX_ENTRIES. Blocking — call from a background thread
     * (HeadlineWorker). */
    fun fetchAndCache(context: Context) {
        val settings = MatrixSettings.load(context)
        val now = System.currentTimeMillis()

        val existing = readRaw(context).filter { now - it.second <= PURGE_MS }.toMutableList()
        val seen = existing.map { it.first }.toHashSet()

        for (url in settings.rssFeeds) {
            try {
                for (title in fetchRss(url)) {
                    if (seen.add(title)) existing.add(Pair(title, now))
                }
            } catch (e: Exception) {
                // One dead feed shouldn't block the others — same spirit as
                // ingest.py's per-feed try/except.
            }
        }

        if (settings.relayServerUrl.isNotBlank() && settings.relayServerPassphrase.isNotBlank()) {
            try {
                for (title in fetchRelay(settings.relayServerUrl, settings.relayServerPassphrase)) {
                    if (seen.add(title)) existing.add(Pair(title, now))
                }
            } catch (e: Exception) {
                // Server unreachable/misconfigured — RSS still cached above.
            }
        }

        // Keep the newest MAX_ENTRIES; oldest are dropped first.
        val capped = existing.sortedByDescending { it.second }.take(MAX_ENTRIES)
        writeRaw(context, capped)
    }

    /** POSTs the desired channel list to the relay's /channels endpoint so it
     * can be managed from Settings instead of by hand on the server. Blocking
     * — call from a background thread. No-op if the relay isn't configured. */
    fun pushChannels(relayServerUrl: String, relayServerPassphrase: String, channels: List<String>) {
        if (relayServerUrl.isBlank() || relayServerPassphrase.isBlank()) return
        val base = relayServerUrl.trimEnd('/')
        val body = JSONObject().put("channels", JSONArray(channels)).toString()
            .toByteArray(StandardCharsets.UTF_8)
        val conn = open("$base/channels")
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $relayServerPassphrase")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode !in 200..299) {
                drainError(conn)
                throw IOException("HTTP ${conn.responseCode}")
            }
            conn.inputStream.use { }
        } finally {
            conn.disconnect()
        }
    }

    private fun readRaw(context: Context): List<Pair<String, Long>> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CACHE, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Pair(o.getString("title"), o.getLong("at"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeRaw(context: Context, entries: List<Pair<String, Long>>) {
        val arr = JSONArray()
        for ((title, at) in entries) {
            arr.put(JSONObject().put("title", title).put("at", at))
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CACHE, arr.toString())
            .apply()
    }

    private fun open(urlString: String): HttpURLConnection {
        val conn = URL(urlString).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        return conn
    }

    private fun drainError(conn: HttpURLConnection) {
        try {
            conn.errorStream?.use { it.readBytes() }
        } catch (e: Exception) {
            // best-effort — just here to let the connection be reused/closed cleanly
        }
    }

    /** GETs urlString with the given bearer passphrase (if any), following at
     * most one redirect even across http<->https (HttpURLConnection only
     * auto-follows same-protocol redirects — feeds like BBC's 301 http->https
     * would otherwise fail outright). Caller must close the returned stream. */
    private fun openStream(urlString: String, passphrase: String? = null): InputStream {
        var url = urlString
        var conn: HttpURLConnection
        var redirected = false
        while (true) {
            conn = open(url)
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            if (passphrase != null) conn.setRequestProperty("Authorization", "Bearer $passphrase")
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308) && !redirected) {
                val location = conn.getHeaderField("Location")
                drainError(conn)
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("redirect with no Location")
                url = URL(URL(url), location).toString()
                redirected = true
                continue
            }
            if (code !in 200..299) {
                drainError(conn)
                conn.disconnect()
                throw IOException("HTTP $code")
            }
            return BoundedInputStream(conn.inputStream, MAX_RESPONSE_BYTES)
        }
    }

    /** Throws once more than [limit] bytes have been read — caps how much of
     * a hostile/huge response this process will ever buffer. */
    private class BoundedInputStream(private val wrapped: InputStream, private val limit: Int) : InputStream() {
        private var readSoFar = 0
        override fun read(): Int {
            if (readSoFar >= limit) throw IOException("response too large")
            val b = wrapped.read()
            if (b >= 0) readSoFar++
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (readSoFar >= limit) throw IOException("response too large")
            val n = wrapped.read(b, off, minOf(len, limit - readSoFar))
            if (n > 0) readSoFar += n
            return n
        }
        override fun close() = wrapped.close()
    }

    /** Minimal RSS 2.0 <item><title> extractor (also tolerates Atom's
     * <entry><title>) — enough for feeds like BBC/Lenta; not a full parser. */
    private fun fetchRss(urlString: String): List<String> {
        val titles = ArrayList<String>()
        openStream(urlString).use { stream ->
            val parser = Xml.newPullParser()
            parser.setInput(stream, null)
            var inItem = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT && titles.size < MAX_TITLES_PER_SOURCE) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "item", "entry" -> inItem = true
                        "title" -> if (inItem) {
                            val text = parser.nextText().trim().take(MAX_TITLE_LENGTH)
                            if (text.isNotEmpty()) titles.add(text)
                        }
                    }
                } else if (event == XmlPullParser.END_TAG && (parser.name == "item" || parser.name == "entry")) {
                    inItem = false
                }
                event = parser.next()
            }
        }
        return titles
    }

    /** Expected server contract: GET {relayServerUrl}/headlines returns a
     * plain JSON array of objects with at least a "title" string field, e.g.
     * [{"title": "..."}, ...] — see oracle-relay/relay_server.py. Auth via a
     * bearer passphrase, not IP/VPN — see oracle-relay/README.md for why
     * (shared-APK privacy: default empty = disabled for everyone who didn't
     * configure it by hand). */
    private fun fetchRelay(relayServerUrl: String, passphrase: String): List<String> {
        val titles = ArrayList<String>()
        val url = "${relayServerUrl.trimEnd('/')}/headlines"
        openStream(url, passphrase).use { stream ->
            val text = stream.bufferedReader(Charsets.UTF_8).readText()
            val arr = JSONArray(text)
            for (i in 0 until minOf(arr.length(), MAX_TITLES_PER_SOURCE)) {
                val title = arr.getJSONObject(i).optString("title").trim().take(MAX_TITLE_LENGTH)
                if (title.isNotEmpty()) titles.add(title)
            }
        }
        return titles
    }
}
