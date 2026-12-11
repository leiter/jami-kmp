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

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import net.jami.utils.Log
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCapturePhoto
import platform.AVFoundation.AVCapturePhotoCaptureDelegateProtocol
import platform.AVFoundation.AVCapturePhotoOutput
import platform.AVFoundation.AVCapturePhotoSettings
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionPresetPhoto
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeJPEG
import platform.AVFoundation.fileDataRepresentation
import platform.AppKit.NSBackingStoreBuffered
import platform.AppKit.NSButton
import platform.AppKit.NSView
import platform.AppKit.NSWindow
import platform.AppKit.NSWindowDelegateProtocol
import platform.AppKit.NSWindowStyleMaskClosable
import platform.AppKit.NSWindowStyleMaskTitled
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSMakeRect
import platform.Foundation.NSNotification
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.writeToFile
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue

/**
 * A small window with the camera's live picture and Take photo / Cancel — macOS has no system
 * camera screen like iOS's UIImagePickerController. [onDone] gets the JPEG's path, or null when
 * cancelled or closed, exactly once, on the main thread.
 *
 * AVFoundation directly, not the daemon: the daemon's camera belongs to calls (M7), and a photo
 * needs neither a call nor the video pipeline.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class CameraCaptureWindow(
    private val takeLabel: String,
    private val cancelLabel: String,
    private val onDone: (String?) -> Unit,
) {
    private val session = AVCaptureSession()
    private val output = AVCapturePhotoOutput()
    private var window: NSWindow? = null
    private var finished = false

    // Strong references: NSButton.target and NSWindow.delegate are weak, and the photo delegate
    // must outlive the capture call.
    private val takeTarget = ActionTarget { takePhoto() }
    private val cancelTarget = ActionTarget { finish(null) }
    private val windowDelegate = WindowCloseDelegate { finish(null) }
    private val photoDelegate = PhotoDelegate { data -> savePhoto(data) }

    /** False when there is no camera to use; nothing is shown then. */
    fun open(): Boolean {
        val device = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) ?: run {
            Log.w(TAG, "No camera")
            return false
        }
        val input = AVCaptureDeviceInput.deviceInputWithDevice(device, null) as? AVCaptureDeviceInput ?: run {
            Log.w(TAG, "Camera input unavailable (permission?)")
            return false
        }
        session.beginConfiguration()
        session.sessionPreset = AVCaptureSessionPresetPhoto
        if (!session.canAddInput(input) || !session.canAddOutput(output)) {
            session.commitConfiguration()
            return false
        }
        session.addInput(input)
        session.addOutput(output)
        session.commitConfiguration()

        val width = 640.0
        val previewHeight = 480.0
        val barHeight = 56.0
        val win = NSWindow(
            contentRect = NSMakeRect(0.0, 0.0, width, previewHeight + barHeight),
            styleMask = NSWindowStyleMaskTitled or NSWindowStyleMaskClosable,
            backing = NSBackingStoreBuffered,
            defer = false,
        )
        win.title = takeLabel
        win.releasedWhenClosed = false
        win.delegate = windowDelegate

        val content = NSView(frame = NSMakeRect(0.0, 0.0, width, previewHeight + barHeight))
        val preview = NSView(frame = NSMakeRect(0.0, barHeight, width, previewHeight))
        preview.wantsLayer = true
        val previewLayer = AVCaptureVideoPreviewLayer(session = session)
        previewLayer.videoGravity = AVLayerVideoGravityResizeAspect
        previewLayer.frame = preview.bounds
        preview.layer?.addSublayer(previewLayer)
        content.addSubview(preview)

        val take = NSButton.buttonWithTitle(takeLabel, takeTarget, NSSelectorFromString("fire"))
        take.keyEquivalent = "\r" // Return takes the photo
        take.sizeToFit()
        val cancel = NSButton.buttonWithTitle(cancelLabel, cancelTarget, NSSelectorFromString("fire"))
        cancel.keyEquivalent = "\u001b" // Escape cancels
        cancel.sizeToFit()
        val takeWidth = take.frame.useWidth()
        val cancelWidth = cancel.frame.useWidth()
        take.setFrameOrigin(platform.Foundation.NSMakePoint(width - takeWidth - 16.0, 14.0))
        cancel.setFrameOrigin(platform.Foundation.NSMakePoint(width - takeWidth - cancelWidth - 24.0, 14.0))
        content.addSubview(take)
        content.addSubview(cancel)

        win.contentView = content
        win.center()
        win.makeKeyAndOrderFront(null)
        window = win

        // startRunning blocks until the camera is up; not on the main thread.
        dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0u)) {
            session.startRunning()
        }
        return true
    }

    private fun takePhoto() {
        if (finished) return
        val settings = AVCapturePhotoSettings.photoSettingsWithFormat(
            mapOf<Any?, Any?>(AVVideoCodecKey to AVVideoCodecTypeJPEG)
        )
        output.capturePhotoWithSettings(settings, photoDelegate)
    }

    private fun savePhoto(data: platform.Foundation.NSData?) {
        dispatch_async(dispatch_get_main_queue()) {
            if (data == null) {
                Log.e(TAG, "Capture produced no data")
                finish(null)
                return@dispatch_async
            }
            val stamp = NSDateFormatter().apply { dateFormat = "yyyyMMdd_HHmmss_SSS" }.stringFromDate(NSDate())
            val dir = NSTemporaryDirectory() + "jami_photo_$stamp"
            NSFileManager.defaultManager.createDirectoryAtPath(dir, true, null, null)
            val path = "$dir/photo_${stamp.substring(0, 15)}.jpg"
            finish(if (data.writeToFile(path, atomically = true)) path else null)
        }
    }

    /** Idempotent: Cancel, the close button and the effect's dispose may all arrive. */
    fun finish(path: String?) {
        if (finished) return
        finished = true
        window?.delegate = null
        window?.orderOut(null)
        window?.close()
        window = null
        dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0u)) {
            session.stopRunning()
        }
        onDone(path)
    }

    private class ActionTarget(private val block: () -> Unit) : NSObject() {
        @ObjCAction
        fun fire() = block()
    }

    private class WindowCloseDelegate(private val onClose: () -> Unit) : NSObject(), NSWindowDelegateProtocol {
        override fun windowWillClose(notification: NSNotification) = onClose()
    }

    private class PhotoDelegate(
        private val onPhoto: (platform.Foundation.NSData?) -> Unit,
    ) : NSObject(), AVCapturePhotoCaptureDelegateProtocol {
        @ObjCSignatureOverride
        override fun captureOutput(output: AVCapturePhotoOutput, didFinishProcessingPhoto: AVCapturePhoto, error: NSError?) {
            if (error != null) Log.e(TAG, "Capture failed: ${error.localizedDescription}")
            onPhoto(if (error == null) didFinishProcessingPhoto.fileDataRepresentation() else null)
        }
    }

    private companion object {
        const val TAG = "CameraCaptureWindow"
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun kotlinx.cinterop.CValue<platform.Foundation.NSRect>.useWidth(): Double =
    this.useContents { size.width }
