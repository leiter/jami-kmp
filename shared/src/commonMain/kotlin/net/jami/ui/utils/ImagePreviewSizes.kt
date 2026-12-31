/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */
// These live apart from ImageUtils.kt on purpose. That file holds only `expect` declarations,
// which generate no JVM facade class; adding a concrete top-level declaration to it makes it
// generate `ImageUtilsKt`, which then collides with the `ImageUtilsKt` from each platform's
// actual file of the same name ("Duplicate JVM class name").
package net.jami.ui.utils

/**
 * Preview caps, in pixels on the longest edge. Each is set from how large the thing is actually
 * drawn, with headroom for a high-density screen; decoding past that buys no visible detail and
 * costs 4 bytes a pixel.
 *
 * For scale: a 4032x3024 photo is ~48 MB decoded whole, ~3 MB at 1024, and ~190 KB at 256.
 */
/** Chat bubble: a few hundred dp wide, several alive at once in the list. */
const val CHAT_IMAGE_PREVIEW_PX = 1024

/** Media gallery tile: a small square in a grid, many on screen together. */
const val GALLERY_TILE_PREVIEW_PX = 512

/** Files tab tile: same grid, same reasoning. */
const val FILE_TILE_PREVIEW_PX = 512

/**
 * Full-screen viewer: one picture at a time and it zooms, so the cap is generous. 2048 still
 * exceeds any current phone's long edge, so a fully zoomed-out picture is never soft.
 */
const val VIEWER_PREVIEW_PX = 2048
