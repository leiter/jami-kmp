/*
 *  Copyright (C) 2004-2025 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package net.jami.ui.platform

import androidx.compose.runtime.Composable

/**
 * Speech-to-text for the chat input (doc/plan_tv.md, A3): on a TV, speaking into the remote is
 * the realistic way to write a message. Returns a function that starts recognition and hands
 * the recognised text to [onResult], or null where the platform has no recogniser, so the
 * caller shows no button. [prompt] is shown by the recogniser while it listens.
 */
@Composable
expect fun rememberSpeechToText(prompt: String, onResult: (String) -> Unit): (() -> Unit)?
