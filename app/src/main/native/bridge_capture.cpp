#include "bridge_capture.h"

#include "bridge_frame_buffer.h"
#include "bridge_preview.h"

#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <media/NdkImage.h>
#include <media/NdkImageReader.h>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <mutex>

struct NativeCapturer {
    AImageReader *reader = nullptr;
    ANativeWindow *window = nullptr;
    AImageReader_ImageListener listener{};
    int width = 0;
    int height = 0;
    int left = 0;
    int top = 0;
    uintptr_t generation = 0;
};

static NativeCapturer *g_capturer = nullptr;
// Setup/release can arrive from a display listener and a binder thread concurrently.
static std::mutex g_captureLifecycleMutex;
// Covers acquire -> processing/preview handoff -> local AImage_delete, not reader deletion.
static std::mutex g_captureCallbackMutex;
static uintptr_t g_nextCaptureGeneration = 0;

// 顺序同 kReleaseStageNames
enum ReleaseStage : int {
    RELEASE_IDLE = 0,
    RELEASE_WAIT_CALLBACK,
    RELEASE_DETACH_LISTENER,
    RELEASE_DRAIN_PREVIEW,
    RELEASE_DELETE_READER,
    RELEASE_BLANK_PREVIEW,
    RELEASE_FRAME_BUFFERS,
};

static constexpr const char *kReleaseStageNames[] = {
        "idle", "wait_callback", "detach_listener", "drain_preview", "delete_reader", "blank_preview",
        "frame_buffers",
};

static std::atomic<int> g_release_stage{RELEASE_IDLE};
static std::atomic<int64_t> g_release_stage_since_ms{0};

// 一帧预览正常几毫秒画完；等不到多半卡在 swap 上，再等下去会拖到 app 侧判卡重启
static constexpr int kPreviewDrainTimeoutMs = 500;

static int64_t NowMs() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

static void EnterReleaseStage(ReleaseStage stage) {
    g_release_stage_since_ms.store(NowMs(), std::memory_order_relaxed);
    g_release_stage.store(stage, std::memory_order_release);
}

static void onImageAvailable(void *context, AImageReader *reader) {
    std::lock_guard<std::mutex> callbackLock(g_captureCallbackMutex);
    // NDK may already have queued this callback when the listener is unregistered. The
    // context is an opaque generation number, never a dereferenced/freed capturer pointer.
    if (!g_capturer || g_capturer->reader != reader ||
        g_capturer->generation != reinterpret_cast<uintptr_t>(context)) {
        return;
    }

    AImage *image = nullptr;
    if (AImageReader_acquireLatestImage(reader, &image) != AMEDIA_OK || !image) {
        return;
    }

    AHardwareBuffer *hb = nullptr;
    if (AImage_getHardwareBuffer(image, &hb) == AMEDIA_OK && hb) {
        WriteHardwareBufferToFrame(hb, g_capturer->left, g_capturer->top);
    }

    bool handedOver = false;
    if (IsPreviewEnabled()) {
        handedOver = DispatchPreview(image);
    }

    if (!handedOver) {
        AImage_delete(image);
    }
}

// g_captureLifecycleMutex must be held. Never hold the callback mutex across reader deletion:
// AImageReader_delete may join the NDK callback looper, whose queued callbacks need that mutex.
static void ReleaseNativeCapturerLocked() {
    EnterReleaseStage(RELEASE_WAIT_CALLBACK);
    NativeCapturer *retiring;
    {
        std::lock_guard<std::mutex> callbackLock(g_captureCallbackMutex);
        // Taking the lock first waits for every acquired callback-local image to be released
        // or handed to the preview queue. Later queued callbacks immediately return.
        retiring = g_capturer;
        g_capturer = nullptr;
    }
    if (retiring && retiring->reader) {
        EnterReleaseStage(RELEASE_DETACH_LISTENER);
        AImageReader_setImageListener(retiring->reader, nullptr);
    }

    // Android 10 requires the preview to return even the image already popped by the renderer.
    EnterReleaseStage(RELEASE_DRAIN_PREVIEW);
    const bool previewIdle = DrainPreviewQueue(kPreviewDrainTimeoutMs);
    if (retiring) {
        if (retiring->reader && previewIdle) {
            EnterReleaseStage(RELEASE_DELETE_READER);
            AImageReader_delete(retiring->reader);
        } else if (retiring->reader) {
            // A renderer stuck in swap can still return its image. Keep the reader alive to avoid UAF.
            LOGE("ReleaseNativeCapturer: preview still rendering after %dms, leaking the reader",
                 kPreviewDrainTimeoutMs);
        }
        delete retiring;
        LOGI("NativeCapturer released");
    }
    EnterReleaseStage(RELEASE_BLANK_PREVIEW);
    BlankPreview(GetFrameCount());
    EnterReleaseStage(RELEASE_FRAME_BUFFERS);
    ReleaseFrameBuffers();
    EnterReleaseStage(RELEASE_IDLE);
}

jobject SetupNativeCapturer(JNIEnv *env, int width, int height, int gameWidth, int gameHeight) {
    if (gameWidth <= 0 || gameHeight <= 0 || gameWidth > width || gameHeight > height) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lifecycleLock(g_captureLifecycleMutex);
    ReleaseNativeCapturerLocked();
    InitFrameBuffers(gameWidth, gameHeight);

    auto *capturer = new NativeCapturer();
    capturer->width = width;
    capturer->height = height;
    capturer->left = (width - gameWidth) / 2;
    capturer->top = (height - gameHeight) / 2;

    media_status_t status = AImageReader_newWithUsage(
            width, height, AIMAGE_FORMAT_RGBA_8888,
            AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE, 5,
            &capturer->reader);
    if (status != AMEDIA_OK) {
        LOGE("AImageReader_newWithUsage failed: %d", status);
        delete capturer;
        ReleaseFrameBuffers();
        return nullptr;
    }

    status = AImageReader_getWindow(capturer->reader, &capturer->window);
    if (status != AMEDIA_OK || !capturer->window) {
        LOGE("SetupNativeCapturer: AImageReader_getWindow failed: status=%d, window=%p",
             status, capturer->window);
        AImageReader_delete(capturer->reader);
        delete capturer;
        ReleaseFrameBuffers();
        return nullptr;
    }

    {
        std::lock_guard<std::mutex> callbackLock(g_captureCallbackMutex);
        capturer->generation = ++g_nextCaptureGeneration;
        if (capturer->generation == 0) capturer->generation = ++g_nextCaptureGeneration;
        capturer->listener.context = reinterpret_cast<void *>(capturer->generation);
        capturer->listener.onImageAvailable = onImageAvailable;
        g_capturer = capturer;
    }
    status = AImageReader_setImageListener(capturer->reader, &capturer->listener);
    if (status != AMEDIA_OK) {
        LOGE("SetupNativeCapturer: AImageReader_setImageListener failed: %d", status);
        ReleaseNativeCapturerLocked();
        return nullptr;
    }
    return ANativeWindow_toSurface(env, capturer->window);
}

void ReleaseNativeCapturer() {
    std::lock_guard<std::mutex> lifecycleLock(g_captureLifecycleMutex);
    ReleaseNativeCapturerLocked();
}

std::string DescribeReleaseStage() {
    const int stage = g_release_stage.load(std::memory_order_acquire);
    // InitFrameBuffers 也会单独调 ReleaseFrameBuffers，不经收尾阶段
    const std::string buffers = DescribeFrameBufferRelease();
    if (stage == RELEASE_IDLE) {
        return buffers.empty() ? std::string() : "frame_buffers " + buffers;
    }
    char buf[96];
    snprintf(buf, sizeof(buf), "%s for %lldms", kReleaseStageNames[stage],
             static_cast<long long>(NowMs() - g_release_stage_since_ms.load(std::memory_order_relaxed)));
    std::string out(buf);
    if (!buffers.empty()) {
        out += " ";
        out += buffers;
    }
    return out;
}
