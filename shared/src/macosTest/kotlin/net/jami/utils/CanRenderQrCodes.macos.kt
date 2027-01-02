package net.jami.utils

import platform.Metal.MTLCreateSystemDefaultDevice

actual fun canRenderQrCodes(): Boolean = (MTLCreateSystemDefaultDevice() != null).also {
    if (!it) println("SKIPPED: no GPU in this process, so the QR drawing tests check nothing")
}
