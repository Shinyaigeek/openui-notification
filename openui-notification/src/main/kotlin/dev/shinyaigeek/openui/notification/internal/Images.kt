package dev.shinyaigeek.openui.notification.internal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pictures for a notification. The shade cannot fetch a URL: an image in a notification is a
 * bitmap this process decoded. So it is fetched here (http, https or a data URI), decoded no
 * larger than asked, and kept for the next post of the same answer.
 */
internal object Images {
    private val cache = LruCache<String, Bitmap>(8)

    suspend fun load(src: String, maxSide: Int): Bitmap? = cache.get(src) ?: withContext(Dispatchers.IO) {
        runCatching {
            val bytes = when {
                src.startsWith("data:") -> Base64.decode(src.substringAfter(","), Base64.DEFAULT)
                src.startsWith("https://") || src.startsWith("http://") ->
                    (URL(src).openConnection() as HttpURLConnection).run {
                        connectTimeout = 5000
                        readTimeout = 5000
                        try { inputStream.use { it.readBytes() } } finally { disconnect() }
                    }
                else -> return@runCatching null
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()?.also { cache.put(src, it) }
    }
}
