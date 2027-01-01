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
package net.jami.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Whether this test process can draw a QR code. False only on Apple without a GPU: Core Image draws
 * nothing there, and `:shared:iosSimulatorArm64Test` runs in a standalone simulator that has none.
 * To run the drawing tests on iOS, spawn the same binary in a booted simulator:
 * `xcrun simctl spawn booted shared/build/bin/iosSimulatorArm64/debugTest/test.kexe --ktest_filter='*QRCode*'`
 */
expect fun canRenderQrCodes(): Boolean

class QRCodeUtilsTest {

    @Test
    fun testDefaultSize() {
        assertEquals(256, QRCodeUtils.DEFAULT_SIZE)
    }

    @Test
    fun testQRCodeDataEquality() {
        val data1 = QRCodeData(intArrayOf(1, 2, 3, 4), 2, 2)
        val data2 = QRCodeData(intArrayOf(1, 2, 3, 4), 2, 2)
        val data3 = QRCodeData(intArrayOf(5, 6, 7, 8), 2, 2)

        assertEquals(data1, data2)
        assertEquals(data1.hashCode(), data2.hashCode())
        assertFalse(data1 == data3)
    }

    @Test
    fun testQRCodeDataDimensions() {
        val data = QRCodeData(intArrayOf(0, 0, 0, 0, 0, 0), 3, 2)
        assertEquals(3, data.width)
        assertEquals(2, data.height)
        assertEquals(6, data.data.size)
    }

    @Test
    fun testQRCodeColors() {
        assertEquals(0xFF000000.toInt(), QRCodeColors.BLACK)
        assertEquals(0xFFFFFFFF.toInt(), QRCodeColors.WHITE)
        assertEquals(0x00000000, QRCodeColors.TRANSPARENT)
    }

    @Test
    fun emptyInputHasNoCode() {
        assertNull(QRCodeUtils.encodeStringAsQRCodeData(""))
    }

    /**
     * Every platform has a real generator, so null is a failure wherever one can draw. This used to accept null, which
     * let iOS ship without ever drawing a QR code: the screens show a spinner until one arrives.
     */
    @Test
    fun encodesAJamiIdAndADeviceLinkToken() {
        if (!canRenderQrCodes()) return
        for (input in listOf(JAMI_ID, "jami-auth://$JAMI_ID/123456")) {
            val code = assertNotNull(QRCodeUtils.encodeStringAsQRCodeData(input), "no code for $input")
            assertEquals(256, code.width)
            assertEquals(256, code.height)
            assertEquals(256 * 256, code.data.size)
            assertTrue(
                code.data.all { it == QRCodeColors.BLACK || it == QRCodeColors.WHITE },
                "only the two requested colours may appear",
            )
            // A code is roughly half dark; a blank or solid image is not one.
            val dark = code.data.count { it == QRCodeColors.BLACK }.toDouble() / code.data.size
            assertTrue(dark in 0.3..0.7, "dark share was $dark for $input")
        }
    }

    @Test
    fun differentInputsGiveDifferentCodes() {
        if (!canRenderQrCodes()) return
        assertNotEquals(
            QRCodeUtils.encodeStringAsQRCodeData(JAMI_ID),
            QRCodeUtils.encodeStringAsQRCodeData(JAMI_ID.reversed()),
        )
    }

    @Test
    fun honoursColoursAndSize() {
        if (!canRenderQrCodes()) return
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val code = assertNotNull(
            QRCodeUtils.encodeStringAsQRCodeData(
                "jami:abc123", foregroundColor = red, backgroundColor = blue, size = 128,
            )
        )
        assertEquals(128, code.width)
        assertEquals(128, code.height)
        assertEquals(setOf(red, blue), code.data.toSet())
        assertEquals(blue, code.data[0], "the corner is the quiet zone, so background")
    }

    private companion object {
        const val JAMI_ID = "a1b2c3d4e5f60718293a4b5c6d7e8f9001122334"
    }
}
