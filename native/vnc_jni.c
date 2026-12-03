/*
 * LibVNCClient 的 JNI 桥接层。
 *
 * 设计取舍：
 *  - 只支持单连接（本项目同时只有一个远程会话），上下文用全局指针。
 *  - RFB 循环跑在独立 pthread 里；Java 侧轮询状态与脏标记，
 *    避免从任意线程反向回调 Java 带来的 JNIEnv 管理复杂度。
 *  - 帧缓冲通过 nativeCopyFrame 拷进 Android Bitmap：
 *    像素格式协商为 RGB 位于低 24 位，拷贝时按 32 位字整体 OR 上 0xFF000000，
 *    一次循环同时完成拷贝与 alpha 填充。
 */
#include <jni.h>
#include <android/log.h>
#include <android/bitmap.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <stdarg.h>

#include <rfb/rfbclient.h>

#define TAG "VncJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/* 连接状态，与 Java 侧 VncClient.State 对应 */
enum {
    VNC_STATE_IDLE = 0,
    VNC_STATE_CONNECTING = 1,
    VNC_STATE_CONNECTED = 2,
    VNC_STATE_FAILED = 3,
    VNC_STATE_CLOSED = 4
};

typedef struct {
    rfbClient *client;
    pthread_t thread;
    volatile int state;
    volatile int running;
    volatile int dirty;
    int fbWidth;
    int fbHeight;
    char host[256];
    int port;
    char error[256];
    char password[256];
} VncContext;

static VncContext *g_ctx = NULL;

/* ------------------------------------------------------------ 日志重定向 */

static void vncLog(const char *format, ...) {
    va_list args;
    va_start(args, format);
    __android_log_vprint(ANDROID_LOG_INFO, "VncLib", format, args);
    va_end(args);
}

static void vncErr(const char *format, ...) {
    va_list args;
    va_start(args, format);
    __android_log_vprint(ANDROID_LOG_ERROR, "VncLib", format, args);
    va_end(args);
}

static void setError(VncContext *ctx, const char *msg) {
    if (!ctx) return;
    strncpy(ctx->error, msg, sizeof(ctx->error) - 1);
    ctx->error[sizeof(ctx->error) - 1] = '\0';
    LOGE("%s", msg);
}

/* -------------------------------------------------------------- 回调 */

static char *cbGetPassword(rfbClient *client) {
    VncContext *ctx = (VncContext *) rfbClientGetClientData(client, (void *) cbGetPassword);
    if (!ctx) ctx = g_ctx;
    if (!ctx || ctx->password[0] == '\0') {
        /* 返回空串让库走"无密码"路径；需要密码时由服务端拒绝并体现在错误里 */
        return strdup("");
    }
    return strdup(ctx->password);
}

static rfbBool cbMallocFrameBuffer(rfbClient *client) {
    VncContext *ctx = g_ctx;
    size_t bytesPerPixel = client->format.bitsPerPixel / 8;
    size_t size = (size_t) client->width * (size_t) client->height * bytesPerPixel;

    free(client->frameBuffer);
    client->frameBuffer = (uint8_t *) malloc(size);
    if (!client->frameBuffer) {
        setError(ctx, "帧缓冲分配失败");
        return FALSE;
    }
    memset(client->frameBuffer, 0, size);

    if (ctx) {
        ctx->fbWidth = client->width;
        ctx->fbHeight = client->height;
        __atomic_store_n(&ctx->dirty, 1, __ATOMIC_RELEASE);
        LOGI("framebuffer %dx%d bpp=%d", client->width, client->height,
             client->format.bitsPerPixel);
    }
    return TRUE;
}

static void cbFrameUpdate(rfbClient *client, int x, int y, int w, int h) {
    VncContext *ctx = g_ctx;
    if (ctx) __atomic_store_n(&ctx->dirty, 1, __ATOMIC_RELEASE);
}

static void cbFrameFinished(rfbClient *client) {
    VncContext *ctx = g_ctx;
    if (ctx) __atomic_store_n(&ctx->dirty, 1, __ATOMIC_RELEASE);
}

/* ------------------------------------------------------------ 网络循环 */

static void *vncThread(void *arg) {
    VncContext *ctx = (VncContext *) arg;

    rfbClientLog = vncLog;
    rfbClientErr = vncErr;

    rfbClient *client = rfbGetClient(8, 3, 4);
    if (!client) {
        setError(ctx, "无法初始化 VNC 客户端");
        ctx->state = VNC_STATE_FAILED;
        return NULL;
    }
    ctx->client = client;

    /* rfbInitClient 用 client->serverHost / serverPort 建立连接 */
    client->serverHost = strdup(ctx->host);
    client->serverPort = ctx->port;

    rfbClientSetClientData(client, (void *) cbGetPassword, ctx);
    client->GetPassword = cbGetPassword;
    client->MallocFrameBuffer = cbMallocFrameBuffer;
    client->GotFrameBufferUpdate = cbFrameUpdate;
    client->FinishedFrameBufferUpdate = cbFrameFinished;

    /*
     * 像素格式：R 在 bit0、G 在 bit8、B 在 bit16。
     * 小端存储后内存字节序为 R,G,B,X，与 Android ARGB_8888 的 R,G,B,A 一致，
     * 拷贝时只需把最高字节补成 FF。
     */
    client->format.bitsPerPixel = 32;
    client->format.depth = 24;
    client->format.bigEndian = FALSE;
    client->format.trueColour = TRUE;
    client->format.redMax = 255;
    client->format.greenMax = 255;
    client->format.blueMax = 255;
    client->format.redShift = 0;
    client->format.greenShift = 8;
    client->format.blueShift = 16;

    client->appData.encodingsString = "tight zlib hextile copyrect raw";
    client->appData.compressLevel = 6;
    client->appData.qualityLevel = 7;
    client->appData.useRemoteCursor = FALSE;

    ctx->state = VNC_STATE_CONNECTING;

    if (!rfbInitClient(client, NULL, NULL)) {
        setError(ctx, "连接失败：无法建立 VNC 会话（可能是地址、端口或网络问题）");
        ctx->state = VNC_STATE_FAILED;
        goto cleanup;
    }

    ctx->state = VNC_STATE_CONNECTED;
    LOGI("connected to %s:%d, framebuffer %dx%d",
         client->serverHost ? client->serverHost : "?", client->serverPort,
         client->width, client->height);

    if (!SendFramebufferUpdateRequest(client, 0, 0, client->width, client->height, FALSE)) {
        setError(ctx, "请求首帧失败");
        ctx->state = VNC_STATE_FAILED;
        goto cleanup;
    }

    while (__atomic_load_n(&ctx->running, __ATOMIC_ACQUIRE)) {
        int rc = WaitForMessage(client, 200000); /* 200ms */
        if (rc < 0) {
            setError(ctx, "连接中断：VNC 服务端关闭了会话");
            ctx->state = VNC_STATE_CLOSED;
            goto cleanup;
        }
        if (rc > 0) {
            if (!HandleRFBServerMessage(client)) {
                setError(ctx, "处理服务端消息失败");
                ctx->state = VNC_STATE_CLOSED;
                goto cleanup;
            }
        } else if (!client->isUpdateRectManagedByLib) {
            SendIncrementalFramebufferUpdateRequest(client);
        }
    }

    LOGI("loop stopped by request");
    ctx->state = VNC_STATE_CLOSED;

cleanup:
    if (ctx->client) {
        rfbClientCleanup(ctx->client);
        ctx->client = NULL;
    }
    return NULL;
}

/* ---------------------------------------------------------------- JNI */

JNIEXPORT jlong JNICALL
Java_com_example_rdp_VncClient_nativeCreate(JNIEnv *env, jclass cls) {
    VncContext *ctx = (VncContext *) calloc(1, sizeof(VncContext));
    if (!ctx) return 0;
    ctx->state = VNC_STATE_IDLE;
    return (jlong) (intptr_t) ctx;
}

JNIEXPORT jboolean JNICALL
Java_com_example_rdp_VncClient_nativeConnect(JNIEnv *env, jclass cls, jlong handle,
                                             jstring jhost, jint port, jstring jpassword) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx || ctx->running) return JNI_FALSE;

    const char *host = (*env)->GetStringUTFChars(env, jhost, NULL);
    const char *password = jpassword ? (*env)->GetStringUTFChars(env, jpassword, NULL) : "";
    if (!host) return JNI_FALSE;

    g_ctx = ctx;
    ctx->fbWidth = 0;
    ctx->fbHeight = 0;
    ctx->dirty = 0;
    ctx->error[0] = '\0';
    if (password && password[0]) {
        strncpy(ctx->password, password, sizeof(ctx->password) - 1);
    } else {
        ctx->password[0] = '\0';
    }
    if (password) (*env)->ReleaseStringUTFChars(env, jpassword, password);

    strncpy(ctx->host, host, sizeof(ctx->host) - 1);
    ctx->host[sizeof(ctx->host) - 1] = '\0';
    ctx->port = port;
    (*env)->ReleaseStringUTFChars(env, jhost, host);

    ctx->state = VNC_STATE_CONNECTING;
    __atomic_store_n(&ctx->running, 1, __ATOMIC_RELEASE);

    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_JOINABLE);

    int rc = pthread_create(&ctx->thread, &attr, vncThread, ctx);
    pthread_attr_destroy(&attr);
    if (rc != 0) {
        ctx->running = 0;
        ctx->state = VNC_STATE_FAILED;
        setError(ctx, "无法创建连接线程");
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_example_rdp_VncClient_nativeGetState(JNIEnv *env, jclass cls, jlong handle) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    return ctx ? ctx->state : VNC_STATE_IDLE;
}

JNIEXPORT jstring JNICALL
Java_com_example_rdp_VncClient_nativeGetError(JNIEnv *env, jclass cls, jlong handle) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx) return NULL;
    return (*env)->NewStringUTF(env, ctx->error);
}

JNIEXPORT jint JNICALL
Java_com_example_rdp_VncClient_nativeGetWidth(JNIEnv *env, jclass cls, jlong handle) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    return ctx ? ctx->fbWidth : 0;
}

JNIEXPORT jint JNICALL
Java_com_example_rdp_VncClient_nativeGetHeight(JNIEnv *env, jclass cls, jlong handle) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    return ctx ? ctx->fbHeight : 0;
}

JNIEXPORT jboolean JNICALL
Java_com_example_rdp_VncClient_nativeIsDirty(JNIEnv *env, jclass cls, jlong handle) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx) return JNI_FALSE;
    return __atomic_exchange_n(&ctx->dirty, 0, __ATOMIC_ACQ_REL) ? JNI_TRUE : JNI_FALSE;
}

/** 把当前帧拷进 Bitmap，并补齐 alpha 通道。 */
JNIEXPORT jboolean JNICALL
Java_com_example_rdp_VncClient_nativeCopyFrame(JNIEnv *env, jclass cls, jlong handle,
                                               jobject bitmap) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx || !ctx->client || !ctx->client->frameBuffer) return JNI_FALSE;

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) return JNI_FALSE;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;

    void *pixels = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) return JNI_FALSE;

    const uint32_t *src = (const uint32_t *) ctx->client->frameBuffer;
    uint32_t *dst = (uint32_t *) pixels;
    const size_t srcCount = (size_t) ctx->client->width * ctx->client->height;
    const size_t dstCount = (size_t) (info.stride / 4) * info.height;
    const size_t count = srcCount < dstCount ? srcCount : dstCount;

    /* 一次循环完成拷贝与 alpha 填充（RGBA_8888 最高字节为 A） */
    for (size_t i = 0; i < count; i++) {
        dst[i] = src[i] | 0xFF000000u;
    }

    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_rdp_VncClient_nativePointer(JNIEnv *env, jclass cls, jlong handle,
                                             jint x, jint y, jint buttonMask) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx || !ctx->client || ctx->state != VNC_STATE_CONNECTED) return JNI_FALSE;
    return SendPointerEvent(ctx->client, x, y, buttonMask) ? JNI_TRUE : JNI_FALSE;
}

/** keysym 为 X11 KeySym，与 Windows VK 不同。 */
JNIEXPORT jboolean JNICALL
Java_com_example_rdp_VncClient_nativeKey(JNIEnv *env, jclass cls, jlong handle,
                                         jint keysym, jboolean down) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx || !ctx->client || ctx->state != VNC_STATE_CONNECTED) return JNI_FALSE;
    return SendKeyEvent(ctx->client, (uint32_t) keysym, down ? TRUE : FALSE)
           ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_example_rdp_VncClient_nativeDisconnect(JNIEnv *env, jclass cls, jlong handle) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx) return;
    __atomic_store_n(&ctx->running, 0, __ATOMIC_RELEASE);
    if (ctx->thread) {
        pthread_join(ctx->thread, NULL);
        ctx->thread = 0;
    }
    ctx->state = VNC_STATE_CLOSED;
    memset(ctx->password, 0, sizeof(ctx->password));
}

JNIEXPORT void JNICALL
Java_com_example_rdp_VncClient_nativeDestroy(JNIEnv *env, jclass cls, jlong handle) {
    VncContext *ctx = (VncContext *) (intptr_t) handle;
    if (!ctx) return;
    Java_com_example_rdp_VncClient_nativeDisconnect(env, cls, handle);
    free(ctx);
    if (g_ctx == ctx) g_ctx = NULL;
}
