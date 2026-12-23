package com.example.pokemonscanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

class CardApi(private val base: String, private val token: String) {
    private fun endpoint(path: String, params: Map<String, String>): String {
        val uri = URI(base)
        require(uri.scheme == "https" || (BuildConfig.DEBUG && uri.scheme == "http")) { "Use HTTPS for your backend" }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) { "Invalid backend address" }
        return base.trimEnd('/') + path + "?" + params.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
    }
    private fun bytes(path: String, params: Map<String, String>): ByteArray {
        val connection = URI(endpoint(path, params)).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 90000
        connection.instanceFollowRedirects = false
        if (token.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val data = stream?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    require(out.size() + n <= 8 * 1024 * 1024) { "Response too large" }
                    out.write(chunk, 0, n)
                }
                out.toByteArray()
            } ?: ByteArray(0)
            if (status !in 200..299) {
                val message = runCatching { JSONObject(String(data)).optString("error") }.getOrDefault("")
                error(message.ifBlank { "Backend HTTP $status" })
            }
            return data
        } finally { connection.disconnect() }
    }
    suspend fun get(path: String, vararg params: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        JSONObject(String(bytes(path, params.toMap()), Charsets.UTF_8))
    }
    suspend fun image(url: String): Bitmap = withContext(Dispatchers.IO) {
        val data = bytes("/image", mapOf("url" to url))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        require(bounds.outWidth in 1..20000 && bounds.outHeight in 1..20000) { "Unsupported image size" }
        val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (bounds.outWidth / opts.inSampleSize > 450 || bounds.outHeight / opts.inSampleSize > 630) opts.inSampleSize *= 2
        BitmapFactory.decodeByteArray(data, 0, data.size, opts) ?: error("Cannot decode reference image")
    }
}

object CardNumbers {
    private val pattern = Regex("\\b([A-Za-z]*\\d+)\\s*/\\s*([A-Za-z]*\\d+)\\b")
    fun find(text: String): String = pattern.find(text)?.value?.replace(" ", "") ?: ""
    fun numerator(text: String): String = text.substringBefore('/').trim()
    fun equivalent(a: String, b: String): Boolean {
        fun normalized(s: String): String {
            val n = numerator(s).uppercase()
            val m = Regex("([A-Z]*)([0-9]+)").matchEntire(n) ?: return n
            return m.groupValues[1] + m.groupValues[2].trimStart('0').ifEmpty { "0" }
        }
        return normalized(a) == normalized(b)
    }
}

/** dHash rank is a heuristic, never a calibrated identification probability. */
object ImageRanker {
    private fun hash(source: Bitmap, artwork: Boolean): Long {
        val region = if (artwork) Bitmap.createBitmap(source, source.width / 10, source.height / 5,
            source.width * 8 / 10, source.height * 4 / 10) else source
        val small = Bitmap.createScaledBitmap(region, 9, 8, true)
        fun luminance(p: Int): Int = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000
        var result = 0L
        for (y in 0..7) for (x in 0..7) {
            if (luminance(small.getPixel(x, y)) > luminance(small.getPixel(x + 1, y))) result = result or (1L shl (y * 8 + x))
        }
        if (small !== source && small !== region) small.recycle()
        if (region !== source) region.recycle()
        return result
    }
    fun distance(scan: Bitmap, reference: Bitmap): Int =
        java.lang.Long.bitCount(hash(scan, false) xor hash(reference, false)) +
        java.lang.Long.bitCount(hash(scan, true) xor hash(reference, true))
}
