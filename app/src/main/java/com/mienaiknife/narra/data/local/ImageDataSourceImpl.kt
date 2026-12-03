/*
 * Copyright 2025 Narra Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.mienaiknife.narra.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.graphics.scale
import com.mienaiknife.narra.utils.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import kotlin.math.roundToInt

class ImageDataSourceImpl
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
) : ImageDataSource {
    private val imagesDir: File by lazy {
        File(context.filesDir, "images").apply {
            if (!exists()) mkdirs()
        }
    }

    override suspend fun downloadAndSaveImage(
        url: String,
        fileName: String,
    ): String? = withContext(Dispatchers.IO) {
        var staged: File? = null
        try {
            val base = fileName.substringBeforeLast('.')
            // Content-addressed callers reuse one name per URL or asset, so an existing file is
            // already what this download would write.
            findStoredImage(base)?.let { return@withContext it.absolutePath }

            val request = Request.Builder().url(url).build()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body
                val knownExtension = extensionFromContentType(response.header("Content-Type"))
                // Download into a .tmp file first: a failed transfer must never leave a half file
                // with a real extension, and the bytes are re-encoded before they are kept.
                val staging = File(imagesDir, "$base.$TEMP_EXTENSION")
                staged = staging
                FileOutputStream(staging).use { output ->
                    body.byteStream().copyTo(output)
                }
                storeDownscaled(staging, base, knownExtension ?: sniffExtension(staging))
            }
        } catch (e: OutOfMemoryError) {
            // OutOfMemoryError is an Error, not an Exception: without this the app would crash
            // while trying to decode an oversized image.
            Log.e("ImageDataSource", "Ran out of memory while saving image: $url", e)
            null
        } catch (e: Exception) {
            Log.e("ImageDataSource", "Failed to download image: $url", e)
            null
        } finally {
            staged?.delete()
        }
    }

    override suspend fun saveImage(
        data: ByteArray,
        fileName: String,
    ): String? = withContext(Dispatchers.IO) {
        var staged: File? = null
        try {
            val base = fileName.substringBeforeLast('.')
            findStoredImage(base)?.let { return@withContext it.absolutePath }

            val staging = File(imagesDir, "$base.$TEMP_EXTENSION")
            staged = staging
            FileOutputStream(staging).use { output ->
                output.write(data)
            }
            storeDownscaled(staging, base, sniffExtension(data))
        } catch (e: OutOfMemoryError) {
            Log.e("ImageDataSource", "Ran out of memory while saving image: $fileName", e)
            null
        } catch (e: Exception) {
            Log.e("ImageDataSource", "Failed to save image: $fileName", e)
            null
        } finally {
            staged?.delete()
        }
    }

    override suspend fun pruneUnreferenced(referencedPaths: Set<String>) {
        withContext(Dispatchers.IO) {
            imagesDir.listFiles()?.forEach { file ->
                if (file.isFile && file.absolutePath !in referencedPaths) {
                    if (!file.delete()) {
                        Log.w("ImageDataSource", "Failed to delete orphaned image: ${file.name}")
                    }
                }
            }
        }
    }

    /**
     * Moves [staged] into the images directory as `$base.<extension>`, downscaling it first.
     *
     * Thumbnails render at 64–140 dp and notification artwork at 800 px, so full-resolution source
     * images are pure waste on disk. Images that are already small keep their original bytes;
     * everything else is re-encoded as WEBP on API 30+, JPEG below that, or PNG when the source has
     * transparency (flattening a transparent logo onto black looks broken). Any failure falls back
     * to the original bytes so an image is never lost to a decode problem.
     */
    private fun storeDownscaled(
        staged: File,
        base: String,
        sourceExtension: String,
    ): String? {
        val bounds = readBounds(staged) ?: return renameToFinal(staged, base, sourceExtension)
        val longestEdge = maxOf(bounds.outWidth, bounds.outHeight)
        if (staged.length() <= KEEP_ORIGINAL_BYTES && longestEdge <= MAX_IMAGE_EDGE) {
            return renameToFinal(staged, base, sourceExtension)
        }

        val bitmap = decodeDownscaled(staged, longestEdge)
            ?: return renameToFinal(staged, base, sourceExtension)
        return try {
            val format = compressFormatFor(bitmap)
            val target = File(imagesDir, "$base.${extensionFor(format)}")
            val written = try {
                FileOutputStream(target).use { output ->
                    bitmap.compress(format, qualityFor(format), output)
                }
            } catch (e: Exception) {
                Log.e("ImageDataSource", "Failed to re-encode image: ${staged.name}", e)
                false
            }
            if (written) {
                staged.delete()
                target.absolutePath
            } else {
                target.delete()
                renameToFinal(staged, base, sourceExtension)
            }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Decodes with a power-of-two subsample, then scales the remainder down to [MAX_IMAGE_EDGE].
     *
     * The catch clauses take `Throwable` on purpose: a decode on a real device can fail with an
     * `OutOfMemoryError` (an `Error`, not an `Exception`), and the JVM unit tests run against the
     * mockable `android.jar`, where the platform bitmap stack throws `UnsatisfiedLinkError`. Either
     * way the caller falls back to the original bytes instead of losing the image.
     */
    private fun decodeDownscaled(
        file: File,
        longestEdge: Int,
    ): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(longestEdge)
        }
        val sampled = try {
            BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (t: Throwable) {
            Log.e("ImageDataSource", "Failed to decode image: ${file.name}", t)
            null
        } ?: return null

        val sampledLongestEdge = maxOf(sampled.width, sampled.height)
        if (sampledLongestEdge <= MAX_IMAGE_EDGE) return sampled

        val ratio = MAX_IMAGE_EDGE.toFloat() / sampledLongestEdge
        return try {
            sampled
                .scale(
                    (sampled.width * ratio).roundToInt().coerceAtLeast(1),
                    (sampled.height * ratio).roundToInt().coerceAtLeast(1),
                )
                .also { scaled ->
                    if (scaled !== sampled) sampled.recycle()
                }
        } catch (t: Throwable) {
            // The subsampled bitmap is still usable, just larger than the target edge.
            Log.e("ImageDataSource", "Failed to scale image: ${file.name}", t)
            sampled
        }
    }

    private fun readBounds(file: File): BitmapFactory.Options? = try {
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }.also { options ->
            BitmapFactory.decodeFile(file.absolutePath, options)
        }.takeIf { it.outWidth > 0 && it.outHeight > 0 }
    } catch (t: Throwable) {
        // See decodeDownscaled: the decoder reports failures as Exception *and* as Error.
        Log.e("ImageDataSource", "Failed to inspect image bounds: ${file.name}", t)
        null
    }

    private fun sampleSizeFor(longestEdge: Int): Int {
        var sampleSize = 1
        var edge = longestEdge
        while (edge / 2 >= MAX_IMAGE_EDGE) {
            edge /= 2
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun compressFormatFor(bitmap: Bitmap): Bitmap.CompressFormat {
        if (bitmap.hasAlpha()) return Bitmap.CompressFormat.PNG
        // WEBP_LOSSY exists from API 30; older devices encode JPEG instead.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Bitmap.CompressFormat.WEBP_LOSSY
        return Bitmap.CompressFormat.JPEG
    }

    private fun qualityFor(format: Bitmap.CompressFormat): Int = when (format) {
        Bitmap.CompressFormat.PNG -> PNG_QUALITY
        Bitmap.CompressFormat.JPEG -> JPEG_QUALITY
        else -> WEBP_QUALITY
    }

    private fun extensionFor(format: Bitmap.CompressFormat): String = when (format) {
        Bitmap.CompressFormat.PNG -> "png"
        Bitmap.CompressFormat.JPEG -> "jpg"
        else -> "webp"
    }

    /** Keeps the original bytes, only giving them the extension their magic bytes imply. */
    private fun renameToFinal(
        staged: File,
        base: String,
        extension: String,
    ): String? {
        val target = File(imagesDir, "$base.$extension")
        if (staged.renameTo(target)) return target.absolutePath
        // rename(2) replaces an existing file, but a target on another volume or a stale duplicate
        // can still fail; drop the old copy and retry once.
        if (target.exists() && target.delete() && staged.renameTo(target)) return target.absolutePath
        Log.w("ImageDataSource", "Failed to store image: ${target.name}")
        return null
    }

    /**
     * The stored file for [base], if any. Extensions are the ones this class writes (content type or
     * sniffed magic bytes), so a handful of stats is cheaper than listing the whole directory.
     */
    private fun findStoredImage(base: String): File? {
        for (extension in STORED_EXTENSIONS) {
            val candidate = File(imagesDir, "$base.$extension")
            if (candidate.isFile) return candidate
        }
        return null
    }

    private fun extensionFromContentType(contentType: String?): String? = when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        "image/heic", "image/heif" -> "heic"
        else -> null
    }

    private fun sniffExtension(file: File): String = try {
        val header = ByteArray(MAGIC_LENGTH)
        val read = file.inputStream().use { it.read(header) }
        sniffExtension(if (read > 0) header.copyOf(read) else ByteArray(0))
    } catch (e: Exception) {
        Log.e("ImageDataSource", "Failed to sniff image type: ${file.name}", e)
        DEFAULT_EXTENSION
    }

    private fun sniffExtension(bytes: ByteArray): String = when {
        bytes.startsWith(PNG_MAGIC) -> "png"
        bytes.startsWith(JPEG_MAGIC) -> "jpg"
        bytes.startsWith(GIF_MAGIC) -> "gif"
        bytes.isWebP() -> "webp"
        bytes.startsWith(BMP_MAGIC) -> "bmp"
        else -> DEFAULT_EXTENSION
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun ByteArray.isWebP(): Boolean = size >= 12 && copyOfRange(0, 4).contentEquals(WEBP_RIFF_MAGIC) && copyOfRange(8, 12).contentEquals(WEBP_TAG)

    private companion object {
        const val TEMP_EXTENSION = "tmp"
        const val DEFAULT_EXTENSION = "bin"
        const val MAGIC_LENGTH = 12

        /** Longest edge kept on disk; notification artwork is requested at 800 px. */
        const val MAX_IMAGE_EDGE = 800

        /** Images at or below this size (and the max edge) keep their original bytes. */
        const val KEEP_ORIGINAL_BYTES = 120L * 1024

        const val PNG_QUALITY = 100
        const val JPEG_QUALITY = 85
        const val WEBP_QUALITY = 80

        /** Extensions this class can produce, preferred formats first. */
        val STORED_EXTENSIONS = listOf("webp", "jpg", "png", "gif", "bmp", "heic", DEFAULT_EXTENSION)

        val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val GIF_MAGIC = byteArrayOf(0x47, 0x49, 0x46)
        val BMP_MAGIC = byteArrayOf(0x42, 0x4D)
        val WEBP_RIFF_MAGIC = byteArrayOf(0x52, 0x49, 0x46, 0x46)
        val WEBP_TAG = byteArrayOf(0x57, 0x45, 0x42, 0x50)
    }
}

/**
 * Content-addressed names for the image store.
 *
 * A name derived from the image URL (or the bytes themselves) makes the same asset map to the same
 * file, so a banner shared by ten feed items — or the same article refreshed every hour — is stored
 * once instead of once per occurrence.
 */
internal object ImageFileNames {
    private const val PREFIX = "img_"
    private const val HASH_LENGTH = 32

    fun forUrl(url: String): String = PREFIX + sha256Hex(url.toByteArray(Charsets.UTF_8)).take(HASH_LENGTH)

    fun forContent(bytes: ByteArray): String = PREFIX + sha256Hex(bytes).take(HASH_LENGTH)

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> byte.toInt().and(0xFF).toString(16).padStart(2, '0') }
    }
}
