/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
package net.jami.ui.utils

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.memory.MemoryCache
import coil3.request.crossfade

/**
 * The one [ImageLoader] the app shares, and the reason Coil is here at all: **a bound with
 * eviction**.
 *
 * Decoding pictures at preview size rather than full size (`32315804`) stopped the low-memory
 * killer reaping the app, but it only reduced the cost *per* picture. Nothing bounded the
 * *number* of them: each bitmap was held by its own `remember(path)` for as long as the item
 * stayed composed, so Graphics memory climbed to 161 MB on a 17-image conversation and stayed
 * there through a critical trim-memory. Cost per image times an unbounded count is still
 * unbounded.
 *
 * One loader for the whole app means one cache, so the same picture opened in the chat, the
 * gallery and the Files tab is decoded once and shared — and, more importantly, the least
 * recently used entries are dropped when the bound is reached instead of accumulating.
 *
 * [MEMORY_CACHE_FRACTION] is deliberately below Coil's 0.25 default. This app is not a gallery:
 * it runs a daemon, holds conversations and must survive a video call, and on Android the whole
 * process shares one heap limit. Giving a quarter of it to pictures is how the original failure
 * felt from the user's side.
 *
 * Disk caching is left off. Every image here is already a local file the daemon downloaded, so a
 * disk cache would be a second copy of bytes we already have.
 */
private const val MEMORY_CACHE_FRACTION = 0.15

fun newJamiImageLoader(context: PlatformContext): ImageLoader =
    ImageLoader.Builder(context)
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(context, MEMORY_CACHE_FRACTION)
                .build()
        }
        // Local files, so a disk cache would duplicate what the daemon already stored.
        .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
        .crossfade(true)
        .build()
