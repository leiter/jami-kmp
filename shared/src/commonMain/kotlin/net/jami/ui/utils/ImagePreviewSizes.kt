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
 * Preview cap, in pixels on the longest edge, for the one screen that still decodes by hand.
 *
 * The chat bubbles and the two grids went to Coil, which sizes each decode from the layout
 * constraints and keeps the results in one bounded, evicting cache — so they need no constant.
 * The viewer is different: it shows a single picture and zooms it to 8x, so it cannot take its
 * size from the layout, and being one picture at a time it was never the thing that accumulated.
 * It keeps a generous explicit cap.
 *
 * For scale: a 4032x3024 photo is ~48 MB decoded whole and ~12 MB at 2048.
 */
const val VIEWER_PREVIEW_PX = 2048
