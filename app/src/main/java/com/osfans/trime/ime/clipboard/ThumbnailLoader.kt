/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Executors

/**
 * Decodes downsampled thumbnails off the UI thread with an in-memory cache,
 * instead of ImageView.setImageURI which decodes the full bitmap inline.
 */
object ThumbnailLoader {
    private val cache = LruCache<String, Bitmap>(64)
    private val executor = Executors.newFixedThreadPool(2)

    fun load(
        view: ImageView,
        uri: Uri,
        targetPx: Int = 256,
    ) {
        val key = "$uri@$targetPx"
        view.tag = key
        cache.get(key)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageBitmap(null)
        val resolver = view.context.contentResolver
        executor.execute {
            val bitmap = decodeSampled(resolver, uri, targetPx) ?: return@execute
            cache.put(key, bitmap)
            view.post {
                if (view.tag == key) view.setImageBitmap(bitmap)
            }
        }
    }

    private fun decodeSampled(
        resolver: android.content.ContentResolver,
        uri: Uri,
        targetPx: Int,
    ): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx &&
            bounds.outHeight / (sample * 2) >= targetPx
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
    } catch (e: Exception) {
        null
    }
}
