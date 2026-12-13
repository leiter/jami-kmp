//
//  JamiBridgeWrapper.mm
//  GetTogether
//
//  Real libjami integration - replaces mock implementation
//  Bridges Objective-C to libjami C++ API
//

#import "JamiBridgeWrapper.h"
#import <TargetConditionals.h>

// Platform-specific imports
#if TARGET_OS_IPHONE
#import <UIKit/UIKit.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#import <objc/runtime.h>
#else
#import <AppKit/AppKit.h>
#endif

// C++ Standard Library
#include <string>
#include <vector>
#include <map>
#include <functional>
#include <filesystem>

// =============================================================================
// Inline File Logger - writes to Documents folder for crash-safe debugging
// =============================================================================

static NSFileHandle *g_logFileHandle = nil;
static NSDateFormatter *g_logDateFormatter = nil;
static dispatch_queue_t g_logQueue = nil;
/// Bytes written to the current log file (log queue only); see kMaxLogFileBytes.
static unsigned long long g_logBytesWritten = 0;
/// The file currently written to; kept by clearLogs while the older ones are deleted.
static NSString *g_logFilePath = nil;
static NSString *g_logDocumentsPath = nil;
/// Name of this launch's files and the number of the current one, for rotation.
static NSString *g_logLaunchStamp = nil;
static NSUInteger g_logPart = 0;
/// A rolling log: when the current file reaches kMaxLogFileBytes a new one is started and only
/// the newest kLogFilesKept are kept, so the log holds the latest ~20 MB across launches.
/// (It used to be one file per launch emptied at 20 MB, which threw away everything before the
/// limit, with five such files on disk — up to 100 MB.)
static const NSUInteger kLogFilesKept = 5;
static const unsigned long long kMaxLogFileBytes = 4ull * 1024 * 1024;

/// The native log files in `documentsPath`, oldest first. Names sort chronologically:
/// gettogether_native_<yyyy-MM-dd_HH-mm-ss>[_<part>].log.
static NSMutableArray<NSString *> *nativeLogFiles(NSString *documentsPath) {
    NSMutableArray<NSString *> *logs = [NSMutableArray array];
    for (NSString *file in [[NSFileManager defaultManager] contentsOfDirectoryAtPath:documentsPath error:nil]) {
        if ([file hasPrefix:@"gettogether_native_"] && [file hasSuffix:@".log"]) [logs addObject:file];
    }
    [logs sortUsingSelector:@selector(compare:)];
    return logs;
}

/// Deletes all but the newest kLogFilesKept native log files in `documentsPath`.
static void pruneOldLogFiles(NSString *documentsPath) {
    NSMutableArray<NSString *> *logs = nativeLogFiles(documentsPath);
    while (logs.count > kLogFilesKept) {
        [[NSFileManager defaultManager] removeItemAtPath:[documentsPath stringByAppendingPathComponent:logs.firstObject] error:nil];
        [logs removeObjectAtIndex:0];
    }
}

/// Starts the next file of this launch and makes it the current one.
static void openNextLogFile() {
    NSString *name = g_logPart == 0
        ? [NSString stringWithFormat:@"gettogether_native_%@.log", g_logLaunchStamp]
        : [NSString stringWithFormat:@"gettogether_native_%@_%03lu.log", g_logLaunchStamp, (unsigned long)g_logPart];
    g_logPart++;
    NSString *path = [g_logDocumentsPath stringByAppendingPathComponent:name];
    [[NSFileManager defaultManager] createFileAtPath:path contents:nil attributes:nil];
    [g_logFileHandle closeFile];
    g_logFileHandle = [NSFileHandle fileHandleForWritingAtPath:path];
    g_logFilePath = path;
    g_logBytesWritten = 0;
    pruneOldLogFiles(g_logDocumentsPath);
}

/// Appends on the log queue; rolls over to a new file at the size limit.
static void appendToLogFile(NSData *data) {
    if (g_logBytesWritten > 0 && g_logBytesWritten + data.length > kMaxLogFileBytes) {
        openNextLogFile();
    }
    [g_logFileHandle writeData:data];
    g_logBytesWritten += data.length;
}

static void initFileLogger() {
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        NSArray *paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES);
        NSString *documentsPath = paths.firstObject;
        if (!documentsPath) {
            NSLog(@"[FileLogger] ERROR: Could not find Documents directory");
            return;
        }

        NSDateFormatter *timestampFormatter = [[NSDateFormatter alloc] init];
        timestampFormatter.dateFormat = @"yyyy-MM-dd_HH-mm-ss";
        NSString *timestamp = [timestampFormatter stringFromDate:[NSDate date]];

        g_logDocumentsPath = documentsPath;
        g_logLaunchStamp = timestamp;
        openNextLogFile();
        NSString *logFilePath = g_logFilePath;

        g_logDateFormatter = [[NSDateFormatter alloc] init];
        g_logDateFormatter.dateFormat = @"HH:mm:ss.SSS";

        g_logQueue = dispatch_queue_create("com.gettogether.filelogger", DISPATCH_QUEUE_SERIAL);

        // Write header
        NSString *header = [NSString stringWithFormat:
            @"=====================================\n"
            @"GetTogether iOS Native Debug Log\n"
            @"Started: %@\n"
            @"=====================================\n\n",
            [NSDate date]];
        NSData *data = [header dataUsingEncoding:NSUTF8StringEncoding];
        [g_logFileHandle writeData:data];
        g_logBytesWritten += data.length;
        [g_logFileHandle synchronizeFile];

        NSLog(@"[FileLogger] Initialized at %@", logFilePath);
    });
}

static void fileLog(const char* level, const char* tag, NSString *message) {
    initFileLogger();

    // Also log to NSLog
    NSLog(@"%s/%s: %@", level, tag, message);

    if (!g_logFileHandle) return;

    dispatch_async(g_logQueue, ^{
        NSString *timestamp = [g_logDateFormatter stringFromDate:[NSDate date]];
        NSString *line = [NSString stringWithFormat:@"[%@] %s/%s: %@\n", timestamp, level, tag, message];
        NSData *data = [line dataUsingEncoding:NSUTF8StringEncoding];
        appendToLogFile(data);
        [g_logFileHandle synchronizeFile];
    });
}

/// One line of the daemon's own log (libjami's monitor stream) into the same file, so the
/// in-app debug log carries it as Android's logcat capture does. Unlike fileLog: no NSLog (the
/// daemon already logs to the console) and no fsync per line — the daemon can log hundreds of
/// lines a second during a call. The line already carries the daemon's own timestamp.
static void fileLogDaemonLine(const std::string& message) {
    initFileLogger();
    if (!g_logFileHandle) return;
    std::string line = message;
    if (line.empty() || line.back() != '\n') line.push_back('\n');
    NSData *data = [NSData dataWithBytes:line.data() length:line.size()];
    dispatch_async(g_logQueue, ^{ appendToLogFile(data); });
}

// Convenience macros for file logging
#define FILE_LOG_I(tag, ...) do { \
    NSString *msg = [NSString stringWithFormat:__VA_ARGS__]; \
    fileLog("I", tag, msg); \
} while(0)

#define FILE_LOG_D(tag, ...) do { \
    NSString *msg = [NSString stringWithFormat:__VA_ARGS__]; \
    fileLog("D", tag, msg); \
} while(0)

#define FILE_LOG_W(tag, ...) do { \
    NSString *msg = [NSString stringWithFormat:__VA_ARGS__]; \
    fileLog("W", tag, msg); \
} while(0)

#define FILE_LOG_E(tag, ...) do { \
    NSString *msg = [NSString stringWithFormat:__VA_ARGS__]; \
    fileLog("E", tag, msg); \
} while(0)

// libjami C++ headers
#include "jami.h"
#include "configurationmanager_interface.h"
#include "callmanager_interface.h"
#include "conversation_interface.h"
#include "presencemanager_interface.h"
#include "datatransfer_interface.h"
#include "videomanager_interface.h"
#include "account_const.h"
#include "plugin_manager_interface.h"

using namespace libjami;

// =============================================================================
// Type Conversion Helpers
// =============================================================================

// C++ string -> NSString
static inline NSString* toNSString(const std::string& str) {
    return [NSString stringWithUTF8String:str.c_str()];
}

// NSString -> C++ string
static inline std::string toCppString(NSString* str) {
    return str ? std::string([str UTF8String]) : "";
}

// std::map<string,string> -> NSDictionary
static NSDictionary<NSString*, NSString*>* toNSDictionary(const std::map<std::string, std::string>& map) {
    NSMutableDictionary *dict = [NSMutableDictionary dictionaryWithCapacity:map.size()];
    for (const auto& pair : map) {
        dict[toNSString(pair.first)] = toNSString(pair.second);
    }
    return [dict copy];
}

// NSDictionary -> std::map<string,string>
static std::map<std::string, std::string> toCppMap(NSDictionary<NSString*, NSString*>* dict) {
    std::map<std::string, std::string> map;
    for (NSString* key in dict) {
        map[toCppString(key)] = toCppString(dict[key]);
    }
    return map;
}

// std::vector<string> -> NSArray
static NSArray<NSDictionary<NSString*, NSString*>*>* toNSArrayOfDictionaries(
        const std::vector<std::map<std::string, std::string>>& vec) {
    NSMutableArray *array = [NSMutableArray arrayWithCapacity:vec.size()];
    for (const auto& map : vec) {
        [array addObject:toNSDictionary(map)];
    }
    return array;
}

static NSArray<NSString*>* toNSArray(const std::vector<std::string>& vec) {
    NSMutableArray *arr = [NSMutableArray arrayWithCapacity:vec.size()];
    for (const auto& str : vec) {
        [arr addObject:toNSString(str)];
    }
    return [arr copy];
}

// NSArray -> std::vector<string>
static std::vector<std::string> toCppVector(NSArray<NSString*>* arr) {
    std::vector<std::string> vec;
    vec.reserve(arr.count);
    for (NSString* str in arr) {
        vec.push_back(toCppString(str));
    }
    return vec;
}

// std::map<string,int32_t> -> NSDictionary<NSString*, NSNumber*>
static NSDictionary<NSString*, NSNumber*>* toNSNumberDictionary(const std::map<std::string, int32_t>& map) {
    NSMutableDictionary *dict = [NSMutableDictionary dictionaryWithCapacity:map.size()];
    for (const auto& pair : map) {
        dict[toNSString(pair.first)] = @(pair.second);
    }
    return [dict copy];
}

// Convert libjami::SwarmMessage to JBSwarmMessage
static JBSwarmMessage* toJBSwarmMessage(const SwarmMessage& msg) {
    JBSwarmMessage *jbMsg = [[JBSwarmMessage alloc] init];
    jbMsg.messageId = toNSString(msg.id);
    jbMsg.type = toNSString(msg.type);
    jbMsg.linearizedParent = toNSString(msg.linearizedParent);
    jbMsg.author = toNSString(msg.body.count("author") ? msg.body.at("author") : "");
    jbMsg.body = toNSDictionary(msg.body);
    jbMsg.editions = toNSArrayOfDictionaries(msg.editions);
    jbMsg.status = toNSNumberDictionary(msg.status);
    jbMsg.timestamp = 0; // Will be set from body if available
    jbMsg.replyTo = nil;

    // Extract timestamp from body if present
    if (msg.body.count("timestamp")) {
        jbMsg.timestamp = std::stoll(msg.body.at("timestamp"));
    }

    // Extract replyTo from body if present
    if (msg.body.count("reply-to")) {
        jbMsg.replyTo = toNSString(msg.body.at("reply-to"));
    }

    // Convert reactions
    NSMutableArray *reactions = [NSMutableArray arrayWithCapacity:msg.reactions.size()];
    for (const auto& reaction : msg.reactions) {
        [reactions addObject:toNSDictionary(reaction)];
    }
    jbMsg.reactions = [reactions copy];

    return jbMsg;
}

// Convert registration state string to enum
static JBRegistrationState toRegistrationState(const std::string& state) {
    if (state == Account::States::REGISTERED || state == Account::States::READY) {
        return JBRegistrationStateRegistered;
    } else if (state == Account::States::TRYING) {
        return JBRegistrationStateTrying;
    } else if (state == Account::States::UNREGISTERED) {
        return JBRegistrationStateUnregistered;
    } else if (state == Account::States::ERROR_AUTH) {
        return JBRegistrationStateErrorAuth;
    } else if (state == Account::States::ERROR_NETWORK) {
        return JBRegistrationStateErrorNetwork;
    } else if (state == Account::States::ERROR_HOST) {
        return JBRegistrationStateErrorHost;
    } else if (state == Account::States::ERROR_SERVICE_UNAVAILABLE) {
        return JBRegistrationStateErrorServiceUnavailable;
    } else if (state == Account::States::ERROR_NEED_MIGRATION) {
        return JBRegistrationStateErrorNeedMigration;
    } else if (state == Account::States::INITIALIZING) {
        return JBRegistrationStateInitializing;
    } else if (state.find("ERROR") != std::string::npos) {
        return JBRegistrationStateErrorGeneric;
    }
    return JBRegistrationStateUnregistered;
}

// Convert call state string to enum
static JBCallState toCallState(const std::string& state) {
    if (state == "INCOMING") {
        return JBCallStateIncoming;
    } else if (state == "CONNECTING") {
        return JBCallStateConnecting;
    } else if (state == "RINGING") {
        return JBCallStateRinging;
    } else if (state == "CURRENT") {
        return JBCallStateCurrent;
    } else if (state == "HUNGUP") {
        return JBCallStateHungup;
    } else if (state == "BUSY") {
        return JBCallStateBusy;
    } else if (state == "FAILURE") {
        return JBCallStateFailure;
    } else if (state == "HOLD") {
        return JBCallStateHold;
    } else if (state == "UNHOLD") {
        return JBCallStateUnhold;
    } else if (state == "OVER") {
        return JBCallStateOver;
    }
    return JBCallStateInactive;
}

// =============================================================================
// Video frames (iOS only)
//
// Ported from jami-client-ios Ring/Ring/Bridging/VideoUtils.mm (MediaUtils) and
// VideoAdapter.mm (Renderer, writeOutgoingFrame). See doc/ios-video-pipeline.md.
//
// Outgoing: a captured CVImageBuffer is described to the daemon in place
// (getNewFrame -> point the AVFrame at the buffer's planes -> publishFrame);
// the daemon copies while encoding. Incoming: the daemon pushes each decoded
// frame into a SinkTarget on its own thread; it is wrapped in a CMSampleBuffer
// and enqueued on the AVSampleBufferDisplayLayer attached for that sink.
// =============================================================================

#if TARGET_OS_IOS || TARGET_OS_OSX
// FFmpeg's `enum AVMediaType` collides with AVFoundation's `AVMediaType` typedef
// (imported through JamiBridgeWrapper.h). Nothing here uses FFmpeg's, so it is
// renamed for the duration of the include; an enum's ABI does not depend on its name.
#define AVMediaType FFmpegAVMediaType
extern "C" {
#include <libavutil/frame.h>
#include <libavutil/display.h>
#include <libavutil/pixfmt.h>
}
#undef AVMediaType
#import <CoreMedia/CoreMedia.h>
#if TARGET_OS_OSX
#import <VideoToolbox/VideoToolbox.h>
#endif
#include <atomic>
#include <memory>
#include <mutex>

namespace jbvideo {

/// Key under which a display layer remembers the rotation of the last frame
/// rendered into it, read by +[JamiBridgeWrapper layoutDisplayLayer:].
static NSString* const kRotationKey = @"jbRotationDegrees";

static int avFormatFromApple(OSType format) {
    switch (format) {
        case kCVPixelFormatType_420YpCbCr8Planar: return AV_PIX_FMT_YUV420P;
        case kCVPixelFormatType_422YpCbCr8_yuvs: return AV_PIX_FMT_YUYV422;
        case kCVPixelFormatType_422YpCbCr8: return AV_PIX_FMT_UYVY422;
        case kCVPixelFormatType_32BGRA: return AV_PIX_FMT_BGR0;
        case kCVPixelFormatType_24RGB: return AV_PIX_FMT_RGB24;
        case kCVPixelFormatType_24BGR: return AV_PIX_FMT_BGR24;
        case kCVPixelFormatType_32ARGB: return AV_PIX_FMT_0RGB;
        case kCVPixelFormatType_32ABGR: return AV_PIX_FMT_0BGR;
        case kCVPixelFormatType_32RGBA: return AV_PIX_FMT_RGB0;
        case kCVPixelFormatType_48RGB: return AV_PIX_FMT_BGR48BE;
        case kCVPixelFormatType_444YpCbCr8: return AV_PIX_FMT_YUV444P;
        case kCVPixelFormatType_4444AYpCbCr16: return AV_PIX_FMT_YUVA444P16LE;
        case kCVPixelFormatType_4444YpCbCrA8R: return AV_PIX_FMT_YUVA444P;
        case kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange:
        case kCVPixelFormatType_420YpCbCr8BiPlanarFullRange:
        default: return AV_PIX_FMT_NV12;
    }
}

/// MediaUtils configureFrame:fromImageBuffer:angle:, unchanged in behaviour.
static void configureFrame(AVFrame* frame, CVImageBufferRef image, int angle) {
    CVPixelBufferLockBaseAddress(image, 0);
    frame->width = static_cast<int>(CVPixelBufferGetWidth(image));
    frame->height = static_cast<int>(CVPixelBufferGetHeight(image));
    frame->format = avFormatFromApple(CVPixelBufferGetPixelFormatType(image));
    if (CVPixelBufferIsPlanar(image)) {
        int planes = static_cast<int>(CVPixelBufferGetPlaneCount(image));
        for (int i = 0; i < planes; i++) {
            frame->data[i] = (uint8_t*)CVPixelBufferGetBaseAddressOfPlane(image, i);
            frame->linesize[i] = static_cast<int>(CVPixelBufferGetBytesPerRowOfPlane(image, i));
        }
    } else {
        frame->data[0] = (uint8_t*)CVPixelBufferGetBaseAddress(image);
        frame->linesize[0] = static_cast<int>(CVPixelBufferGetBytesPerRow(image));
    }
    CVPixelBufferUnlockBaseAddress(image, 0);
    if (angle == 0) return;
    AVBufferRef* matrix = av_buffer_alloc(sizeof(int32_t) * 9);
    if (!matrix) return;
    av_display_rotation_set(reinterpret_cast<int32_t*>(matrix->data), angle);
    av_frame_new_side_data_from_buf(frame, AV_FRAME_DATA_DISPLAYMATRIX, matrix);
}

static void copyLineByLine(const uint8_t* src, uint8_t* dest, size_t srcLinesize,
                           size_t destLinesize, size_t height) {
    const size_t row = srcLinesize < destLinesize ? srcLinesize : destLinesize;
    for (size_t i = 0; i < height; i++) {
        memcpy(dest, src, row);
        dest += destLinesize;
        src += srcLinesize;
    }
}

/// MediaUtils converCVPixelBufferRefFromAVFrame: a software-decoded YUV420P or
/// NV12 frame copied into a new NV12 CVPixelBuffer (+1 retained, caller releases).
static CVPixelBufferRef copyPixelBufferFromAVFrame(const AVFrame* frame) {
    if (!frame || !frame->data[0]) return NULL;
    const auto format = (AVPixelFormat)frame->format;
    if (format != AV_PIX_FMT_YUV420P && format != AV_PIX_FMT_NV12) return NULL;

    NSDictionary* options = @{
        (id)kCVPixelBufferBytesPerRowAlignmentKey: @(frame->linesize[0]),
        (id)kCVPixelBufferIOSurfacePropertiesKey: @{},
    };
    CVPixelBufferRef pixelBuffer = NULL;
    if (CVPixelBufferCreate(kCFAllocatorDefault, frame->width, frame->height,
                            kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
                            (__bridge CFDictionaryRef)options, &pixelBuffer) != kCVReturnSuccess) {
        return NULL;
    }

    CVPixelBufferLockBaseAddress(pixelBuffer, 0);
    const size_t rowY = CVPixelBufferGetBytesPerRowOfPlane(pixelBuffer, 0);
    const size_t rowUV = CVPixelBufferGetBytesPerRowOfPlane(pixelBuffer, 1);
    const size_t chromaHeight = (size_t)frame->height / 2;
    auto* y = static_cast<uint8_t*>(CVPixelBufferGetBaseAddressOfPlane(pixelBuffer, 0));
    auto* uv = static_cast<uint8_t*>(CVPixelBufferGetBaseAddressOfPlane(pixelBuffer, 1));

    copyLineByLine(frame->data[0], y, frame->linesize[0], rowY, frame->height);
    if (format == AV_PIX_FMT_NV12) {
        copyLineByLine(frame->data[1], uv, frame->linesize[1], rowUV, chromaHeight);
    } else {
        // YUV420P: interleave the U and V planes row by row into the CbCr plane.
        const size_t chromaWidth = ((size_t)frame->width + 1) / 2;
        for (size_t row = 0; row < chromaHeight; row++) {
            const uint8_t* u = frame->data[1] + row * frame->linesize[1];
            const uint8_t* v = frame->data[2] + row * frame->linesize[2];
            uint8_t* out = uv + row * rowUV;
            for (size_t i = 0; i < chromaWidth; i++) {
                *out++ = u[i];
                *out++ = v[i];
            }
        }
    }
    CVPixelBufferUnlockBaseAddress(pixelBuffer, 0);
    return pixelBuffer;
}

/// MediaUtils getCVPixelBufferFromAVFrame: as a +1 retained buffer in every case
/// (hardware frames are retained, software frames are copied), plus the rotation
/// the display matrix asks for.
static CVPixelBufferRef retainedPixelBuffer(const AVFrame* frame, int* rotation) {
    *rotation = 0;
    if (auto* sideData = av_frame_get_side_data(frame, AV_FRAME_DATA_DISPLAYMATRIX)) {
        *rotation = (int)av_display_rotation_get(reinterpret_cast<const int32_t*>(sideData->data));
    }
    if (auto hardware = (CVPixelBufferRef)frame->data[3]) {
        // VideoToolbox-decoded: the AVFrame owns this buffer, so keep our own reference.
        return CVPixelBufferRetain(hardware);
    }
    return copyPixelBufferFromAVFrame(frame);
}

static CMSampleBufferRef makeSampleBuffer(CVPixelBufferRef pixelBuffer) {
    CMVideoFormatDescriptionRef description = NULL;
    if (CMVideoFormatDescriptionCreateForImageBuffer(kCFAllocatorDefault, pixelBuffer, &description) != noErr) {
        return NULL;
    }
    CMSampleTimingInfo timing = kCMTimingInfoInvalid;
    CMSampleBufferRef sampleBuffer = NULL;
    OSStatus status = CMSampleBufferCreateReadyWithImageBuffer(
        kCFAllocatorDefault, pixelBuffer, description, &timing, &sampleBuffer);
    CFRelease(description);
    if (status != noErr || !sampleBuffer) return NULL;

    CFArrayRef attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, YES);
    if (attachments && CFArrayGetCount(attachments) > 0) {
        auto dict = (CFMutableDictionaryRef)CFArrayGetValueAtIndex(attachments, 0);
        CFDictionarySetValue(dict, kCMSampleAttachmentKey_DisplayImmediately, kCFBooleanTrue);
    }
    return sampleBuffer;
}

/// Sizes a display layer to its superlayer, turned by the rotation it last rendered.
/// A quarter turn swaps width and height so the rotated video still fills the
/// container instead of overflowing it. Main thread only.
static void layoutDisplayLayer(AVSampleBufferDisplayLayer* layer) {
    CALayer* container = layer.superlayer;
    if (!container) return;
    const CGRect bounds = container.bounds;
    const int degrees = [[layer valueForKey:kRotationKey] intValue];
    const bool quarterTurn = (((degrees % 180) + 180) % 180) == 90;
    [CATransaction begin];
    [CATransaction setDisableActions:YES];
    layer.affineTransform = CGAffineTransformMakeRotation((CGFloat)degrees * M_PI / 180.0);
    layer.bounds = quarterTurn ? CGRectMake(0, 0, bounds.size.height, bounds.size.width)
                               : CGRectMake(0, 0, bounds.size.width, bounds.size.height);
    layer.position = CGPointMake(CGRectGetMidX(bounds), CGRectGetMidY(bounds));
    [CATransaction commit];
}

/// One per daemon sink. The daemon calls push() from its decoding thread.
struct Renderer : std::enable_shared_from_this<Renderer> {
    explicit Renderer(int width, int height) : width_(width), height_(height) {}

    void setLayer(AVSampleBufferDisplayLayer* layer) {
        std::lock_guard<std::mutex> lock(mutex_);
        layer_ = layer;
    }

    CGSize size() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return CGSizeMake(width_, height_);
    }

#if TARGET_OS_OSX
    ~Renderer() {
        if (latest_) CVPixelBufferRelease(latest_);
        if (transfer_) {
            VTPixelTransferSessionInvalidate(transfer_);
            CFRelease(transfer_);
        }
    }

    /// The newest frame as 32BGRA (+1 retained), if one arrived after `sequence`.
    /// macOS has no interop view to host a display layer, so Compose pulls frames
    /// instead and draws them itself (doc/plan_macos.md, M7).
    CVPixelBufferRef copyLatest(int64_t sequence, int64_t* outSequence, int* outRotation) {
        std::lock_guard<std::mutex> lock(mutex_);
        *outSequence = sequence_;
        *outRotation = latestRotation_;
        if (!latest_ || sequence_ <= sequence) return NULL;
        return CVPixelBufferRetain(latest_);
    }
#endif

    void push(FrameBuffer frame) {
        @autoreleasepool {
            AVSampleBufferDisplayLayer* layer;
            {
                std::lock_guard<std::mutex> lock(mutex_);
                layer = layer_;
            }
#if TARGET_OS_OSX
            if (!frame) return;
#else
            if (!layer || !frame) return;
#endif

            int rotation = 0;
            CVPixelBufferRef pixelBuffer = retainedPixelBuffer(frame.get(), &rotation);
            if (!pixelBuffer) return;
            {
                std::lock_guard<std::mutex> lock(mutex_);
                width_ = (int)CVPixelBufferGetWidth(pixelBuffer);
                height_ = (int)CVPixelBufferGetHeight(pixelBuffer);
            }
#if TARGET_OS_OSX
            keepLatest(pixelBuffer, rotation);
            if (!layer) {
                CVPixelBufferRelease(pixelBuffer);
                return;
            }
#endif
            CMSampleBufferRef sampleBuffer = makeSampleBuffer(pixelBuffer);
            CVPixelBufferRelease(pixelBuffer); // the sample buffer holds its own reference
            if (!sampleBuffer) return;

            // Geometry is UIKit state: change it on the main thread, and only when
            // the rotation actually changes (it does when the sender turns the phone).
            if (rotation != lastRotation_.exchange(rotation)) {
                dispatch_async(dispatch_get_main_queue(), ^{
                    [layer setValue:@(rotation) forKey:kRotationKey];
                    layoutDisplayLayer(layer);
                });
            }
            // Enqueueing from this thread is what the native client does as well.
            if (layer.status == AVQueuedSampleBufferRenderingStatusFailed) {
                // Happens after the app was in the background; the layer recovers after a flush.
                [layer flush];
            }
            [layer enqueueSampleBuffer:sampleBuffer];
            CFRelease(sampleBuffer);
        }
    }

private:
#if TARGET_OS_OSX
    /// Converts a decoded frame (NV12 from VideoToolbox or copyPixelBufferFromAVFrame)
    /// to BGRA, which Skia can wrap, and keeps it as the newest. Decoding thread.
    void keepLatest(CVPixelBufferRef source, int rotation) {
        if (!transfer_ && VTPixelTransferSessionCreate(kCFAllocatorDefault, &transfer_) != noErr) {
            transfer_ = NULL;
            return;
        }
        const size_t width = CVPixelBufferGetWidth(source);
        const size_t height = CVPixelBufferGetHeight(source);
        NSDictionary* attributes = @{ (id)kCVPixelBufferIOSurfacePropertiesKey: @{} };
        CVPixelBufferRef bgra = NULL;
        if (CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                                (__bridge CFDictionaryRef)attributes, &bgra) != kCVReturnSuccess) {
            return;
        }
        if (VTPixelTransferSessionTransferImage(transfer_, source, bgra) != noErr) {
            CVPixelBufferRelease(bgra);
            return;
        }
        std::lock_guard<std::mutex> lock(mutex_);
        if (latest_) CVPixelBufferRelease(latest_);
        latest_ = bgra;
        latestRotation_ = rotation;
        sequence_++;
    }

    VTPixelTransferSessionRef transfer_ = NULL; // decoding thread only
    CVPixelBufferRef latest_ = NULL;
    int latestRotation_ = 0;
    int64_t sequence_ = 0;
#endif
    mutable std::mutex mutex_;
    AVSampleBufferDisplayLayer* layer_ = nil;
    int width_;
    int height_;
    std::atomic_int lastRotation_ {0};
};

static std::mutex renderersMutex;
/// Held across registerSinkTarget so registering and removing a sink are serialised;
/// never taken on the frame-delivery path.
static std::mutex lifecycleMutex;
static std::map<std::string, std::shared_ptr<Renderer>> renderers;
/// Layers attached before the daemon announced their sink, applied on registration.
static std::map<std::string, AVSampleBufferDisplayLayer*> pendingLayers;

static std::shared_ptr<Renderer> findRenderer(const std::string& sinkId) {
    std::lock_guard<std::mutex> lock(renderersMutex);
    auto it = renderers.find(sinkId);
    return it == renderers.end() ? nullptr : it->second;
}

} // namespace jbvideo
#endif // TARGET_OS_IOS || TARGET_OS_OSX

// =============================================================================
// Data Class Implementations
// =============================================================================

@implementation JBContact
@end

@implementation JBTrustRequest
@end

@implementation JBConversationMember
@end

@implementation JBConversationRequest
@end

@implementation JBLookupResult
@end

@implementation JBFileTransferInfo
@end

@implementation JBSwarmMessage
@end

// =============================================================================
// JamiBridgeWrapper Implementation
// =============================================================================

#if TARGET_OS_IOS
@interface JBDocumentPickerDelegate : NSObject <UIDocumentPickerDelegate>
- (instancetype)initWithCompletion:(void (^)(NSString * _Nullable))completion;
@end

@interface JBImagePickerDelegate : NSObject <UIImagePickerControllerDelegate, UINavigationControllerDelegate>
- (instancetype)initWithCompletion:(void (^)(NSString * _Nullable))completion;
@end
#endif

@interface JamiBridgeWrapper ()

@property (nonatomic, assign) BOOL daemonRunning;
@property (nonatomic, copy) NSString *dataPath;

@end

@implementation JamiBridgeWrapper

// =============================================================================
// Singleton
// =============================================================================

+ (instancetype)shared {
    static JamiBridgeWrapper *instance = nil;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        instance = [[JamiBridgeWrapper alloc] init];
    });
    return instance;
}

- (instancetype)init {
    self = [super init];
    if (self) {
        _daemonRunning = NO;
    }
    return self;
}

// =============================================================================
// Signal Handler Registration
// =============================================================================

- (void)registerSignalHandlers {
    std::map<std::string, std::shared_ptr<CallbackWrapperBase>> handlers;

    __weak JamiBridgeWrapper *weakSelf = self;

    // =========================================================================
    // Configuration/Account Signals
    // =========================================================================

    // Registration state changed
    handlers.insert(exportable_callback<ConfigurationSignal::RegistrationStateChanged>(
        [weakSelf](const std::string& accountId, const std::string& state,
                   int code, const std::string& detail) {
            FILE_LOG_I("JamiBridge-C++", @"RegistrationStateChanged CALLBACK: account=%s state=%s code=%d detail=%s",
                  accountId.c_str(), state.c_str(), code, detail.c_str());
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *stateNS = toNSString(state);
            NSString *detailNS = toNSString(detail);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf) {
                    FILE_LOG_I("JamiBridge-C++", @"RegistrationStateChanged dispatching: hasDelegate=%d",
                          strongSelf.delegate != nil);
                    if ([strongSelf.delegate respondsToSelector:@selector(onRegistrationStateChanged:state:code:detail:)]) {
                        [strongSelf.delegate onRegistrationStateChanged:accountIdNS
                                                                  state:stateNS
                                                                   code:code
                                                                 detail:detailNS];
                        FILE_LOG_I("JamiBridge-C++", @"RegistrationStateChanged forwarded to delegate");
                    } else {
                        FILE_LOG_W("JamiBridge-C++", @"Delegate does not respond to onRegistrationStateChanged");
                    }
                } else {
                    FILE_LOG_E("JamiBridge-C++", @"RegistrationStateChanged: strongSelf is nil!");
                }
            });
        }));

    // Accounts list changed (account added/removed/reordered). Without this the app
    // never refreshes its account list at runtime — newly created/imported accounts only
    // appear after a restart re-loads the list from the daemon.
    handlers.insert(exportable_callback<ConfigurationSignal::AccountsChanged>(
        [weakSelf]() {
            FILE_LOG_I("JamiBridge-C++", @"AccountsChanged CALLBACK");
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onAccountsChanged)]) {
                    [strongSelf.delegate onAccountsChanged];
                }
            });
        }));

    // Account details changed
    handlers.insert(exportable_callback<ConfigurationSignal::AccountDetailsChanged>(
        [weakSelf](const std::string& accountId, const std::map<std::string, std::string>& details) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSDictionary *detailsNS = toNSDictionary(details);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onAccountDetailsChanged:details:)]) {
                    [strongSelf.delegate onAccountDetailsChanged:accountIdNS
                                                         details:detailsNS];
                }
            });
        }));

    // Contact added
    handlers.insert(exportable_callback<ConfigurationSignal::ContactAdded>(
        [weakSelf](const std::string& accountId, const std::string& uri, bool confirmed) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *uriNS = toNSString(uri);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onContactAdded:uri:confirmed:)]) {
                    [strongSelf.delegate onContactAdded:accountIdNS
                                                    uri:uriNS
                                              confirmed:confirmed];
                }
            });
        }));

    // Contact removed
    handlers.insert(exportable_callback<ConfigurationSignal::ContactRemoved>(
        [weakSelf](const std::string& accountId, const std::string& uri, bool banned) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *uriNS = toNSString(uri);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onContactRemoved:uri:banned:)]) {
                    [strongSelf.delegate onContactRemoved:accountIdNS
                                                      uri:uriNS
                                                   banned:banned];
                }
            });
        }));

    // Incoming trust request
    handlers.insert(exportable_callback<ConfigurationSignal::IncomingTrustRequest>(
        [weakSelf](const std::string& accountId, const std::string& from,
                   const std::string& conversationId, const std::vector<uint8_t>& payload,
                   time_t received) {
            FILE_LOG_I("JamiBridge-C++", @"IncomingTrustRequest CALLBACK: account=%s from=%s convId=%s payloadSize=%zu received=%ld",
                  accountId.c_str(), from.c_str(), conversationId.c_str(), payload.size(), (long)received);
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *fromNS = toNSString(from);
            NSString *conversationIdNS = toNSString(conversationId);
            NSData *payloadData = [NSData dataWithBytes:payload.data() length:payload.size()];
            int64_t receivedNS = (int64_t)received;
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf) {
                    FILE_LOG_I("JamiBridge-C++", @"IncomingTrustRequest dispatching: hasDelegate=%d", strongSelf.delegate != nil);
                    if ([strongSelf.delegate respondsToSelector:@selector(onIncomingTrustRequest:conversationId:from:payload:received:)]) {
                        [strongSelf.delegate onIncomingTrustRequest:accountIdNS
                                                     conversationId:conversationIdNS
                                                               from:fromNS
                                                            payload:payloadData
                                                           received:receivedNS];
                        FILE_LOG_I("JamiBridge-C++", @"IncomingTrustRequest forwarded to delegate");
                    }
                } else {
                    FILE_LOG_E("JamiBridge-C++", @"IncomingTrustRequest: strongSelf is nil!");
                }
            });
        }));

    // Name registration ended
    handlers.insert(exportable_callback<ConfigurationSignal::NameRegistrationEnded>(
        [weakSelf](const std::string& accountId, int state, const std::string& name) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *nameNS = toNSString(name);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onNameRegistrationEnded:state:name:)]) {
                    [strongSelf.delegate onNameRegistrationEnded:accountIdNS
                                                           state:state
                                                            name:nameNS];
                }
            });
        }));

    // Registered name found (lookup result)
    handlers.insert(exportable_callback<ConfigurationSignal::RegisteredNameFound>(
        [weakSelf](const std::string& accountId, const std::string& requestName,
                   int state, const std::string& address, const std::string& name) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *requestNameNS = toNSString(requestName);
            NSString *addressNS = toNSString(address);
            NSString *nameNS = toNSString(name);
            JBLookupState lookupState;
            switch (state) {
                case 0: lookupState = JBLookupStateSuccess; break;
                case 1: lookupState = JBLookupStateNotFound; break;
                case 2: lookupState = JBLookupStateInvalid; break;
                default: lookupState = JBLookupStateError; break;
            }
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onRegisteredNameFound:requestName:state:address:name:)]) {
                    [strongSelf.delegate onRegisteredNameFound:accountIdNS
                                                   requestName:requestNameNS
                                                         state:lookupState
                                                       address:addressNS
                                                          name:nameNS];
                }
            });
        }));

    // Known devices changed
    handlers.insert(exportable_callback<ConfigurationSignal::KnownDevicesChanged>(
        [weakSelf](const std::string& accountId, const std::map<std::string, std::string>& devices) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSDictionary *devicesNS = toNSDictionary(devices);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onKnownDevicesChanged:devices:)]) {
                    [strongSelf.delegate onKnownDevicesChanged:accountIdNS
                                                       devices:devicesNS];
                }
            });
        }));

    // Certificate pinned
    handlers.insert(exportable_callback<ConfigurationSignal::CertificatePinned>(
        [weakSelf](const std::string& certId) {
            NSString *certIdNS = toNSString(certId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCertificatePinned:)]) {
                    [strongSelf.delegate onCertificatePinned:certIdNS];
                }
            });
        }));

    // Certificate path pinned
    handlers.insert(exportable_callback<ConfigurationSignal::CertificatePathPinned>(
        [weakSelf](const std::string& path, const std::vector<std::string>& certIds) {
            NSString *pathNS = toNSString(path);
            NSArray<NSString *> *certIdsNS = toNSArray(certIds);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCertificatePathPinned:certIds:)]) {
                    [strongSelf.delegate onCertificatePathPinned:pathNS certIds:certIdsNS];
                }
            });
        }));

    // Certificate expired
    handlers.insert(exportable_callback<ConfigurationSignal::CertificateExpired>(
        [weakSelf](const std::string& certId) {
            NSString *certIdNS = toNSString(certId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCertificateExpired:)]) {
                    [strongSelf.delegate onCertificateExpired:certIdNS];
                }
            });
        }));

    // Certificate state changed
    handlers.insert(exportable_callback<ConfigurationSignal::CertificateStateChanged>(
        [weakSelf](const std::string& accountId, const std::string& certId,
                   const std::string& state) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *certIdNS = toNSString(certId);
            NSString *stateNS = toNSString(state);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCertificateStateChanged:certId:state:)]) {
                    [strongSelf.delegate onCertificateStateChanged:accountIdNS
                                                            certId:certIdNS
                                                             state:stateNS];
                }
            });
        }));

    // Composing status changed
    handlers.insert(exportable_callback<ConfigurationSignal::ComposingStatusChanged>(
        [weakSelf](const std::string& accountId, const std::string& convId,
                   const std::string& from, int status) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *convIdNS = toNSString(convId);
            NSString *fromNS = toNSString(from);
            BOOL isComposing = (status != 0);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onComposingStatusChanged:conversationId:from:isComposing:)]) {
                    [strongSelf.delegate onComposingStatusChanged:accountIdNS
                                                   conversationId:convIdNS
                                                             from:fromNS
                                                      isComposing:isComposing];
                }
            });
        }));

    // Profile received
    handlers.insert(exportable_callback<ConfigurationSignal::ProfileReceived>(
        [weakSelf](const std::string& accountId, const std::string& from, const std::string& vcard) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *fromNS = toNSString(from);
            NSString *vcardNS = toNSString(vcard);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onProfileReceived:from:displayName:avatarPath:)]) {
                    // Parse vcard to extract display name and avatar
                    // For now, pass the vcard as display name
                    [strongSelf.delegate onProfileReceived:accountIdNS
                                                      from:fromNS
                                               displayName:vcardNS
                                                avatarPath:nil];
                }
            });
        }));

    // =========================================================================
    // Call Signals
    // =========================================================================

    // Call state change
    handlers.insert(exportable_callback<CallSignal::StateChange>(
        [weakSelf](const std::string& accountId, const std::string& callId,
                   const std::string& state, int code) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *callIdNS = toNSString(callId);
            JBCallState stateEnum = toCallState(state);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCallStateChanged:callId:state:code:)]) {
                    [strongSelf.delegate onCallStateChanged:accountIdNS
                                                     callId:callIdNS
                                                      state:stateEnum
                                                       code:code];
                }
            });
        }));

    // Incoming call
    handlers.insert(exportable_callback<CallSignal::IncomingCall>(
        [weakSelf](const std::string& accountId, const std::string& callId,
                   const std::string& peerId, const std::vector<std::map<std::string, std::string>>& mediaList) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *callIdNS = toNSString(callId);
            NSString *peerIdNS = toNSString(peerId);
            // The offer's media as the daemon gives it (labels, MUTED, ENABLED), as SWIG hands it
            // to Android. Reducing it to a hasVideo flag made a caller with the camera off look
            // like a video call (I2 / R3).
            NSArray<NSDictionary<NSString*, NSString*>*> *mediaListNS = toNSArrayOfDictionaries(mediaList);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onIncomingCall:callId:peerId:peerDisplayName:mediaList:)]) {
                    [strongSelf.delegate onIncomingCall:accountIdNS
                                                 callId:callIdNS
                                                 peerId:peerIdNS
                                        peerDisplayName:peerIdNS
                                              mediaList:mediaListNS];
                }
            });
        }));

    // Audio muted
    handlers.insert(exportable_callback<CallSignal::AudioMuted>(
        [weakSelf](const std::string& callId, bool muted) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *callIdNS = toNSString(callId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onAudioMuted:muted:)]) {
                    [strongSelf.delegate onAudioMuted:callIdNS muted:muted];
                }
            });
        }));

    // Video muted
    handlers.insert(exportable_callback<CallSignal::VideoMuted>(
        [weakSelf](const std::string& callId, bool muted) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *callIdNS = toNSString(callId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onVideoMuted:muted:)]) {
                    [strongSelf.delegate onVideoMuted:callIdNS muted:muted];
                }
            });
        }));

    // In-call text message (SIP MESSAGE / in-call chat)
    handlers.insert(exportable_callback<CallSignal::IncomingMessage>(
        [weakSelf](const std::string& accountId, const std::string& callId,
                   const std::string& from, const std::map<std::string, std::string>& messages) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *callIdNS = toNSString(callId);
            NSString *fromNS = toNSString(from);
            NSDictionary *messagesNS = toNSDictionary(messages);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onInCallMessage:callId:from:messages:)]) {
                    [strongSelf.delegate onInCallMessage:accountIdNS callId:callIdNS from:fromNS messages:messagesNS];
                }
            });
        }));

    // Peer hold
    handlers.insert(exportable_callback<CallSignal::PeerHold>(
        [weakSelf](const std::string& callId, bool holding) {
            NSString *callIdNS = toNSString(callId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onPeerHold:holding:)]) {
                    [strongSelf.delegate onPeerHold:callIdNS holding:holding];
                }
            });
        }));

    // ICE/connection state
    handlers.insert(exportable_callback<CallSignal::ConnectionUpdate>(
        [weakSelf](const std::string& callId, int state) {
            NSString *callIdNS = toNSString(callId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConnectionUpdate:state:)]) {
                    [strongSelf.delegate onConnectionUpdate:callIdNS state:state];
                }
            });
        }));

    // A remote participant started/stopped recording
    handlers.insert(exportable_callback<CallSignal::RemoteRecordingChanged>(
        [weakSelf](const std::string& callId, const std::string& peerUri, bool recording) {
            NSString *callIdNS = toNSString(callId);
            NSString *peerUriNS = toNSString(peerUri);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onRemoteRecordingChanged:peerUri:recording:)]) {
                    [strongSelf.delegate onRemoteRecordingChanged:callIdNS peerUri:peerUriNS recording:recording];
                }
            });
        }));

    // Conference created
    handlers.insert(exportable_callback<CallSignal::ConferenceCreated>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& conferenceId) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *conferenceIdNS = toNSString(conferenceId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConferenceCreated:conversationId:conferenceId:)]) {
                    [strongSelf.delegate onConferenceCreated:accountIdNS
                                              conversationId:conversationIdNS
                                                conferenceId:conferenceIdNS];
                }
            });
        }));

    // Conference changed
    handlers.insert(exportable_callback<CallSignal::ConferenceChanged>(
        [weakSelf](const std::string& accountId, const std::string& conferenceId,
                   const std::string& state) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conferenceIdNS = toNSString(conferenceId);
            NSString *stateNS = toNSString(state);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConferenceChanged:conferenceId:state:)]) {
                    [strongSelf.delegate onConferenceChanged:accountIdNS
                                                conferenceId:conferenceIdNS
                                                       state:stateNS];
                }
            });
        }));

    // Conference removed
    handlers.insert(exportable_callback<CallSignal::ConferenceRemoved>(
        [weakSelf](const std::string& accountId, const std::string& conferenceId) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conferenceIdNS = toNSString(conferenceId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConferenceRemoved:conferenceId:)]) {
                    [strongSelf.delegate onConferenceRemoved:accountIdNS
                                                conferenceId:conferenceIdNS];
                }
            });
        }));

    // Conference info updated
    handlers.insert(exportable_callback<CallSignal::OnConferenceInfosUpdated>(
        [weakSelf](const std::string& conferenceId,
                   const std::vector<std::map<std::string, std::string>>& participantInfos) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *conferenceIdNS = toNSString(conferenceId);
            NSMutableArray *infos = [NSMutableArray arrayWithCapacity:participantInfos.size()];
            for (const auto& info : participantInfos) {
                [infos addObject:toNSDictionary(info)];
            }
            NSArray *infosCopy = [infos copy];
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConferenceInfoUpdated:participantInfos:)]) {
                    [strongSelf.delegate onConferenceInfoUpdated:conferenceIdNS
                                                participantInfos:infosCopy];
                }
            });
        }));

    // Media change requested
    handlers.insert(exportable_callback<CallSignal::MediaChangeRequested>(
        [weakSelf](const std::string& accountId, const std::string& callId,
                   const std::vector<std::map<std::string, std::string>>& mediaList) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *callIdNS = toNSString(callId);
            NSMutableArray *list = [NSMutableArray arrayWithCapacity:mediaList.size()];
            for (const auto& media : mediaList) {
                [list addObject:toNSDictionary(media)];
            }
            NSArray *listCopy = [list copy];
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onMediaChangeRequested:callId:mediaList:)]) {
                    [strongSelf.delegate onMediaChangeRequested:accountIdNS
                                                         callId:callIdNS
                                                      mediaList:listCopy];
                }
            });
        }));

    // =========================================================================
    // Conversation Signals
    // =========================================================================

    // Conversation ready
    handlers.insert(exportable_callback<ConversationSignal::ConversationReady>(
        [weakSelf](const std::string& accountId, const std::string& conversationId) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConversationReady:conversationId:)]) {
                    [strongSelf.delegate onConversationReady:accountIdNS
                                              conversationId:conversationIdNS];
                }
            });
        }));

    // Conversation removed
    handlers.insert(exportable_callback<ConversationSignal::ConversationRemoved>(
        [weakSelf](const std::string& accountId, const std::string& conversationId) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConversationRemoved:conversationId:)]) {
                    [strongSelf.delegate onConversationRemoved:accountIdNS
                                                conversationId:conversationIdNS];
                }
            });
        }));

    // Conversation request received
    handlers.insert(exportable_callback<ConversationSignal::ConversationRequestReceived>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   std::map<std::string, std::string> metadata) {
            FILE_LOG_I("JamiBridge-C++", @"ConversationRequestReceived CALLBACK: account=%s convId=%s metadataCount=%zu",
                  accountId.c_str(), conversationId.c_str(), metadata.size());
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSDictionary *metadataNS = toNSDictionary(metadata);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf) {
                    FILE_LOG_I("JamiBridge-C++", @"ConversationRequestReceived dispatching: hasDelegate=%d", strongSelf.delegate != nil);
                    if ([strongSelf.delegate respondsToSelector:@selector(onConversationRequestReceived:conversationId:metadata:)]) {
                        [strongSelf.delegate onConversationRequestReceived:accountIdNS
                                                            conversationId:conversationIdNS
                                                                  metadata:metadataNS];
                        FILE_LOG_I("JamiBridge-C++", @"ConversationRequestReceived forwarded to delegate");
                    }
                } else {
                    FILE_LOG_E("JamiBridge-C++", @"ConversationRequestReceived: strongSelf is nil!");
                }
            });
        }));

    // Swarm message received
    handlers.insert(exportable_callback<ConversationSignal::SwarmMessageReceived>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const SwarmMessage& message) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            JBSwarmMessage *messageNS = toJBSwarmMessage(message);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onMessageReceived:conversationId:message:)]) {
                    [strongSelf.delegate onMessageReceived:accountIdNS
                                            conversationId:conversationIdNS
                                                   message:messageNS];
                }
            });
        }));

    // Swarm message updated
    handlers.insert(exportable_callback<ConversationSignal::SwarmMessageUpdated>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const SwarmMessage& message) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            JBSwarmMessage *messageNS = toJBSwarmMessage(message);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onMessageUpdated:conversationId:message:)]) {
                    [strongSelf.delegate onMessageUpdated:accountIdNS
                                           conversationId:conversationIdNS
                                                  message:messageNS];
                }
            });
        }));

    // Swarm loaded (messages loaded)
    handlers.insert(exportable_callback<ConversationSignal::SwarmLoaded>(
        [weakSelf](uint32_t requestId, const std::string& accountId,
                   const std::string& conversationId, std::vector<SwarmMessage> messages,
                   const std::vector<std::string>& permissions) {
            // Copy data before async dispatch to avoid use-after-free
            // Note: messages is passed by value so it's already a copy, but we convert to NS types early
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSMutableArray *msgArray = [NSMutableArray arrayWithCapacity:messages.size()];
            for (const auto& msg : messages) {
                [msgArray addObject:toJBSwarmMessage(msg)];
            }
            NSArray *msgArrayCopy = [msgArray copy];
            // What this account may do in the conversation: the push half of the permission
            // model (the pull half is getConversationPermissions:conversationId:).
            NSArray<NSString *> *permissionsNS = toNSArray(permissions);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onMessagesLoaded:accountId:conversationId:messages:permissions:)]) {
                    [strongSelf.delegate onMessagesLoaded:(int)requestId
                                                accountId:accountIdNS
                                           conversationId:conversationIdNS
                                                 messages:msgArrayCopy
                                              permissions:permissionsNS];
                }
            });
        }));

    // Conversation member event
    handlers.insert(exportable_callback<ConversationSignal::ConversationMemberEvent>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& memberUri, int event) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *memberUriNS = toNSString(memberUri);
            // Passed through unchanged (0 add, 1 join, 2 remove, 3 ban, 4 unban), as on
            // Android. The old enum folded add into join and remove into "leave"=1, so the
            // shared code saw a leave as a join.
            int eventType = event;
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConversationMemberEvent:conversationId:memberUri:event:)]) {
                    [strongSelf.delegate onConversationMemberEvent:accountIdNS
                                                    conversationId:conversationIdNS
                                                         memberUri:memberUriNS
                                                             event:eventType];
                }
            });
        }));

    // Conversation profile updated
    handlers.insert(exportable_callback<ConversationSignal::ConversationProfileUpdated>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   std::map<std::string, std::string> profile) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSDictionary *profileNS = toNSDictionary(profile);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConversationProfileUpdated:conversationId:profile:)]) {
                    [strongSelf.delegate onConversationProfileUpdated:accountIdNS
                                                       conversationId:conversationIdNS
                                                              profile:profileNS];
                }
            });
        }));

    // Reaction added
    handlers.insert(exportable_callback<ConversationSignal::ReactionAdded>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& messageId, std::map<std::string, std::string> reaction) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *messageIdNS = toNSString(messageId);
            NSDictionary *reactionNS = toNSDictionary(reaction);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onReactionAdded:conversationId:messageId:reaction:)]) {
                    [strongSelf.delegate onReactionAdded:accountIdNS
                                          conversationId:conversationIdNS
                                               messageId:messageIdNS
                                                reaction:reactionNS];
                }
            });
        }));

    // Reaction removed
    handlers.insert(exportable_callback<ConversationSignal::ReactionRemoved>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& messageId, const std::string& reactionId) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *messageIdNS = toNSString(messageId);
            NSString *reactionIdNS = toNSString(reactionId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onReactionRemoved:conversationId:messageId:reactionId:)]) {
                    [strongSelf.delegate onReactionRemoved:accountIdNS
                                            conversationId:conversationIdNS
                                                 messageId:messageIdNS
                                                reactionId:reactionIdNS];
                }
            });
        }));

    // =========================================================================
    // Presence Signals
    // =========================================================================

    // New buddy notification (presence)
    handlers.insert(exportable_callback<PresenceSignal::NewBuddyNotification>(
        [weakSelf](const std::string& accountId, const std::string& buddyUri,
                   int status, const std::string& lineStatus) {
            // Copy data before async dispatch to avoid use-after-free
            NSString *accountIdNS = toNSString(accountId);
            NSString *buddyUriNS = toNSString(buddyUri);
            NSString *lineStatusNS = toNSString(lineStatus);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onNewBuddyNotification:buddyUri:status:lineStatus:)]) {
                    [strongSelf.delegate onNewBuddyNotification:accountIdNS
                                                       buddyUri:buddyUriNS
                                                         status:status
                                                     lineStatus:lineStatusNS];
                }
            });
        }));

    // A remote peer asked to subscribe to our presence (SIP presence server)
    handlers.insert(exportable_callback<PresenceSignal::NewServerSubscriptionRequest>(
        [weakSelf](const std::string& remoteUri) {
            NSString *remoteUriNS = toNSString(remoteUri);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onNewServerSubscriptionRequest:)]) {
                    [strongSelf.delegate onNewServerSubscriptionRequest:remoteUriNS];
                }
            });
        }));

    // Presence server error
    handlers.insert(exportable_callback<PresenceSignal::ServerError>(
        [weakSelf](const std::string& accountId, const std::string& error, const std::string& message) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *errorNS = toNSString(error);
            NSString *messageNS = toNSString(message);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onPresenceServerError:error:message:)]) {
                    [strongSelf.delegate onPresenceServerError:accountIdNS error:errorNS message:messageNS];
                }
            });
        }));

    // Our subscription to a buddy's presence changed state
    handlers.insert(exportable_callback<PresenceSignal::SubscriptionStateChanged>(
        [weakSelf](const std::string& accountId, const std::string& buddyUri, int state) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *buddyUriNS = toNSString(buddyUri);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onPresenceSubscriptionStateChanged:buddyUri:state:)]) {
                    [strongSelf.delegate onPresenceSubscriptionStateChanged:accountIdNS buddyUri:buddyUriNS state:state];
                }
            });
        }));

    // Peer seen on the local network
    handlers.insert(exportable_callback<PresenceSignal::NearbyPeerNotification>(
        [weakSelf](const std::string& accountId, const std::string& peerId,
                   int state, const std::string& displayName) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *peerIdNS = toNSString(peerId);
            NSString *displayNameNS = toNSString(displayName);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onNearbyPeerNotification:peerId:state:displayName:)]) {
                    [strongSelf.delegate onNearbyPeerNotification:accountIdNS peerId:peerIdNS state:state displayName:displayNameNS];
                }
            });
        }));

    // =========================================================================
    // iOS/Android-specific callbacks (conditionally compiled)
    // =========================================================================
#if defined(__ANDROID__) || (defined(TARGET_OS_IOS) && TARGET_OS_IOS)
    // Get app data path - iOS/Android needs to provide the data directory
    handlers.insert(exportable_callback<ConfigurationSignal::GetAppDataPath>(
        [weakSelf](const std::string& name, std::vector<std::string>* paths) {
            JamiBridgeWrapper *strongSelf = weakSelf;
            if (strongSelf && strongSelf.dataPath) {
                paths->push_back(toCppString(strongSelf.dataPath));
            }
        }));

    // Get device name
    handlers.insert(exportable_callback<ConfigurationSignal::GetDeviceName>(
        [](std::vector<std::string>* names) {
#if TARGET_OS_IPHONE
            NSString *deviceName = [[UIDevice currentDevice] name];
#else
            NSString *deviceName = [[NSHost currentHost] localizedName];
#endif
            names->push_back(toCppString(deviceName));
        }));

    // Get hardware audio format
    handlers.insert(exportable_callback<ConfigurationSignal::GetHardwareAudioFormat>(
        [](std::vector<int32_t>* params) {
            // Standard audio format: 48000 Hz, stereo
            params->push_back(48000); // Sample rate
            params->push_back(2);     // Channels
        }));
#endif // iOS/Android callbacks


    // =========================================================================
    // Signals the daemon emits that were previously never forwarded to Kotlin.
    // DaemonCallbacks already declared every one of these; only this bridge hop
    // was missing, so the features below silently did nothing on iOS.
    // =========================================================================

    handlers.insert(exportable_callback<ConfigurationSignal::VolatileDetailsChanged>(
        [weakSelf](const std::string& accountId, const std::map<std::string, std::string>& details) {
            NSString *accountIdNS = toNSString(accountId);
            NSDictionary *detailsNS = toNSDictionary(details);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onVolatileAccountDetailsChanged:details:)]) {
                    [strongSelf.delegate onVolatileAccountDetailsChanged:accountIdNS details:detailsNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::AccountProfileReceived>(
        [weakSelf](const std::string& accountId, const std::string& displayName, const std::string& userPhoto) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *displayNameNS = toNSString(displayName);
            NSString *userPhotoNS = toNSString(userPhoto);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onAccountProfileReceived:displayName:userPhoto:)]) {
                    [strongSelf.delegate onAccountProfileReceived:accountIdNS displayName:displayNameNS userPhoto:userPhotoNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::DeviceRevocationEnded>(
        [weakSelf](const std::string& accountId, const std::string& device, int status) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *deviceNS = toNSString(device);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onDeviceRevocationEnded:deviceId:state:)]) {
                    [strongSelf.delegate onDeviceRevocationEnded:accountIdNS deviceId:deviceNS state:status];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::AddDeviceStateChanged>(
        [weakSelf](const std::string& accountId, uint32_t opId, int state, const std::map<std::string, std::string>& details) {
            NSString *accountIdNS = toNSString(accountId);
            NSDictionary *detailsNS = toNSDictionary(details);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onAddDeviceStateChanged:opId:state:details:)]) {
                    [strongSelf.delegate onAddDeviceStateChanged:accountIdNS opId:opId state:state details:detailsNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::DeviceAuthStateChanged>(
        [weakSelf](const std::string& accountId, int state, const std::map<std::string, std::string>& details) {
            NSString *accountIdNS = toNSString(accountId);
            NSDictionary *detailsNS = toNSDictionary(details);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onDeviceAuthStateChanged:state:details:)]) {
                    [strongSelf.delegate onDeviceAuthStateChanged:accountIdNS state:state details:detailsNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::MigrationEnded>(
        [weakSelf](const std::string& accountId, const std::string& state) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *stateNS = toNSString(state);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onMigrationEnded:state:)]) {
                    [strongSelf.delegate onMigrationEnded:accountIdNS state:stateNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::IncomingAccountMessage>(
        [weakSelf](const std::string& accountId, const std::string& from, const std::string& messageId, const std::map<std::string, std::string>& payloads) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *fromNS = toNSString(from);
            NSString *messageIdNS = toNSString(messageId);
            NSDictionary *payloadsNS = toNSDictionary(payloads);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onIncomingAccountMessage:from:messageId:payloads:)]) {
                    [strongSelf.delegate onIncomingAccountMessage:accountIdNS from:fromNS messageId:messageIdNS payloads:payloadsNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::AccountMessageStatusChanged>(
        [weakSelf](const std::string& accountId, const std::string& conversationId, const std::string& peer, const std::string& messageId, int state) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *peerNS = toNSString(peer);
            NSString *messageIdNS = toNSString(messageId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onAccountMessageStatusChanged:conversationId:peer:messageId:state:)]) {
                    [strongSelf.delegate onAccountMessageStatusChanged:accountIdNS conversationId:conversationIdNS peer:peerNS messageId:messageIdNS state:state];
                }
            });
        }));

    handlers.insert(exportable_callback<DataTransferSignal::DataTransferEvent>(
        [weakSelf](const std::string& accountId, const std::string& conversationId, const std::string& interactionId, const std::string& fileId, int eventCode) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *interactionIdNS = toNSString(interactionId);
            NSString *fileIdNS = toNSString(fileId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onDataTransferEvent:conversationId:interactionId:fileId:eventCode:)]) {
                    [strongSelf.delegate onDataTransferEvent:accountIdNS conversationId:conversationIdNS interactionId:interactionIdNS fileId:fileIdNS eventCode:eventCode];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::UserSearchEnded>(
        [weakSelf](const std::string& accountId, int state, const std::string& query, const std::vector<std::map<std::string, std::string>>& results) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *queryNS = toNSString(query);
            NSArray *resultsNS = toNSArrayOfDictionaries(results);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onUserSearchEnded:state:query:results:)]) {
                    [strongSelf.delegate onUserSearchEnded:accountIdNS state:state query:queryNS results:resultsNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::MessagesFound>(
        [weakSelf](uint32_t requestId, const std::string& accountId, const std::string& conversationId, std::vector<std::map<std::string, std::string>> messages) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSArray *messagesNS = toNSArrayOfDictionaries(messages);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onMessagesFound:accountId:conversationId:messages:)]) {
                    [strongSelf.delegate onMessagesFound:requestId accountId:accountIdNS conversationId:conversationIdNS messages:messagesNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::OnConversationError>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   int code, const std::string& what) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *whatNS = toNSString(what);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConversationError:conversationId:code:message:)]) {
                    [strongSelf.delegate onConversationError:accountIdNS conversationId:conversationIdNS code:code message:whatNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::ConversationPreferencesUpdated>(
        [weakSelf](const std::string& accountId, const std::string& conversationId, std::map<std::string, std::string> preferences) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSDictionary *preferencesNS = toNSDictionary(preferences);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConversationPreferencesUpdated:conversationId:preferences:)]) {
                    [strongSelf.delegate onConversationPreferencesUpdated:accountIdNS conversationId:conversationIdNS preferences:preferencesNS];
                }
            });
        }));

    // ---- Collaborative documents ----
    // Everything is copied before the hop to the main queue: the daemon's vectors and strings
    // die when the handler returns. The main queue is FIFO, so updates keep their order.
    handlers.insert(exportable_callback<ConversationSignal::CollaborativeDocumentUpdate>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& documentId, const std::vector<uint8_t>& update) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *documentIdNS = toNSString(documentId);
            NSData *updateNS = update.empty() ? [NSData data] : [NSData dataWithBytes:update.data() length:update.size()];
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCollaborativeDocumentUpdate:conversationId:documentId:update:)]) {
                    [strongSelf.delegate onCollaborativeDocumentUpdate:accountIdNS conversationId:conversationIdNS documentId:documentIdNS update:updateNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::CollaborativeAwarenessChanged>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& documentId, const std::string& peerId, uint64_t clientId,
                   const std::string& state) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *documentIdNS = toNSString(documentId);
            NSString *peerIdNS = toNSString(peerId);
            NSString *stateNS = toNSString(state);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCollaborativeAwarenessChanged:conversationId:documentId:peerId:clientId:state:)]) {
                    [strongSelf.delegate onCollaborativeAwarenessChanged:accountIdNS conversationId:conversationIdNS documentId:documentIdNS peerId:peerIdNS clientId:clientId state:stateNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::CollaborativeParticipantLeft>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& documentId, const std::string& peerId, uint64_t clientId) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *documentIdNS = toNSString(documentId);
            NSString *peerIdNS = toNSString(peerId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCollaborativeParticipantLeft:conversationId:documentId:peerId:clientId:)]) {
                    [strongSelf.delegate onCollaborativeParticipantLeft:accountIdNS conversationId:conversationIdNS documentId:documentIdNS peerId:peerIdNS clientId:clientId];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::CollaborativeDocumentRenamed>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& documentId, const std::string& name) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *documentIdNS = toNSString(documentId);
            NSString *nameNS = toNSString(name);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCollaborativeDocumentRenamed:conversationId:documentId:name:)]) {
                    [strongSelf.delegate onCollaborativeDocumentRenamed:accountIdNS conversationId:conversationIdNS documentId:documentIdNS name:nameNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::CollaborativeDocumentRemoved>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& documentId, bool everywhere) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *documentIdNS = toNSString(documentId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCollaborativeDocumentRemoved:conversationId:documentId:everywhere:)]) {
                    [strongSelf.delegate onCollaborativeDocumentRemoved:accountIdNS conversationId:conversationIdNS documentId:documentIdNS everywhere:everywhere];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::CollaborativeAttachmentAdded>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& documentId, const std::string& attachmentId) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *documentIdNS = toNSString(documentId);
            NSString *attachmentIdNS = toNSString(attachmentId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCollaborativeAttachmentAdded:conversationId:documentId:attachmentId:)]) {
                    [strongSelf.delegate onCollaborativeAttachmentAdded:accountIdNS conversationId:conversationIdNS documentId:documentIdNS attachmentId:attachmentIdNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::CollaborativeDocumentReplicated>(
        [weakSelf](const std::string& accountId, const std::string& conversationId,
                   const std::string& documentId, bool stored) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSString *documentIdNS = toNSString(documentId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onCollaborativeDocumentReplicated:conversationId:documentId:stored:)]) {
                    [strongSelf.delegate onCollaborativeDocumentReplicated:accountIdNS conversationId:conversationIdNS documentId:documentIdNS stored:stored];
                }
            });
        }));

    handlers.insert(exportable_callback<ConversationSignal::ConversationRequestDeclined>(
        [weakSelf](const std::string& accountId, const std::string& conversationId) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onConversationRequestDeclined:conversationId:)]) {
                    [strongSelf.delegate onConversationRequestDeclined:accountIdNS conversationId:conversationIdNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::ActiveCallsChanged>(
        [weakSelf](const std::string& accountId, const std::string& conversationId, const std::vector<std::map<std::string, std::string>>& activeCalls) {
            NSString *accountIdNS = toNSString(accountId);
            NSString *conversationIdNS = toNSString(conversationId);
            NSArray *activeCallsNS = toNSArrayOfDictionaries(activeCalls);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onActiveCallsChanged:conversationId:activeCalls:)]) {
                    [strongSelf.delegate onActiveCallsChanged:accountIdNS conversationId:conversationIdNS activeCalls:activeCallsNS];
                }
            });
        }));

    // Video sink lifecycle. Prerequisites for the rendering pipeline: nothing
    // renders from these yet, but without them Kotlin is never told a remote
    // video stream exists.
    handlers.insert(exportable_callback<VideoSignal::DecodingStarted>(
        [weakSelf](const std::string& sinkId, const std::string& shmPath, int width, int height, bool isMixer) {
            NSString *sinkIdNS = toNSString(sinkId);
            NSString *shmPathNS = toNSString(shmPath);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onDecodingStarted:shmPath:width:height:isMixer:)]) {
                    [strongSelf.delegate onDecodingStarted:sinkIdNS shmPath:shmPathNS width:width height:height isMixer:isMixer];
                }
            });
        }));

    // The daemon drives capture: it asks for frames when a call's video starts
    // and stops asking when it is muted or the call ends.
    handlers.insert(exportable_callback<VideoSignal::StartCapture>(
        [weakSelf](const std::string& device) {
            NSString *deviceNS = toNSString(device);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onStartCapture:)]) {
                    [strongSelf.delegate onStartCapture:deviceNS];
                }
            });
        }));

    handlers.insert(exportable_callback<VideoSignal::StopCapture>(
        [weakSelf](const std::string& device) {
            NSString *deviceNS = toNSString(device);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onStopCapture:)]) {
                    [strongSelf.delegate onStopCapture:deviceNS];
                }
            });
        }));

    handlers.insert(exportable_callback<VideoSignal::DecodingStopped>(
        [weakSelf](const std::string& sinkId, const std::string& shmPath, bool isMixer) {
            NSString *sinkIdNS = toNSString(sinkId);
            NSString *shmPathNS = toNSString(shmPath);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onDecodingStopped:shmPath:isMixer:)]) {
                    [strongSelf.delegate onDecodingStopped:sinkIdNS shmPath:shmPathNS isMixer:isMixer];
                }
            });
        }));

    // =========================================================================
    // Recording, audio metering, and configuration signals (notifications F2)
    // =========================================================================

    handlers.insert(exportable_callback<CallSignal::RecordingStateChanged>(
        [weakSelf](const std::string& callId, int state) {
            NSString *callIdNS = toNSString(callId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onRecordingStateChanged:state:)]) {
                    [strongSelf.delegate onRecordingStateChanged:callIdNS state:state];
                }
            });
        }));

    handlers.insert(exportable_callback<AudioSignal::AudioMeter>(
        [weakSelf](const std::string& audioId, float level) {
            NSString *audioIdNS = toNSString(audioId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onAudioMeter:level:)]) {
                    [strongSelf.delegate onAudioMeter:audioIdNS level:level];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::VolumeChanged>(
        [weakSelf](const std::string& device, double value) {
            NSString *deviceNS = toNSString(device);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onVolumeChanged:value:)]) {
                    [strongSelf.delegate onVolumeChanged:deviceNS value:value];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::Error>(
        [weakSelf](int alert) {
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onErrorAlert:)]) {
                    [strongSelf.delegate onErrorAlert:alert];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::StunStatusFailed>(
        [weakSelf](const std::string& accountId) {
            NSString *accountIdNS = toNSString(accountId);
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onStunStatusFailed:)]) {
                    [strongSelf.delegate onStunStatusFailed:accountIdNS];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::HardwareDecodingChanged>(
        [weakSelf](bool enabled) {
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onHardwareDecodingChanged:)]) {
                    [strongSelf.delegate onHardwareDecodingChanged:enabled];
                }
            });
        }));

    handlers.insert(exportable_callback<ConfigurationSignal::HardwareEncodingChanged>(
        [weakSelf](bool enabled) {
            dispatch_async(dispatch_get_main_queue(), ^{
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (strongSelf && [strongSelf.delegate respondsToSelector:@selector(onHardwareEncodingChanged:)]) {
                    [strongSelf.delegate onHardwareEncodingChanged:enabled];
                }
            });
        }));

    // The daemon's log stream (on while the monitor is, which initDaemon turns on for good).
    // Every line goes to the log file the in-app debug log reads. The Kotlin side still gets
    // them, but batched: at most one main-thread hop a second instead of one per line, which
    // at the daemon's debug volume would have kept the main thread busy during calls.
    handlers.insert(exportable_callback<ConfigurationSignal::MessageSend>(
        [weakSelf](const std::string& message) {
            fileLogDaemonLine(message);
            static std::mutex pendingMutex;
            static std::string pending;
            static bool flushScheduled = false;
            std::lock_guard<std::mutex> lock(pendingMutex);
            if (!pending.empty()) pending.push_back('\n');
            pending += message;
            if (flushScheduled) return;
            flushScheduled = true;
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, NSEC_PER_SEC), dispatch_get_main_queue(), ^{
                std::string batch;
                {
                    std::lock_guard<std::mutex> lock(pendingMutex);
                    batch.swap(pending);
                    flushScheduled = false;
                }
                JamiBridgeWrapper *strongSelf = weakSelf;
                if (!batch.empty() && strongSelf && [strongSelf.delegate respondsToSelector:@selector(onDaemonMessageSend:)]) {
                    [strongSelf.delegate onDaemonMessageSend:toNSString(batch)];
                }
            });
        }));

    libjami::registerSignalHandlers(handlers);
    FILE_LOG_I("JamiBridge", @"Signal handlers registered successfully");
}

// =============================================================================
// Daemon Lifecycle
// =============================================================================

- (void)initDaemonWithDataPath:(NSString *)dataPath {
    FILE_LOG_I("JamiBridge", @"initDaemon with path: %@", dataPath);
    self.dataPath = dataPath;

    // Create data directory if it doesn't exist
    NSFileManager *fm = [NSFileManager defaultManager];
    if (![fm fileExistsAtPath:dataPath]) {
        NSError *error;
        [fm createDirectoryAtPath:dataPath withIntermediateDirectories:YES attributes:nil error:&error];
        if (error) {
            FILE_LOG_E("JamiBridge", @"Failed to create data directory: %@", error);
        }
    }

    // Initialize with iOS flags. DEBUG as in jami-client-ios DRingAdapter: without it the daemon
    // drops its debug-level lines — request, conversation and connection traffic among them —
    // and the debug log has nothing to diagnose a lost invitation with.
    // (LIBJAMI_FLAG_IOS_EXTENSION is meant for the notification extension, not the app: it
    // diverts incoming iOS call connections to CallConnectionRequest. Left as it was; to review.)
    int flags = LIBJAMI_FLAG_DEBUG | LIBJAMI_FLAG_CONSOLE_LOG | LIBJAMI_FLAG_IOS_EXTENSION;
    FILE_LOG_I("JamiBridge", @"Calling libjami::init with flags=%d", flags);

    if (!libjami::init(static_cast<InitFlag>(flags))) {
        FILE_LOG_E("JamiBridge", @"libjami::init() FAILED!");
        return;
    }
    FILE_LOG_I("JamiBridge", @"libjami::init() succeeded");

    [self registerSignalHandlers];
    // Stream the daemon's log into the debug log file from now on (see MessageSend).
    libjami::monitor(true);
    FILE_LOG_I("JamiBridge", @"Daemon initialized successfully");
}

- (void)startDaemon {
    FILE_LOG_I("JamiBridge", @"startDaemon called");

    std::filesystem::path configPath;  // Empty = use default
    FILE_LOG_I("JamiBridge", @"Calling libjami::start()...");
    if (!libjami::start(configPath)) {
        FILE_LOG_E("JamiBridge", @"libjami::start() FAILED!");
        return;
    }

    self.daemonRunning = YES;
    FILE_LOG_I("JamiBridge", @"Daemon started successfully, daemonRunning=YES");
}

- (void)stopDaemon {
    NSLog(@"[JamiBridge] stopDaemon");
    libjami::fini();
    self.daemonRunning = NO;
    NSLog(@"[JamiBridge] Daemon stopped");
}

- (BOOL)isDaemonRunning {
    return libjami::initialized() && self.daemonRunning;
}

- (void)connectivityChanged {
    FILE_LOG_I("JamiBridge", @"connectivityChanged");
    libjami::connectivityChanged();
}

// =============================================================================
// Account Management
// =============================================================================

- (NSString *)createAccountWithDisplayName:(NSString *)displayName password:(NSString *)password {
    FILE_LOG_I("JamiBridge", @"createAccount: displayName=%@", displayName);

    std::map<std::string, std::string> details;
    details[Account::ConfProperties::TYPE] = Account::ProtocolNames::RING;
    details[Account::ConfProperties::ALIAS] = toCppString(displayName);
    details[Account::ConfProperties::DISPLAYNAME] = toCppString(displayName);
    details[Account::ConfProperties::ARCHIVE_PASSWORD] = toCppString(password);
    details[Account::ConfProperties::PROXY_ENABLED] = "true";
    details[Account::ConfProperties::UPNP_ENABLED] = "false";
    details[Account::ConfProperties::TURN::ENABLED] = "true";
    details[Account::ConfProperties::TURN::SERVER] = "turn.jami.net";

    FILE_LOG_I("JamiBridge", @"Calling libjami::addAccount()...");
    std::string accountId = libjami::addAccount(details);
    FILE_LOG_I("JamiBridge", @"Account created: accountId=%s", accountId.c_str());

    // Log current account list
    auto accounts = libjami::getAccountList();
    FILE_LOG_I("JamiBridge", @"Current account count: %zu", accounts.size());

    return toNSString(accountId);
}

- (NSString *)importAccountFromArchive:(NSString *)archivePath password:(NSString *)password {
    NSLog(@"[JamiBridge] importAccount from: %@", archivePath);

    std::map<std::string, std::string> details;
    details[Account::ConfProperties::TYPE] = Account::ProtocolNames::RING;
    details[Account::ConfProperties::ARCHIVE_PATH] = toCppString(archivePath);
    details[Account::ConfProperties::ARCHIVE_PASSWORD] = toCppString(password);

    std::string accountId = libjami::addAccount(details);
    return toNSString(accountId);
}

- (BOOL)exportAccount:(NSString *)accountId
    toDestinationPath:(NSString *)destinationPath
         withPassword:(NSString *)password {
    NSLog(@"[JamiBridge] exportAccount: %@ to %@", accountId, destinationPath);
    return libjami::exportToFile(toCppString(accountId), toCppString(destinationPath), "", toCppString(password));
}

- (BOOL)exportAccount:(NSString *)accountId
    toDestinationPath:(NSString *)destinationPath
               scheme:(NSString *)scheme
         withPassword:(NSString *)password {
    NSLog(@"[JamiBridge] exportAccount: %@ to %@ scheme=%@", accountId, destinationPath, scheme);
    return libjami::exportToFile(toCppString(accountId), toCppString(destinationPath),
                                 toCppString(scheme), toCppString(password));
}

- (NSString *)addAccount:(NSDictionary<NSString *, NSString *> *)details {
    FILE_LOG_I("JamiBridge", @"addAccount: %lu details", (unsigned long)details.count);
    return toNSString(libjami::addAccount(toCppMap(details)));
}

- (void)sendRegister:(NSString *)accountId enable:(BOOL)enable {
    NSLog(@"[JamiBridge] sendRegister: %@ enable: %d", accountId, enable);
    libjami::sendRegister(toCppString(accountId), enable);
}

- (void)deleteAccount:(NSString *)accountId {
    NSLog(@"[JamiBridge] deleteAccount: %@", accountId);
    libjami::removeAccount(toCppString(accountId));
}

- (NSArray<NSString *> *)getAccountIds {
    std::vector<std::string> accounts = libjami::getAccountList();
    return toNSArray(accounts);
}

- (NSDictionary<NSString *, NSString *> *)getAccountDetails:(NSString *)accountId {
    auto details = libjami::getAccountDetails(toCppString(accountId));
    return toNSDictionary(details);
}

- (NSDictionary<NSString *, NSString *> *)getVolatileAccountDetails:(NSString *)accountId {
    auto details = libjami::getVolatileAccountDetails(toCppString(accountId));
    return toNSDictionary(details);
}

- (void)setAccountDetails:(NSString *)accountId
                  details:(NSDictionary<NSString *, NSString *> *)details {
    NSLog(@"[JamiBridge] setAccountDetails: %@", accountId);
    libjami::setAccountDetails(toCppString(accountId), toCppMap(details));
}

- (void)setAccountActive:(NSString *)accountId active:(BOOL)active {
    NSLog(@"[JamiBridge] setAccountActive: %@ active: %d", accountId, active);
    libjami::setAccountActive(toCppString(accountId), active);
}

- (void)setAccountActive:(NSString *)accountId active:(BOOL)active shutdownConnections:(BOOL)shutdownConnections {
    NSLog(@"[JamiBridge] setAccountActive: %@ active: %d shutdownConnections: %d", accountId, active, shutdownConnections);
    libjami::setAccountActive(toCppString(accountId), active, shutdownConnections);
}

- (void)updateProfile:(NSString *)accountId
          displayName:(NSString *)displayName
           avatarPath:(nullable NSString *)avatarPath {
    NSLog(@"[JamiBridge] updateProfile: %@ name: %@ avatarPath: %@", accountId, displayName, avatarPath);
    // Determine MIME type from file extension so the daemon broadcasts the profile to contacts.
    // An empty fileType tells the daemon to skip avatar processing entirely.
    NSString *fileType = @"";
    if (avatarPath && avatarPath.length > 0) {
        NSString *lower = [avatarPath lowercaseString];
        if ([lower hasSuffix:@".jpg"] || [lower hasSuffix:@".jpeg"]) {
            fileType = @"image/jpeg";
        } else if ([lower hasSuffix:@".png"]) {
            fileType = @"image/png";
        } else {
            fileType = @"image/jpeg"; // default for valid paths without recognized extension
        }
    }
    NSLog(@"[JamiBridge] updateProfile fileType: %@", fileType);
    libjami::updateProfile(toCppString(accountId),
                          toCppString(displayName),
                          avatarPath ? toCppString(avatarPath) : "",
                          toCppString(fileType),
                          "",  // botOwner — added upstream; empty for a normal user profile
                          0);  // flags
}

- (void)updateProfile:(NSString *)accountId
          displayName:(NSString *)displayName
               avatar:(NSString *)avatar
             fileType:(NSString *)fileType
                 flag:(int)flag {
    NSLog(@"[JamiBridge] updateProfile: %@ name: %@ fileType: %@ flag: %d", accountId, displayName, fileType, flag);
    libjami::updateProfile(toCppString(accountId),
                          toCppString(displayName),
                          toCppString(avatar),
                          toCppString(fileType),
                          "",  // botOwner — empty for a normal user profile
                          flag);
}

- (BOOL)registerName:(NSString *)accountId name:(NSString *)name password:(NSString *)password {
    NSLog(@"[JamiBridge] registerName: %@ name: %@", accountId, name);
    return libjami::registerName(toCppString(accountId), toCppString(name), "", toCppString(password));
}

- (BOOL)registerName:(NSString *)accountId
                name:(NSString *)name
              scheme:(NSString *)scheme
            password:(NSString *)password {
    NSLog(@"[JamiBridge] registerName: %@ name: %@ scheme: %@", accountId, name, scheme);
    return libjami::registerName(toCppString(accountId), toCppString(name),
                                 toCppString(scheme), toCppString(password));
}

- (nullable JBLookupResult *)lookupName:(NSString *)accountId name:(NSString *)name {
    NSLog(@"[JamiBridge] lookupName: %@", name);
    libjami::lookupName(toCppString(accountId), "", toCppString(name));
    // Result comes via RegisteredNameFound callback
    return nil;
}

- (nullable JBLookupResult *)lookupAddress:(NSString *)accountId address:(NSString *)address {
    NSLog(@"[JamiBridge] lookupAddress: %@", address);
    libjami::lookupAddress(toCppString(accountId), "", toCppString(address));
    // Result comes via RegisteredNameFound callback
    return nil;
}

- (NSDictionary<NSString *, NSString *> *)getAccountTemplate:(NSString *)accountType {
    auto tmpl = libjami::getAccountTemplate(toCppString(accountType));
    return toNSDictionary(tmpl);
}

- (NSDictionary<NSString *, NSString *> *)getKnownRingDevices:(NSString *)accountId {
    auto devices = libjami::getKnownRingDevices(toCppString(accountId));
    return toNSDictionary(devices);
}

- (BOOL)changeAccountPassword:(NSString *)accountId
                  oldPassword:(NSString *)oldPassword
                  newPassword:(NSString *)newPassword {
    return libjami::changeAccountPassword(toCppString(accountId),
                                          toCppString(oldPassword),
                                          toCppString(newPassword));
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getCredentials:(NSString *)accountId {
    auto creds = libjami::getCredentials(toCppString(accountId));
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:creds.size()];
    for (const auto& credMap : creds) {
        [result addObject:toNSDictionary(credMap)];
    }
    return result;
}

- (void)setCredentials:(NSString *)accountId
           credentials:(NSArray<NSDictionary<NSString *, NSString *> *> *)credentials {
    std::vector<std::map<std::string, std::string>> creds;
    for (NSDictionary *dict in credentials) {
        std::map<std::string, std::string> credMap;
        for (NSString *key in dict) {
            credMap[toCppString(key)] = toCppString(dict[key]);
        }
        creds.push_back(credMap);
    }
    libjami::setCredentials(toCppString(accountId), creds);
}

- (void)setAccountsOrder:(NSString *)order {
    libjami::setAccountsOrder(toCppString(order));
}

- (BOOL)searchUser:(NSString *)accountId query:(NSString *)query {
    return libjami::searchUser(toCppString(accountId), toCppString(query));
}

- (BOOL)cancelMessage:(NSString *)accountId messageId:(uint64_t)messageId {
    return NO; // libjami::cancelMessage not available in this daemon version
}

- (BOOL)revokeDevice:(NSString *)accountId deviceId:(NSString *)deviceId scheme:(NSString *)scheme password:(NSString *)password {
    return libjami::revokeDevice(toCppString(accountId), toCppString(deviceId),
                                  toCppString(scheme), toCppString(password));
}

- (int32_t)addDevice:(NSString *)accountId uri:(NSString *)uri {
    return libjami::addDevice(toCppString(accountId), toCppString(uri));
}

- (BOOL)confirmAddDevice:(NSString *)accountId opId:(uint32_t)opId {
    return libjami::confirmAddDevice(toCppString(accountId), opId);
}

- (BOOL)cancelAddDevice:(NSString *)accountId opId:(uint32_t)opId {
    return libjami::cancelAddDevice(toCppString(accountId), opId);
}

- (BOOL)provideAccountAuthentication:(NSString *)accountId password:(NSString *)password scheme:(NSString *)scheme {
    return libjami::provideAccountAuthentication(toCppString(accountId), toCppString(password), toCppString(scheme));
}

// =============================================================================
// Contact Management
// =============================================================================

- (NSArray<JBContact *> *)getContacts:(NSString *)accountId {
    auto contacts = libjami::getContacts(toCppString(accountId));
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:contacts.size()];

    for (const auto& contactMap : contacts) {
        JBContact *contact = [[JBContact alloc] init];
        contact.uri = toNSString(contactMap.count("id") ? contactMap.at("id") : "");
        contact.displayName = toNSString(contactMap.count("displayName") ? contactMap.at("displayName") : "");
        contact.isConfirmed = contactMap.count("confirmed") && contactMap.at("confirmed") == "true";
        contact.isBanned = contactMap.count("banned") && contactMap.at("banned") == "true";
        [result addObject:contact];
    }

    return [result copy];
}

- (void)addContact:(NSString *)accountId uri:(NSString *)uri {
    FILE_LOG_I("JamiBridge", @"addContact: accountId=%@ uri=%@", accountId, uri);
    std::string accountIdStr = toCppString(accountId);
    std::string uriStr = toCppString(uri);
    FILE_LOG_I("JamiBridge", @"addContact: calling libjami::addContact with accountId=%s uri=%s", accountIdStr.c_str(), uriStr.c_str());
    libjami::addContact(accountIdStr, uriStr);
    FILE_LOG_I("JamiBridge", @"addContact: libjami::addContact completed");
}

- (void)removeContact:(NSString *)accountId uri:(NSString *)uri ban:(BOOL)ban {
    NSLog(@"[JamiBridge] removeContact: %@ uri: %@ ban: %d", accountId, uri, ban);
    libjami::removeContact(toCppString(accountId), toCppString(uri), ban);
}

- (NSDictionary<NSString *, NSString *> *)getContactDetails:(NSString *)accountId uri:(NSString *)uri {
    auto details = libjami::getContactDetails(toCppString(accountId), toCppString(uri));
    return toNSDictionary(details);
}

- (void)acceptTrustRequest:(NSString *)accountId uri:(NSString *)uri {
    NSLog(@"[JamiBridge] acceptTrustRequest: %@ uri: %@", accountId, uri);
    libjami::acceptTrustRequest(toCppString(accountId), toCppString(uri));
}

- (void)discardTrustRequest:(NSString *)accountId uri:(NSString *)uri {
    NSLog(@"[JamiBridge] discardTrustRequest: %@ uri: %@", accountId, uri);
    libjami::discardTrustRequest(toCppString(accountId), toCppString(uri));
}

- (void)sendTrustRequest:(NSString *)accountId uri:(NSString *)uri payload:(NSData *)payload {
    FILE_LOG_I("JamiBridge", @"sendTrustRequest: accountId=%@ uri=%@ payload=%lu bytes",
               accountId, uri, (unsigned long)payload.length);
    const uint8_t *bytes = static_cast<const uint8_t *>(payload.bytes);
    std::vector<uint8_t> data(bytes, bytes + payload.length);
    libjami::sendTrustRequest(toCppString(accountId), toCppString(uri), data);
}

- (NSArray<JBTrustRequest *> *)getTrustRequests:(NSString *)accountId {
    auto requests = libjami::getTrustRequests(toCppString(accountId));
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:requests.size()];

    for (const auto& reqMap : requests) {
        JBTrustRequest *request = [[JBTrustRequest alloc] init];
        request.from = toNSString(reqMap.count(Account::TrustRequest::FROM) ? reqMap.at(Account::TrustRequest::FROM) : "");
        request.conversationId = toNSString(reqMap.count(Account::TrustRequest::CONVERSATIONID) ? reqMap.at(Account::TrustRequest::CONVERSATIONID) : "");
        if (reqMap.count(Account::TrustRequest::RECEIVED)) {
            request.received = std::stoll(reqMap.at(Account::TrustRequest::RECEIVED));
        }
        [result addObject:request];
    }

    return [result copy];
}

// =============================================================================
// Conversation History
// =============================================================================

- (uint32_t)countInteractions:(NSString *)accountId
               conversationId:(NSString *)conversationId
                         toId:(NSString *)toId
                       fromId:(NSString *)fromId
                    authorUri:(NSString *)authorUri {
    return libjami::countInteractions(toCppString(accountId),
                                      toCppString(conversationId),
                                      toCppString(toId),
                                      toCppString(fromId),
                                      toCppString(authorUri));
}

- (void)clearCache:(NSString *)accountId conversationId:(NSString *)conversationId {
    FILE_LOG_I("JamiBridge", @"clearCache: conversationId=%@", conversationId);
    libjami::clearCache(toCppString(accountId), toCppString(conversationId));
}

// =============================================================================
// Certificate Management
// =============================================================================

- (NSArray<NSString *> *)getPinnedCertificates:(NSString *)accountId {
    return toNSArray(libjami::getPinnedCertificates(toCppString(accountId)));
}

- (NSArray<NSString *> *)getCertificatesByStatus:(NSString *)accountId
                                          status:(NSString *)status {
    return toNSArray(libjami::getCertificatesByStatus(toCppString(accountId),
                                                      toCppString(status)));
}

- (NSDictionary<NSString *, NSString *> *)getCertificateDetails:(NSString *)accountId
                                                         certId:(NSString *)certId {
    return toNSDictionary(libjami::getCertificateDetails(toCppString(accountId),
                                                         toCppString(certId)));
}

- (NSDictionary<NSString *, NSString *> *)validateCertificate:(NSString *)accountId
                                                       certId:(NSString *)certId {
    return toNSDictionary(libjami::validateCertificate(toCppString(accountId),
                                                       toCppString(certId)));
}

- (NSArray<NSString *> *)pinCertificate:(NSString *)accountId
                            certificate:(NSData *)certificate
                                  local:(BOOL)local {
    const uint8_t *bytes = (const uint8_t *)certificate.bytes;
    std::vector<uint8_t> cert(bytes, bytes + certificate.length);
    return toNSArray(libjami::pinCertificate(toCppString(accountId), cert, local));
}

- (void)pinCertificatePath:(NSString *)accountId path:(NSString *)path {
    FILE_LOG_I("JamiBridge", @"pinCertificatePath: accountId=%@ path=%@", accountId, path);
    libjami::pinCertificatePath(toCppString(accountId), toCppString(path));
}

- (BOOL)unpinCertificate:(NSString *)accountId certId:(NSString *)certId {
    return libjami::unpinCertificate(toCppString(accountId), toCppString(certId));
}

- (uint32_t)unpinCertificatePath:(NSString *)accountId path:(NSString *)path {
    return libjami::unpinCertificatePath(toCppString(accountId), toCppString(path));
}

- (BOOL)setCertificateStatus:(NSString *)accountId
                      certId:(NSString *)certId
                      status:(NSString *)status {
    FILE_LOG_I("JamiBridge", @"setCertificateStatus: certId=%@ status=%@", certId, status);
    return libjami::setCertificateStatus(toCppString(accountId),
                                         toCppString(certId),
                                         toCppString(status));
}

- (void)subscribeBuddy:(NSString *)accountId uri:(NSString *)uri flag:(BOOL)flag {
    FILE_LOG_I("JamiBridge", @"subscribeBuddy: accountId=%@ uri=%@ flag=%d", accountId, uri, flag);
    libjami::subscribeBuddy(toCppString(accountId), toCppString(uri), flag);
    FILE_LOG_I("JamiBridge", @"subscribeBuddy: completed");
}

- (void)publishPresence:(NSString *)accountId status:(BOOL)status note:(NSString *)note {
    libjami::publish(toCppString(accountId), status, toCppString(note));
}

// =============================================================================
// Conversation Management
// =============================================================================

- (NSArray<NSString *> *)getConversations:(NSString *)accountId {
    auto conversations = libjami::getConversations(toCppString(accountId));
    return toNSArray(conversations);
}

- (NSString *)startConversation:(NSString *)accountId {
    FILE_LOG_I("JamiBridge", @"startConversation: accountId=%@", accountId);
    std::string accountIdStr = toCppString(accountId);
    FILE_LOG_I("JamiBridge", @"startConversation: calling libjami::startConversation");
    std::string conversationId = libjami::startConversation(accountIdStr);
    FILE_LOG_I("JamiBridge", @"startConversation: result=%s", conversationId.c_str());
    return toNSString(conversationId);
}

- (void)removeConversation:(NSString *)accountId conversationId:(NSString *)conversationId {
    NSLog(@"[JamiBridge] removeConversation: %@ conversationId: %@", accountId, conversationId);
    libjami::removeConversation(toCppString(accountId), toCppString(conversationId));
}

- (NSDictionary<NSString *, NSString *> *)getConversationInfo:(NSString *)accountId
                                               conversationId:(NSString *)conversationId {
    auto info = libjami::conversationInfos(toCppString(accountId), toCppString(conversationId));
    return toNSDictionary(info);
}

- (void)updateConversationInfo:(NSString *)accountId
                conversationId:(NSString *)conversationId
                          info:(NSDictionary<NSString *, NSString *> *)info {
    NSLog(@"[JamiBridge] updateConversationInfo: %@", conversationId);
    libjami::updateConversationInfos(toCppString(accountId), toCppString(conversationId), toCppMap(info));
}

- (NSArray<JBConversationMember *> *)getConversationMembers:(NSString *)accountId
                                             conversationId:(NSString *)conversationId {
    auto members = libjami::getConversationMembers(toCppString(accountId), toCppString(conversationId));
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:members.size()];

    for (const auto& memberMap : members) {
        JBConversationMember *member = [[JBConversationMember alloc] init];
        member.uri = toNSString(memberMap.count("uri") ? memberMap.at("uri") : "");

        std::string role = memberMap.count("role") ? memberMap.at("role") : "";
        if (role == "admin") {
            member.role = JBMemberRoleAdmin;
        } else if (role == "member") {
            member.role = JBMemberRoleMember;
        } else if (role == "invited") {
            member.role = JBMemberRoleInvited;
        } else if (role == "banned") {
            member.role = JBMemberRoleBanned;
        } else {
            member.role = JBMemberRoleMember;
        }

        [result addObject:member];
    }

    return [result copy];
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getConversationMemberMaps:(NSString *)accountId
                                                                conversationId:(NSString *)conversationId {
    return toNSArrayOfDictionaries(libjami::getConversationMembers(toCppString(accountId), toCppString(conversationId)));
}

- (void)addConversationMember:(NSString *)accountId
               conversationId:(NSString *)conversationId
                   contactUri:(NSString *)contactUri {
    FILE_LOG_I("JamiBridge", @"addConversationMember: accountId=%@ conversationId=%@ contactUri=%@", accountId, conversationId, contactUri);
    std::string accountIdStr = toCppString(accountId);
    std::string conversationIdStr = toCppString(conversationId);
    std::string contactUriStr = toCppString(contactUri);
    FILE_LOG_I("JamiBridge", @"addConversationMember: calling libjami::addConversationMember");
    libjami::addConversationMember(accountIdStr, conversationIdStr, contactUriStr);
    FILE_LOG_I("JamiBridge", @"addConversationMember: completed");
}

- (void)removeConversationMember:(NSString *)accountId
                  conversationId:(NSString *)conversationId
                      contactUri:(NSString *)contactUri {
    NSLog(@"[JamiBridge] removeConversationMember: %@ from %@", contactUri, conversationId);
    libjami::removeConversationMember(toCppString(accountId), toCppString(conversationId), toCppString(contactUri));
}

- (void)acceptConversationRequest:(NSString *)accountId conversationId:(NSString *)conversationId {
    NSLog(@"[JamiBridge] acceptConversationRequest: %@", conversationId);
    libjami::acceptConversationRequest(toCppString(accountId), toCppString(conversationId));
}

- (void)declineConversationRequest:(NSString *)accountId conversationId:(NSString *)conversationId {
    NSLog(@"[JamiBridge] declineConversationRequest: %@", conversationId);
    libjami::declineConversationRequest(toCppString(accountId), toCppString(conversationId));
}

- (NSArray<JBConversationRequest *> *)getConversationRequests:(NSString *)accountId {
    auto requests = libjami::getConversationRequests(toCppString(accountId));
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:requests.size()];

    for (const auto& reqMap : requests) {
        JBConversationRequest *request = [[JBConversationRequest alloc] init];
        request.conversationId = toNSString(reqMap.count("id") ? reqMap.at("id") : "");
        request.from = toNSString(reqMap.count("from") ? reqMap.at("from") : "");
        request.metadata = toNSDictionary(reqMap);
        [result addObject:request];
    }

    return [result copy];
}

// =============================================================================
// Messaging
// =============================================================================

- (NSString *)sendMessage:(NSString *)accountId
           conversationId:(NSString *)conversationId
                  message:(NSString *)message
                  replyTo:(nullable NSString *)replyTo
                     flag:(int)flag {
    NSLog(@"[JamiBridge] sendMessage to %@ flag=%d: %@", conversationId, flag, message);
    // flag 1 = edit of replyTo, 2 = reaction to replyTo; 0 = plain message or reply.
    libjami::sendMessage(toCppString(accountId),
                        toCppString(conversationId),
                        toCppString(message),
                        replyTo ? toCppString(replyTo) : "",
                        flag);
    return @"";  // Message ID comes via callback
}

- (int)loadConversationMessages:(NSString *)accountId
                 conversationId:(NSString *)conversationId
                    fromMessage:(NSString *)fromMessage
                          count:(int)count {
    NSLog(@"[JamiBridge] loadConversationMessages: %@ count: %d", conversationId, count);
    uint32_t requestId = libjami::loadConversation(toCppString(accountId),
                                                   toCppString(conversationId),
                                                   toCppString(fromMessage),
                                                   static_cast<size_t>(count));
    return static_cast<int>(requestId);
}

- (uint32_t)loadSwarmUntil:(NSString *)accountId
            conversationId:(NSString *)conversationId
               fromMessage:(NSString *)fromMessage
                 toMessage:(NSString *)toMessage {
    return libjami::loadSwarmUntil(toCppString(accountId), toCppString(conversationId),
                                   toCppString(fromMessage), toCppString(toMessage));
}

- (uint32_t)searchConversation:(NSString *)accountId
                conversationId:(NSString *)conversationId
                        author:(NSString *)author
                        lastId:(NSString *)lastId
                   regexSearch:(NSString *)regexSearch
                          type:(NSString *)type
                         after:(int64_t)after
                        before:(int64_t)before
                     maxResult:(uint32_t)maxResult
                          flag:(int32_t)flag {
    return libjami::searchConversation(toCppString(accountId), toCppString(conversationId),
                                       toCppString(author), toCppString(lastId),
                                       toCppString(regexSearch), toCppString(type),
                                       after, before, maxResult, flag);
}

- (void)setIsComposing:(NSString *)accountId
        conversationId:(NSString *)conversationId
           isComposing:(BOOL)isComposing {
    NSLog(@"[JamiBridge] setIsComposing: %@ composing: %d", conversationId, isComposing);
    libjami::setIsComposing(toCppString(accountId), toCppString(conversationId), isComposing);
}

- (void)setMessageDisplayed:(NSString *)accountId
             conversationId:(NSString *)conversationId
                  messageId:(NSString *)messageId {
    NSLog(@"[JamiBridge] setMessageDisplayed: %@ message: %@", conversationId, messageId);
    libjami::setMessageDisplayed(toCppString(accountId), toCppString(conversationId), toCppString(messageId), 3);
}

- (uint64_t)sendAccountTextMessage:(NSString *)accountId
                    conversationId:(NSString *)conversationId
                          messages:(NSDictionary<NSString *, NSString *> *)messages
                              flag:(int)flag {
    NSLog(@"[JamiBridge] sendAccountTextMessage to %@", conversationId);
    std::map<std::string, std::string> cppMessages;
    for (NSString *key in messages) {
        cppMessages[toCppString(key)] = toCppString(messages[key]);
    }
    return libjami::sendAccountTextMessage(toCppString(accountId), toCppString(conversationId), cppMessages, flag);
}

- (NSDictionary<NSString *, NSString *> *)getConversationPreferences:(NSString *)accountId
                                                       conversationId:(NSString *)conversationId {
    auto prefs = libjami::getConversationPreferences(toCppString(accountId), toCppString(conversationId));
    return toNSDictionary(prefs);
}

- (NSArray<NSString *> *)getConversationPermissions:(NSString *)accountId
                                     conversationId:(NSString *)conversationId {
    return toNSArray(libjami::getConversationPermissions(toCppString(accountId), toCppString(conversationId)));
}

- (void)setConversationPreferences:(NSString *)accountId
                    conversationId:(NSString *)conversationId
                             prefs:(NSDictionary<NSString *, NSString *> *)prefs {
    libjami::setConversationPreferences(toCppString(accountId), toCppString(conversationId), toCppMap(prefs));
}

// =============================================================================
// Collaborative documents
// =============================================================================

static inline NSData* toNSData(const std::vector<uint8_t>& bytes) {
    return bytes.empty() ? [NSData data] : [NSData dataWithBytes:bytes.data() length:bytes.size()];
}

static inline std::vector<uint8_t> toCppBytes(NSData* data) {
    if (!data || data.length == 0) return {};
    const uint8_t *p = static_cast<const uint8_t *>(data.bytes);
    return std::vector<uint8_t>(p, p + data.length);
}

- (NSString *)createCollaborativeDocument:(NSString *)accountId
                           conversationId:(NSString *)conversationId
                                     name:(NSString *)name
                                 mimeType:(NSString *)mimeType {
    return toNSString(libjami::createCollaborativeDocument(toCppString(accountId), toCppString(conversationId),
                                                           toCppString(name), toCppString(mimeType)));
}

- (NSData *)openCollaborativeDocument:(NSString *)accountId
                       conversationId:(NSString *)conversationId
                           documentId:(NSString *)documentId {
    return toNSData(libjami::openCollaborativeDocument(toCppString(accountId), toCppString(conversationId),
                                                       toCppString(documentId)));
}

- (void)closeCollaborativeDocument:(NSString *)accountId
                    conversationId:(NSString *)conversationId
                        documentId:(NSString *)documentId {
    libjami::closeCollaborativeDocument(toCppString(accountId), toCppString(conversationId), toCppString(documentId));
}

- (BOOL)removeCollaborativeDocument:(NSString *)accountId
                     conversationId:(NSString *)conversationId
                         documentId:(NSString *)documentId {
    return libjami::removeCollaborativeDocument(toCppString(accountId), toCppString(conversationId),
                                                toCppString(documentId));
}

- (BOOL)removeCollaborativeDocumentLocally:(NSString *)accountId
                            conversationId:(NSString *)conversationId
                                documentId:(NSString *)documentId {
    return libjami::removeCollaborativeDocumentLocally(toCppString(accountId), toCppString(conversationId),
                                                       toCppString(documentId));
}

- (void)applyCollaborativeUpdate:(NSString *)accountId
                  conversationId:(NSString *)conversationId
                      documentId:(NSString *)documentId
                          update:(NSData *)update {
    libjami::applyCollaborativeUpdate(toCppString(accountId), toCppString(conversationId),
                                      toCppString(documentId), toCppBytes(update));
}

- (NSData *)collaborativeDocumentState:(NSString *)accountId
                        conversationId:(NSString *)conversationId
                            documentId:(NSString *)documentId {
    return toNSData(libjami::collaborativeDocumentState(toCppString(accountId), toCppString(conversationId),
                                                        toCppString(documentId)));
}

- (void)setCollaborativeAwareness:(NSString *)accountId
                   conversationId:(NSString *)conversationId
                       documentId:(NSString *)documentId
                            state:(NSString *)state {
    libjami::setCollaborativeAwareness(toCppString(accountId), toCppString(conversationId),
                                       toCppString(documentId), toCppString(state));
}

- (void)setCollaborativeDocumentName:(NSString *)accountId
                      conversationId:(NSString *)conversationId
                          documentId:(NSString *)documentId
                                name:(NSString *)name {
    libjami::setCollaborativeDocumentName(toCppString(accountId), toCppString(conversationId),
                                          toCppString(documentId), toCppString(name));
}

- (NSString *)collaborativeDocumentName:(NSString *)accountId
                         conversationId:(NSString *)conversationId
                             documentId:(NSString *)documentId {
    return toNSString(libjami::collaborativeDocumentName(toCppString(accountId), toCppString(conversationId),
                                                         toCppString(documentId)));
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getCollaborativeDocuments:(NSString *)accountId
                                                                 conversationId:(NSString *)conversationId {
    return toNSArrayOfDictionaries(libjami::getCollaborativeDocuments(toCppString(accountId),
                                                                      toCppString(conversationId)));
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getCollaborativeDocumentHistory:(NSString *)accountId
                                                                       conversationId:(NSString *)conversationId
                                                                           documentId:(NSString *)documentId
                                                                                  max:(uint32_t)max {
    return toNSArrayOfDictionaries(libjami::getCollaborativeDocumentHistory(
        toCppString(accountId), toCppString(conversationId), toCppString(documentId), max));
}

- (NSData *)collaborativeDocumentStateAt:(NSString *)accountId
                          conversationId:(NSString *)conversationId
                              documentId:(NSString *)documentId
                                commitId:(NSString *)commitId {
    return toNSData(libjami::collaborativeDocumentStateAt(toCppString(accountId), toCppString(conversationId),
                                                          toCppString(documentId), toCppString(commitId)));
}

- (NSString *)addCollaborativeAttachment:(NSString *)accountId
                          conversationId:(NSString *)conversationId
                              documentId:(NSString *)documentId
                                    data:(NSData *)data {
    return toNSString(libjami::addCollaborativeAttachment(toCppString(accountId), toCppString(conversationId),
                                                          toCppString(documentId), toCppBytes(data)));
}

- (NSData *)collaborativeAttachment:(NSString *)accountId
                     conversationId:(NSString *)conversationId
                         documentId:(NSString *)documentId
                       attachmentId:(NSString *)attachmentId {
    return toNSData(libjami::collaborativeAttachment(toCppString(accountId), toCppString(conversationId),
                                                     toCppString(documentId), toCppString(attachmentId)));
}

// =============================================================================
// Calls
// =============================================================================

- (NSString *)placeCall:(NSString *)accountId uri:(NSString *)uri withVideo:(BOOL)withVideo {
    NSLog(@"[JamiBridge] placeCall to %@ video: %d", uri, withVideo);

    std::vector<std::map<std::string, std::string>> mediaList;

    // Labels must be the ones the app's media list uses (Media.DEFAULT_AUDIO/VIDEO):
    // the daemon matches a later requestMediaChange to existing streams by label and
    // never changes a matched stream's type. Unlabelled streams made turning video on
    // add a second audio stream, misaligning streams and SDP slots, and the daemon
    // aborted in SIPCall::configureRtpSession (TestFlight build 38, 2026-11-11).
    std::map<std::string, std::string> audio;
    audio["MEDIA_TYPE"] = "MEDIA_TYPE_AUDIO";
    audio["LABEL"] = "audio_0";
    audio["ENABLED"] = "true";
    audio["MUTED"] = "false";
    audio["SOURCE"] = "";
    mediaList.push_back(audio);

    // Video media (optional). Empty source: the daemon uses its default device, the
    // camera IOSCameraService registered. "camera://0" named an Android camera.
    if (withVideo) {
        std::map<std::string, std::string> video;
        video["MEDIA_TYPE"] = "MEDIA_TYPE_VIDEO";
        video["LABEL"] = "video_0";
        video["ENABLED"] = "true";
        video["MUTED"] = "false";
        video["SOURCE"] = "";
        mediaList.push_back(video);
    }

    std::string callId = libjami::placeCallWithMedia(toCppString(accountId), toCppString(uri), mediaList);
    return toNSString(callId);
}

- (void)acceptCall:(NSString *)accountId callId:(NSString *)callId withVideo:(BOOL)withVideo {
    NSLog(@"[JamiBridge] acceptCall: %@ video: %d", callId, withVideo);

    std::vector<std::map<std::string, std::string>> mediaList;

    // Same labels and source as placeCall, for the same reason. For an incoming call the
    // daemon names the offered streams audio_0 / video_0 by position (Sdp media parsing).
    std::map<std::string, std::string> audio;
    audio["MEDIA_TYPE"] = "MEDIA_TYPE_AUDIO";
    audio["LABEL"] = "audio_0";
    audio["ENABLED"] = "true";
    audio["MUTED"] = "false";
    mediaList.push_back(audio);

    if (withVideo) {
        std::map<std::string, std::string> video;
        video["MEDIA_TYPE"] = "MEDIA_TYPE_VIDEO";
        video["LABEL"] = "video_0";
        video["ENABLED"] = "true";
        video["MUTED"] = "false";
        video["SOURCE"] = "";
        mediaList.push_back(video);
    }

    libjami::acceptWithMedia(toCppString(accountId), toCppString(callId), mediaList);
}

- (void)refuseCall:(NSString *)accountId callId:(NSString *)callId {
    NSLog(@"[JamiBridge] refuseCall: %@", callId);
    libjami::refuse(toCppString(accountId), toCppString(callId));
}

- (void)hangUp:(NSString *)accountId callId:(NSString *)callId {
    NSLog(@"[JamiBridge] hangUp: %@", callId);
    libjami::hangUp(toCppString(accountId), toCppString(callId));
}

- (void)holdCall:(NSString *)accountId callId:(NSString *)callId {
    NSLog(@"[JamiBridge] holdCall: %@", callId);
    libjami::hold(toCppString(accountId), toCppString(callId));
}

- (void)unholdCall:(NSString *)accountId callId:(NSString *)callId {
    NSLog(@"[JamiBridge] unholdCall: %@", callId);
    libjami::resume(toCppString(accountId), toCppString(callId));
}

- (void)muteAudio:(NSString *)accountId callId:(NSString *)callId muted:(BOOL)muted {
    NSLog(@"[JamiBridge] muteAudio: %@ muted: %d", callId, muted);
    libjami::muteLocalMedia(toCppString(accountId), toCppString(callId), "MEDIA_TYPE_AUDIO", muted);
}

- (void)muteVideo:(NSString *)accountId callId:(NSString *)callId muted:(BOOL)muted {
    NSLog(@"[JamiBridge] muteVideo: %@ muted: %d", callId, muted);
    libjami::muteLocalMedia(toCppString(accountId), toCppString(callId), "MEDIA_TYPE_VIDEO", muted);
}

- (NSDictionary<NSString *, NSString *> *)getCallDetails:(NSString *)accountId callId:(NSString *)callId {
    auto details = libjami::getCallDetails(toCppString(accountId), toCppString(callId));
    return toNSDictionary(details);
}

- (NSArray<NSString *> *)getActiveCalls:(NSString *)accountId {
    auto calls = libjami::getCallList(toCppString(accountId));
    return toNSArray(calls);
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getConversationActiveCalls:(NSString *)accountId
                                                                conversationId:(NSString *)conversationId {
    return toNSArrayOfDictionaries(libjami::getActiveCalls(toCppString(accountId),
                                                           toCppString(conversationId)));
}

- (BOOL)toggleRecording:(NSString *)accountId callId:(NSString *)callId {
    return libjami::toggleRecording(toCppString(accountId), toCppString(callId));
}

- (BOOL)isRecording:(NSString *)accountId callId:(NSString *)callId {
    return libjami::getIsRecording(toCppString(accountId), toCppString(callId));
}

- (void)sendTextMessage:(NSString *)accountId callId:(NSString *)callId
               messages:(NSDictionary<NSString *, NSString *> *)messages
                   from:(NSString *)from isMixed:(BOOL)isMixed {
    libjami::sendTextMessage(toCppString(accountId), toCppString(callId),
                              toCppMap(messages), toCppString(from), isMixed);
}

- (BOOL)addMainParticipant:(NSString *)accountId conferenceId:(NSString *)conferenceId {
    return libjami::addMainParticipant(toCppString(accountId), toCppString(conferenceId));
}

- (BOOL)detachParticipant:(NSString *)accountId callId:(NSString *)callId {
    return libjami::detachParticipant(toCppString(accountId), toCppString(callId));
}

- (BOOL)transfer:(NSString *)accountId callId:(NSString *)callId to:(NSString *)to {
    return libjami::transfer(toCppString(accountId), toCppString(callId), toCppString(to));
}

- (BOOL)attendedTransfer:(NSString *)accountId callId:(NSString *)callId targetId:(NSString *)targetId {
    return libjami::attendedTransfer(toCppString(accountId), toCppString(callId), toCppString(targetId));
}

- (void)playDtmf:(NSString *)key {
    libjami::playDTMF(toCppString(key));
}

- (void)muteCapture:(BOOL)muted {
    libjami::muteCapture(muted);
}

- (BOOL)isCaptureMuted {
    return libjami::isCaptureMuted();
}

- (NSString *)recordPath {
    return toNSString(libjami::getRecordPath());
}

- (void)setRecordPathValue:(NSString *)path {
    NSLog(@"[JamiBridge] setRecordPath: %@", path);
    libjami::setRecordPath(toCppString(path));
}

- (int32_t)historyLimit {
    return libjami::getHistoryLimit();
}

- (void)setHistoryLimitDays:(int32_t)days {
    NSLog(@"[JamiBridge] setHistoryLimit: %d", days);
    libjami::setHistoryLimit(days);
}

- (int32_t)ringingTimeout {
    return libjami::getRingingTimeout();
}

- (void)setRingingTimeoutSeconds:(int32_t)seconds {
    NSLog(@"[JamiBridge] setRingingTimeout: %d", seconds);
    libjami::setRingingTimeout(seconds);
}

- (void)monitorDaemon:(BOOL)continuous {
    NSLog(@"[JamiBridge] monitor: %d", continuous);
    // Always continuous: a one-shot monitor(false) dumps the daemon's state and then switches
    // its log stream off, which would silently end the debug log initDaemon started.
    libjami::monitor(true);
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)connectionList:(NSString *)accountId
                                                     conversationId:(NSString *)conversationId {
    return toNSArrayOfDictionaries(libjami::getConnectionList(toCppString(accountId),
                                                              toCppString(conversationId)));
}

- (void)setNoiseSuppression:(BOOL)enabled {
    libjami::setNoiseSuppressState(enabled ? "enabled" : "disabled");
}

- (void)setEchoCancellation:(BOOL)enabled {
    libjami::setEchoCancellationState(enabled ? "enabled" : "disabled");
}

- (NSString *)noiseSuppressState {
    return toNSString(libjami::getNoiseSuppressState());
}

- (void)setAgcState:(BOOL)enabled {
    libjami::setAgcState(enabled);
}

- (void)setAudioMeterState:(NSString *)audioId state:(BOOL)state {
    libjami::setAudioMeterState(toCppString(audioId), state);
}

- (void)setPushNotificationToken:(NSString *)token {
    libjami::setPushNotificationToken(toCppString(token));
}

- (void)setPushNotificationTopic:(NSString *)topic {
    libjami::setPushNotificationTopic(toCppString(topic));
}

- (void)setPushNotificationConfig:(NSDictionary<NSString *, NSString *> *)config {
    std::map<std::string, std::string> cfg;
    for (NSString *key in config) {
        cfg[toCppString(key)] = toCppString(config[key]);
    }
    libjami::setPushNotificationConfig(cfg);
}

- (void)pushNotificationReceived:(NSString *)from data:(NSDictionary<NSString *, NSString *> *)data {
    std::map<std::string, std::string> payload;
    for (NSString *key in data) {
        payload[toCppString(key)] = toCppString(data[key]);
    }
    libjami::pushNotificationReceived(toCppString(from), payload);
}

- (void)muteRingtone:(BOOL)muted {
    libjami::muteRingtone(muted);
}

- (BOOL)requestMediaChange:(NSString *)accountId
                    callId:(NSString *)callId
                 mediaList:(NSArray<NSDictionary<NSString *, NSString *> *> *)mediaList {
    std::vector<std::map<std::string, std::string>> cppMedia;
    for (NSDictionary *dict in mediaList) {
        cppMedia.push_back(toCppMap(dict));
    }
    return libjami::requestMediaChange(toCppString(accountId), toCppString(callId), cppMedia);
}

- (BOOL)answerMediaChangeRequest:(NSString *)accountId
                          callId:(NSString *)callId
                       mediaList:(NSArray<NSDictionary<NSString *, NSString *> *> *)mediaList {
    std::vector<std::map<std::string, std::string>> cppMedia;
    for (NSDictionary *dict in mediaList) {
        cppMedia.push_back(toCppMap(dict));
    }
    return libjami::answerMediaChangeRequest(toCppString(accountId), toCppString(callId), cppMedia);
}

- (void)switchCamera {
    NSLog(@"[JamiBridge] switchCamera");
    // iOS camera switching is handled at the application level
    // This would need to be implemented using iOS AVFoundation
}

- (void)switchAudioOutputUseSpeaker:(BOOL)useSpeaker {
    NSLog(@"[JamiBridge] switchAudioOutput speaker: %d", useSpeaker);
    // iOS audio routing is handled at the application level
    // This would need to be implemented using iOS AVAudioSession
}

// =============================================================================
// Conference Calls
// =============================================================================

- (NSString *)createConference:(NSString *)accountId
               participantUris:(NSArray<NSString *> *)participantUris {
    NSLog(@"[JamiBridge] createConference with %lu participants", (unsigned long)participantUris.count);
    libjami::createConfFromParticipantList(toCppString(accountId), toCppVector(participantUris));
    return @"";  // Conference ID comes via callback
}

- (void)joinParticipant:(NSString *)accountId
                 callId:(NSString *)callId
              accountId2:(NSString *)accountId2
                 callId2:(NSString *)callId2 {
    NSLog(@"[JamiBridge] joinParticipant: %@ with %@", callId, callId2);
    libjami::joinParticipant(toCppString(accountId), toCppString(callId),
                            toCppString(accountId2), toCppString(callId2));
}

- (void)addParticipantToConference:(NSString *)accountId
                            callId:(NSString *)callId
               conferenceAccountId:(NSString *)conferenceAccountId
                      conferenceId:(NSString *)conferenceId {
    NSLog(@"[JamiBridge] addParticipantToConference: %@ conference: %@", callId, conferenceId);
    libjami::addParticipant(toCppString(accountId), toCppString(callId),
                           toCppString(conferenceAccountId), toCppString(conferenceId));
}

- (void)createConfFromParticipantList:(NSString *)accountId
                         participants:(NSArray<NSString *> *)participants {
    libjami::createConfFromParticipantList(toCppString(accountId), toCppVector(participants));
}

- (void)hangUpConference:(NSString *)accountId conferenceId:(NSString *)conferenceId {
    NSLog(@"[JamiBridge] hangUpConference: %@", conferenceId);
    libjami::hangUpConference(toCppString(accountId), toCppString(conferenceId));
}

- (NSDictionary<NSString *, NSString *> *)getConferenceDetails:(NSString *)accountId
                                                  conferenceId:(NSString *)conferenceId {
    auto details = libjami::getConferenceDetails(toCppString(accountId), toCppString(conferenceId));
    return toNSDictionary(details);
}

- (NSArray<NSString *> *)getConferenceParticipants:(NSString *)accountId
                                      conferenceId:(NSString *)conferenceId {
    auto participants = libjami::getParticipantList(toCppString(accountId), toCppString(conferenceId));
    return toNSArray(participants);
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getConferenceInfos:(NSString *)accountId
                                                           conferenceId:(NSString *)conferenceId {
    auto infos = libjami::getConferenceInfos(toCppString(accountId), toCppString(conferenceId));
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:infos.size()];
    for (const auto& info : infos) {
        [result addObject:toNSDictionary(info)];
    }
    return [result copy];
}

- (void)setConferenceLayout:(NSString *)accountId
               conferenceId:(NSString *)conferenceId
                     layout:(JBConferenceLayout)layout {
    NSLog(@"[JamiBridge] setConferenceLayout: %@ layout: %ld", conferenceId, (long)layout);
    libjami::setConferenceLayout(toCppString(accountId), toCppString(conferenceId), static_cast<uint32_t>(layout));
}

- (void)muteConferenceParticipant:(NSString *)accountId
                     conferenceId:(NSString *)conferenceId
                   participantUri:(NSString *)participantUri
                            muted:(BOOL)muted {
    NSLog(@"[JamiBridge] muteConferenceParticipant: %@ muted: %d", participantUri, muted);
    libjami::muteParticipant(toCppString(accountId), toCppString(conferenceId),
                            toCppString(participantUri), muted);
}

- (void)hangUpConferenceParticipant:(NSString *)accountId
                       conferenceId:(NSString *)conferenceId
                     participantUri:(NSString *)participantUri
                           deviceId:(NSString *)deviceId {
    NSLog(@"[JamiBridge] hangUpConferenceParticipant: %@", participantUri);
    libjami::hangupParticipant(toCppString(accountId), toCppString(conferenceId),
                              toCppString(participantUri), toCppString(deviceId));
}

- (void)muteParticipantStream:(NSString *)accountId
                 conferenceId:(NSString *)conferenceId
               participantUri:(NSString *)participantUri
                     deviceId:(NSString *)deviceId
                     streamId:(NSString *)streamId
                        muted:(BOOL)muted {
    NSLog(@"[JamiBridge] muteParticipantStream: %@ device: %@ muted: %d", participantUri, deviceId, muted);
    libjami::muteStream(toCppString(accountId), toCppString(conferenceId),
                        toCppString(participantUri), toCppString(deviceId),
                        toCppString(streamId), muted);
}

- (void)setActiveParticipantStream:(NSString *)accountId
                      conferenceId:(NSString *)conferenceId
                    participantUri:(NSString *)participantUri
                          deviceId:(NSString *)deviceId
                          streamId:(NSString *)streamId
                            active:(BOOL)active {
    NSLog(@"[JamiBridge] setActiveParticipantStream: %@ stream: %@ active: %d", participantUri, streamId, active);
    libjami::setActiveStream(toCppString(accountId), toCppString(conferenceId),
                             toCppString(participantUri), toCppString(deviceId),
                             toCppString(streamId), active);
}

- (void)raiseParticipantHand:(NSString *)accountId
                conferenceId:(NSString *)conferenceId
              participantUri:(NSString *)participantUri
                    deviceId:(NSString *)deviceId
                     raised:(BOOL)raised {
    NSLog(@"[JamiBridge] raiseParticipantHand: %@ raised: %d", participantUri, raised);
    libjami::raiseHand(toCppString(accountId), toCppString(conferenceId),
                       toCppString(participantUri), toCppString(deviceId), raised);
}

- (void)setParticipantModerator:(NSString *)accountId
                   conferenceId:(NSString *)conferenceId
                 participantUri:(NSString *)participantUri
                      moderator:(BOOL)moderator {
    NSLog(@"[JamiBridge] setParticipantModerator: %@ moderator: %d", participantUri, moderator);
    libjami::setModerator(toCppString(accountId), toCppString(conferenceId),
                          toCppString(participantUri), moderator);
}

- (BOOL)holdConference:(NSString *)accountId conferenceId:(NSString *)conferenceId {
    NSLog(@"[JamiBridge] holdConference: %@", conferenceId);
    return libjami::holdConference(toCppString(accountId), toCppString(conferenceId));
}

- (BOOL)unholdConference:(NSString *)accountId conferenceId:(NSString *)conferenceId {
    NSLog(@"[JamiBridge] unholdConference: %@", conferenceId);
    return libjami::resumeConference(toCppString(accountId), toCppString(conferenceId));
}

- (BOOL)resumeConference:(NSString *)accountId conferenceId:(NSString *)conferenceId {
    NSLog(@"[JamiBridge] resumeConference: %@", conferenceId);
    return libjami::resumeConference(toCppString(accountId), toCppString(conferenceId));
}

- (void)setActiveParticipant:(NSString *)accountId conferenceId:(NSString *)conferenceId callId:(NSString *)callId {
    NSLog(@"[JamiBridge] setActiveParticipant: conf=%@ call=%@", conferenceId, callId);
    libjami::setActiveParticipant(toCppString(accountId), toCppString(conferenceId), toCppString(callId));
}

// =============================================================================
// File Transfer
// =============================================================================

- (void)sendFile:(NSString *)accountId
  conversationId:(NSString *)conversationId
        filePath:(NSString *)filePath
     displayName:(NSString *)displayName
          parent:(NSString *)parent {
    NSLog(@"[JamiBridge] sendFile: %@ name: %@ parent: %@", filePath, displayName, parent);
    // libjami::sendFile commits a data-transfer interaction into the swarm. (This used to
    // send the text "file://<path>" with sendMessage, which arrived as a plain text message
    // and never transferred the file.)
    libjami::sendFile(toCppString(accountId), toCppString(conversationId),
                      toCppString(filePath), toCppString(displayName), toCppString(parent));
}

- (void)acceptFileTransfer:(NSString *)accountId
            conversationId:(NSString *)conversationId
             interactionId:(NSString *)interactionId
                    fileId:(NSString *)fileId
           destinationPath:(NSString *)destinationPath {
    NSLog(@"[JamiBridge] acceptFileTransfer: account=%@ conv=%@ interaction=%@ fileId=%@ dest=%@",
          accountId, conversationId, interactionId, fileId, destinationPath);
    bool result = libjami::downloadFile(toCppString(accountId),
                                        toCppString(conversationId),
                                        toCppString(interactionId),
                                        toCppString(fileId),
                                        toCppString(destinationPath));
    NSLog(@"[JamiBridge] downloadFile returned: %@", result ? @"true" : @"false");
}

- (void)cancelFileTransfer:(NSString *)accountId
            conversationId:(NSString *)conversationId
                    fileId:(NSString *)fileId {
    NSLog(@"[JamiBridge] cancelFileTransfer: %@", fileId);
    libjami::cancelDataTransfer(toCppString(accountId),
                                toCppString(conversationId),
                                toCppString(fileId));
}

- (nullable JBFileTransferInfo *)getFileTransferInfo:(NSString *)accountId
                                      conversationId:(NSString *)conversationId
                                              fileId:(NSString *)fileId {
    std::string path;
    int64_t total = 0;
    int64_t progress = 0;
    libjami::DataTransferError err = libjami::fileTransferInfo(toCppString(accountId),
                                                               toCppString(conversationId),
                                                               toCppString(fileId),
                                                               path, total, progress);
    if (err != libjami::DataTransferError::success) {
        return nil;
    }
    JBFileTransferInfo *info = [[JBFileTransferInfo alloc] init];
    info.fileId = fileId;
    info.path = toNSString(path);
    info.displayName = [toNSString(path) lastPathComponent];
    info.totalSize = total;
    info.progress = progress;
    info.bytesPerSecond = 0;
    info.author = @"";
    info.flags = 0;
    return info;
}

// =============================================================================
// Video
// =============================================================================

- (NSArray<NSString *> *)getVideoDevices {
    // On iOS, video devices are handled by AVFoundation
    return @[@"camera://0", @"camera://1"];
}

- (NSString *)getCurrentVideoDevice {
    return @"camera://0";
}

- (void)setVideoDevice:(NSString *)deviceId {
    NSLog(@"[JamiBridge] setVideoDevice: %@", deviceId);
}

- (void)startVideo {
    NSLog(@"[JamiBridge] startVideo");
}

- (void)stopVideo {
    NSLog(@"[JamiBridge] stopVideo");
}

- (void)setDefaultVideoDevice:(NSString *)deviceId {
    libjami::setDefaultDevice(toCppString(deviceId));
}

- (void)setDeviceOrientation:(NSString *)deviceId angle:(int)angle {
    libjami::setDeviceOrientation(toCppString(deviceId), angle);
}

- (void)applyVideoSettings:(NSString *)deviceId settings:(NSDictionary<NSString *, NSString *> *)settings {
    libjami::applySettings(toCppString(deviceId), toCppMap(settings));
}

- (BOOL)switchVideoInput:(NSString *)accountId callId:(NSString *)callId uri:(NSString *)uri {
    return libjami::switchInput(toCppString(accountId), toCppString(callId), toCppString(uri));
}

// addVideoDevice/removeVideoDevice exist only in the Android and iOS daemon builds; on macOS
// the daemon enumerates AVFoundation cameras itself.
- (void)addVideoDevice:(NSString *)node {
#if TARGET_OS_IOS
    libjami::addVideoDevice(toCppString(node));
#endif
}

- (void)removeVideoDevice:(NSString *)node {
#if TARGET_OS_IOS
    libjami::removeVideoDevice(toCppString(node));
#endif
}

- (void)addVideoDevice:(NSString *)node width:(int)width height:(int)height rate:(int)rate {
#if TARGET_OS_IOS
    // Same descriptor shape as jami-client-ios CameraCapturer.deviceInfo. The daemon's
    // iOS device only uses "format" to pick a name; capture is always NV12.
    std::vector<std::map<std::string, std::string>> devInfo {{
        {"format", "BGRA"},
        {"width", std::to_string(width)},
        {"height", std::to_string(height)},
        {"rate", std::to_string(rate)},
    }};
    libjami::addVideoDevice(toCppString(node), devInfo);
#endif
}

- (void)writeOutgoingFrame:(CVImageBufferRef)image
                     angle:(int)angle
              videoInputId:(NSString *)videoInputId {
#if TARGET_OS_IOS
    if (!image) return;
    const std::string inputId = toCppString(videoInputId);
    auto* frame = libjami::getNewFrame(inputId);
    if (!frame) return; // the daemon is not capturing from this input (yet)
    jbvideo::configureFrame(frame->pointer(), image, angle);
    libjami::publishFrame(inputId);
#endif
}

- (BOOL)registerSinkTarget:(NSString *)sinkId width:(int)width height:(int)height {
#if TARGET_OS_IOS || TARGET_OS_OSX
    const std::string id = toCppString(sinkId);
    std::lock_guard<std::mutex> lifecycle(jbvideo::lifecycleMutex);
    if (jbvideo::findRenderer(id)) return YES;

    auto renderer = std::make_shared<jbvideo::Renderer>(width, height);
    {
        std::lock_guard<std::mutex> lock(jbvideo::renderersMutex);
        auto pending = jbvideo::pendingLayers.find(id);
        if (pending != jbvideo::pendingLayers.end()) {
            renderer->setLayer(pending->second);
            jbvideo::pendingLayers.erase(pending);
        }
        jbvideo::renderers.emplace(id, renderer);
    }
    libjami::SinkTarget target;
    target.push = [renderer](libjami::FrameBuffer frame) { renderer->push(std::move(frame)); };
    if (!libjami::registerSinkTarget(id, std::move(target))) {
        std::lock_guard<std::mutex> lock(jbvideo::renderersMutex);
        jbvideo::renderers.erase(id);
        FILE_LOG_W("Video", @"registerSinkTarget: daemon has no sink %@", sinkId);
        return NO;
    }
    FILE_LOG_D("Video", @"registerSinkTarget: %@ (%dx%d)", sinkId, width, height);
    return YES;
#else
    return NO;
#endif
}

- (void)removeSinkTarget:(NSString *)sinkId {
#if TARGET_OS_IOS || TARGET_OS_OSX
    const std::string id = toCppString(sinkId);
    std::lock_guard<std::mutex> lifecycle(jbvideo::lifecycleMutex);
    {
        std::lock_guard<std::mutex> lock(jbvideo::renderersMutex);
        jbvideo::pendingLayers.erase(id);
    }
    if (!jbvideo::findRenderer(id)) return;
    // The sink takes its own lock both here and around every push, so once this
    // returns no frame for it is in flight and none can start.
    libjami::registerSinkTarget(id, libjami::SinkTarget {});
    std::lock_guard<std::mutex> lock(jbvideo::renderersMutex);
    jbvideo::renderers.erase(id);
#endif
}

- (void)attachDisplayLayer:(nullable AVSampleBufferDisplayLayer *)layer toSink:(NSString *)sinkId {
#if TARGET_OS_IOS || TARGET_OS_OSX
    const std::string id = toCppString(sinkId);
    std::lock_guard<std::mutex> lock(jbvideo::renderersMutex);
    auto it = jbvideo::renderers.find(id);
    if (it != jbvideo::renderers.end()) {
        it->second->setLayer(layer);
    } else if (layer) {
        // The surface can exist before the daemon announces the stream.
        jbvideo::pendingLayers[id] = layer;
    } else {
        jbvideo::pendingLayers.erase(id);
    }
#endif
}

- (nullable CVPixelBufferRef)copyFrameForSink:(NSString *)sinkId
                                     newerThan:(int64_t)sequence
                                      sequence:(int64_t *)outSequence
                                      rotation:(int *)outRotation {
    *outSequence = sequence;
    *outRotation = 0;
#if TARGET_OS_OSX
    if (auto renderer = jbvideo::findRenderer(toCppString(sinkId))) {
        return renderer->copyLatest(sequence, outSequence, outRotation);
    }
#endif
    return NULL;
}

- (CGSize)renderSizeForSink:(NSString *)sinkId {
#if TARGET_OS_IOS || TARGET_OS_OSX
    if (auto renderer = jbvideo::findRenderer(toCppString(sinkId))) return renderer->size();
#endif
    return CGSizeZero;
}

+ (void)layoutDisplayLayer:(AVSampleBufferDisplayLayer *)layer {
#if TARGET_OS_IOS || TARGET_OS_OSX
    jbvideo::layoutDisplayLayer(layer);
#endif
}

// =============================================================================
// Audio Settings
// =============================================================================

- (NSArray<NSString *> *)getAudioOutputDevices {
    auto devices = libjami::getAudioOutputDeviceList();
    return toNSArray(devices);
}

- (NSArray<NSString *> *)getAudioInputDevices {
    auto devices = libjami::getAudioInputDeviceList();
    return toNSArray(devices);
}

- (void)setAudioOutputDevice:(int)index {
    NSLog(@"[JamiBridge] setAudioOutputDevice: %d", index);
    libjami::setAudioOutputDevice(index);
}

- (void)setAudioInputDevice:(int)index {
    NSLog(@"[JamiBridge] setAudioInputDevice: %d", index);
    libjami::setAudioInputDevice(index);
}

// =========================================================================
// Codec Management
// =========================================================================

- (NSArray<NSNumber *> *)getCodecList {
    auto codecs = libjami::getCodecList();
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:codecs.size()];
    for (unsigned codecId : codecs) {
        [result addObject:@(codecId)];
    }
    return result;
}

- (NSArray<NSNumber *> *)getActiveCodecList:(NSString *)accountId {
    auto codecs = libjami::getActiveCodecList(toCppString(accountId));
    NSMutableArray *result = [NSMutableArray arrayWithCapacity:codecs.size()];
    for (unsigned codecId : codecs) {
        [result addObject:@(codecId)];
    }
    return result;
}

- (void)setActiveCodecList:(NSString *)accountId codecList:(NSArray<NSNumber *> *)codecList {
    std::vector<unsigned> cppCodecs;
    for (NSNumber *num in codecList) {
        cppCodecs.push_back([num unsignedIntValue]);
    }
    libjami::setActiveCodecList(toCppString(accountId), cppCodecs);
}

- (NSDictionary<NSString *, NSString *> *)getCodecDetails:(NSString *)accountId codecId:(uint32_t)codecId {
    auto details = libjami::getCodecDetails(toCppString(accountId), codecId);
    return toNSDictionary(details);
}

// =========================================================================
// Extensions
// =========================================================================

- (BOOL)getPluginsEnabled { return libjami::getPluginsEnabled(); }
- (void)setPluginsEnabled:(BOOL)enabled { libjami::setPluginsEnabled(enabled); }
- (NSArray<NSString *> *)getInstalledPlugins { return toNSArray(libjami::getInstalledPlugins()); }
- (NSArray<NSString *> *)getLoadedPlugins { return toNSArray(libjami::getLoadedPlugins()); }
- (BOOL)loadPlugin:(NSString *)path { return libjami::loadPlugin(toCppString(path)); }
- (BOOL)unloadPlugin:(NSString *)path { return libjami::unloadPlugin(toCppString(path)); }

- (NSDictionary<NSString *, NSString *> *)getPluginDetails:(NSString *)path {
    return toNSDictionary(libjami::getPluginDetails(toCppString(path)));
}

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getPluginPreferences:(NSString *)path accountId:(NSString *)accountId {
    return toNSArrayOfDictionaries(libjami::getPluginPreferences(toCppString(path), toCppString(accountId)));
}

- (NSDictionary<NSString *, NSString *> *)getPluginPreferencesValues:(NSString *)path accountId:(NSString *)accountId {
    return toNSDictionary(libjami::getPluginPreferencesValues(toCppString(path), toCppString(accountId)));
}

- (BOOL)setPluginPreference:(NSString *)path accountId:(NSString *)accountId key:(NSString *)key value:(NSString *)value {
    return libjami::setPluginPreference(toCppString(path), toCppString(accountId), toCppString(key), toCppString(value));
}

- (BOOL)resetPluginPreferencesValues:(NSString *)path accountId:(NSString *)accountId {
    return libjami::resetPluginPreferencesValues(toCppString(path), toCppString(accountId));
}

- (int32_t)installPlugin:(NSString *)jplPath force:(BOOL)force {
    return libjami::installPlugin(toCppString(jplPath), force);
}

- (int32_t)uninstallPlugin:(NSString *)path { return libjami::uninstallPlugin(toCppString(path)); }
- (NSArray<NSString *> *)getChatHandlers { return toNSArray(libjami::getChatHandlers()); }

- (NSDictionary<NSString *, NSString *> *)getChatHandlerDetails:(NSString *)handlerId {
    return toNSDictionary(libjami::getChatHandlerDetails(toCppString(handlerId)));
}

- (NSArray<NSString *> *)getChatHandlerStatus:(NSString *)accountId peerId:(NSString *)peerId {
    return toNSArray(libjami::getChatHandlerStatus(toCppString(accountId), toCppString(peerId)));
}

- (void)toggleChatHandler:(NSString *)handlerId accountId:(NSString *)accountId peerId:(NSString *)peerId enabled:(BOOL)enabled {
    libjami::toggleChatHandler(toCppString(handlerId), toCppString(accountId), toCppString(peerId), enabled);
}

// =========================================================================
// File Picker
// =========================================================================

#if TARGET_OS_IOS
- (void)presentDocumentPickerWithMimeTypes:(NSArray<NSString *> *)mimeTypes
                                completion:(void (^)(NSString * _Nullable filePath))completion {
    dispatch_async(dispatch_get_main_queue(), ^{
        // Find the topmost presented view controller
        UIWindow *keyWindow = nil;
        for (UIScene *scene in UIApplication.sharedApplication.connectedScenes) {
            if ([scene isKindOfClass:[UIWindowScene class]]) {
                UIWindowScene *windowScene = (UIWindowScene *)scene;
                for (UIWindow *window in windowScene.windows) {
                    if (window.isKeyWindow) {
                        keyWindow = window;
                        break;
                    }
                }
            }
        }
        UIViewController *rootVC = keyWindow.rootViewController;
        while (rootVC.presentedViewController) {
            rootVC = rootVC.presentedViewController;
        }

        if (!rootVC) {
            FILE_LOG_E("FilePicker", @"No root view controller found");
            completion(nil);
            return;
        }

        // Build UTType list from MIME types
        NSMutableArray<UTType *> *contentTypes = [NSMutableArray array];
        for (NSString *mime in mimeTypes) {
            UTType *type = [UTType typeWithMIMEType:mime];
            if (type) [contentTypes addObject:type];
        }
        if (contentTypes.count == 0) {
            [contentTypes addObject:UTTypeData];
        }

        UIDocumentPickerViewController *picker =
            [[UIDocumentPickerViewController alloc] initForOpeningContentTypes:contentTypes];
        picker.allowsMultipleSelection = NO;

        // Use a retained helper object to serve as delegate
        JBDocumentPickerDelegate *delegate =
            [[JBDocumentPickerDelegate alloc] initWithCompletion:completion];
        picker.delegate = delegate;
        // Retain delegate for the lifetime of the picker
        objc_setAssociatedObject(picker, "delegate", delegate, OBJC_ASSOCIATION_RETAIN_NONATOMIC);

        [rootVC presentViewController:picker animated:YES completion:nil];
    });
}

- (void)presentImageCapture:(void (^)(NSString * _Nullable filePath))completion {
    dispatch_async(dispatch_get_main_queue(), ^{
        UIWindow *keyWindow = nil;
        for (UIScene *scene in UIApplication.sharedApplication.connectedScenes) {
            if ([scene isKindOfClass:[UIWindowScene class]]) {
                UIWindowScene *windowScene = (UIWindowScene *)scene;
                for (UIWindow *window in windowScene.windows) {
                    if (window.isKeyWindow) { keyWindow = window; break; }
                }
            }
        }
        UIViewController *rootVC = keyWindow.rootViewController;
        while (rootVC.presentedViewController) {
            rootVC = rootVC.presentedViewController;
        }
        if (!rootVC) { completion(nil); return; }

        if (![UIImagePickerController isSourceTypeAvailable:UIImagePickerControllerSourceTypeCamera]) {
            FILE_LOG_E("ImageCapture", @"Camera not available on this device");
            completion(nil);
            return;
        }

        UIImagePickerController *picker = [[UIImagePickerController alloc] init];
        picker.sourceType = UIImagePickerControllerSourceTypeCamera;
        picker.mediaTypes = @[@"public.image"];

        JBImagePickerDelegate *delegate = [[JBImagePickerDelegate alloc] initWithCompletion:completion];
        picker.delegate = delegate;
        objc_setAssociatedObject(picker, "delegate", delegate, OBJC_ASSOCIATION_RETAIN_NONATOMIC);

        [rootVC presentViewController:picker animated:YES completion:nil];
    });
}
#else
// macOS: the Kotlin side opens NSOpenPanel itself; these wrapper pickers are UIKit-only.
- (void)presentDocumentPickerWithMimeTypes:(NSArray<NSString *> *)mimeTypes
                                completion:(void (^)(NSString * _Nullable filePath))completion {
    completion(nil);
}

- (void)presentImageCapture:(void (^)(NSString * _Nullable filePath))completion {
    completion(nil);
}
#endif // TARGET_OS_IOS

- (void)clearLogs {
    initFileLogger();
    NSString *documentsPath =
        NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES).firstObject;
    if (!documentsPath || !g_logQueue) return;
    dispatch_sync(g_logQueue, ^{
        NSFileManager *fm = [NSFileManager defaultManager];
        for (NSString *file in [fm contentsOfDirectoryAtPath:documentsPath error:nil]) {
            NSString *path = [documentsPath stringByAppendingPathComponent:file];
            BOOL oldLog = [file hasPrefix:@"gettogether_native_"] && [file hasSuffix:@".log"]
                && ![path isEqualToString:g_logFilePath];
            if (oldLog || [file isEqualToString:@"jami_last_crash.txt"]) {
                [fm removeItemAtPath:path error:nil];
            }
        }
        [g_logFileHandle truncateFileAtOffset:0];
        g_logBytesWritten = 0;
        NSString *marker = [NSString stringWithFormat:@"[%@] Log cleared\n",
                                                      [g_logDateFormatter stringFromDate:[NSDate date]]];
        NSData *data = [marker dataUsingEncoding:NSUTF8StringEncoding];
        [g_logFileHandle writeData:data];
        g_logBytesWritten += data.length;
    });
}

- (NSString *)captureRecentLogs:(int)maxLines {
    NSArray *paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES);
    NSString *documentsPath = paths.firstObject;
    if (!documentsPath || maxLines <= 0) return @"";

    // The log rolls over files (see appendToLogFile): take the newest lines, reading back
    // through older files until maxLines are collected.
    NSMutableArray<NSString *> *collected = [NSMutableArray array];
    for (NSString *file in [nativeLogFiles(documentsPath) reverseObjectEnumerator]) {
        NSString *content = [NSString stringWithContentsOfFile:[documentsPath stringByAppendingPathComponent:file]
                                                      encoding:NSUTF8StringEncoding error:nil];
        if (!content) continue;
        NSMutableArray<NSString *> *lines = [[content componentsSeparatedByString:@"\n"] mutableCopy];
        if (lines.count > 0 && lines.lastObject.length == 0) [lines removeLastObject];
        NSUInteger need = (NSUInteger)maxLines - collected.count;
        NSArray *tail = lines.count > need ? [lines subarrayWithRange:NSMakeRange(lines.count - need, need)] : lines;
        [collected insertObjects:tail atIndexes:[NSIndexSet indexSetWithIndexesInRange:NSMakeRange(0, tail.count)]];
        if (collected.count >= (NSUInteger)maxLines) break;
    }
    return [collected componentsJoinedByString:@"\n"];
}

@end

#if TARGET_OS_IOS
// =========================================================================
// Document picker delegate helper
// =========================================================================

@implementation JBDocumentPickerDelegate {
    void (^_completion)(NSString * _Nullable);
}

- (instancetype)initWithCompletion:(void (^)(NSString * _Nullable))completion {
    self = [super init];
    if (self) { _completion = [completion copy]; }
    return self;
}

- (void)documentPicker:(UIDocumentPickerViewController *)controller
didPickDocumentsAtURLs:(NSArray<NSURL *> *)urls {
    NSURL *url = urls.firstObject;
    if (!url) { _completion(nil); return; }

    // Copy to tmp dir so the caller gets a regular file path
    [url startAccessingSecurityScopedResource];
    NSString *fileName = url.lastPathComponent ?: @"import_file";
    NSString *tmpPath = [NSTemporaryDirectory()
        stringByAppendingPathComponent:
            [NSString stringWithFormat:@"jami_import_%lld_%@",
             (long long)[[NSDate date] timeIntervalSince1970], fileName]];
    NSError *error = nil;
    [[NSFileManager defaultManager] copyItemAtPath:url.path toPath:tmpPath error:&error];
    [url stopAccessingSecurityScopedResource];

    if (error) {
        FILE_LOG_E("FilePicker", @"Copy failed: %@", error.localizedDescription);
        _completion(nil);
    } else {
        _completion(tmpPath);
    }
}

- (void)documentPickerWasCancelled:(UIDocumentPickerViewController *)controller {
    _completion(nil);
}

@end

// =========================================================================
// Image capture delegate helper
// =========================================================================

@implementation JBImagePickerDelegate {
    void (^_completion)(NSString * _Nullable);
}

- (instancetype)initWithCompletion:(void (^)(NSString * _Nullable))completion {
    self = [super init];
    if (self) { _completion = [completion copy]; }
    return self;
}

- (void)imagePickerController:(UIImagePickerController *)picker
didFinishPickingMediaWithInfo:(NSDictionary<UIImagePickerControllerInfoKey, id> *)info {
    [picker dismissViewControllerAnimated:YES completion:nil];
    UIImage *image = info[UIImagePickerControllerOriginalImage];
    if (!image) { _completion(nil); return; }

    NSString *filePath = [NSTemporaryDirectory()
        stringByAppendingPathComponent:
            [NSString stringWithFormat:@"jami_capture_%lld.jpg",
             (long long)[[NSDate date] timeIntervalSince1970]]];
    NSData *imageData = UIImageJPEGRepresentation(image, 0.9f);
    if ([imageData writeToFile:filePath atomically:YES]) {
        _completion(filePath);
    } else {
        FILE_LOG_E("ImageCapture", @"Failed to write captured image to temp file");
        _completion(nil);
    }
}

- (void)imagePickerControllerDidCancel:(UIImagePickerController *)picker {
    [picker dismissViewControllerAnimated:YES completion:nil];
    _completion(nil);
}

@end
#endif // TARGET_OS_IOS
