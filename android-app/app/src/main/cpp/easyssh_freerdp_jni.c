/*
 * EasySSH Android FreeRDP 3.x JNI Bridge
 * Licensed under the Apache License, Version 2.0.
 *
 * Connects exclusively over EasySSH's loopback SSH tunnel (127.0.0.1:<port>)
 * using prebuilt libfreerdp3.so, libfreerdp-client3.so, and libwinpr3.so.
 */

#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include <winpr/crt.h>
#include <winpr/string.h>
#include <winpr/synch.h>
#include <winpr/wtypes.h>
#include <winpr/clipboard.h>

#include <freerdp/freerdp.h>
#include <freerdp/client.h>
#include <freerdp/client/channels.h>
#include <freerdp/client/cliprdr.h>
#include <freerdp/client/cmdline.h>
#include <freerdp/client/disp.h>
#include <freerdp/channels/channels.h>
#include <freerdp/channels/cliprdr.h>
#include <freerdp/channels/disp.h>
#include <freerdp/codec/color.h>
#include <freerdp/gdi/gdi.h>
#include <freerdp/input.h>
#include <freerdp/settings.h>
#include <freerdp/version.h>

#define LOG_TAG "EasySshFreeRdp"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/* State ordinal values matching Kotlin RdConnState */
#define STATE_IDLE 0
#define STATE_CONNECTING 1
#define STATE_AUTH_REQUIRED 2
#define STATE_CONNECTED 3
#define STATE_RECONNECTING 4
#define STATE_DISCONNECTED 5
#define STATE_ERROR 6

static JavaVM* g_vm = NULL;
static jobject g_bridge_obj = NULL;
static jmethodID g_mid_state = NULL;
static jmethodID g_mid_error = NULL;
static jmethodID g_mid_alloc_bitmap = NULL;
static jmethodID g_mid_frame_updated = NULL;
static jmethodID g_mid_clipboard_rx = NULL;
static jmethodID g_mid_auth_req = NULL;
static jmethodID g_mid_cert_info = NULL;

typedef struct EasySshRdpSession {
    freerdp* instance;
    pthread_t thread;
    int thread_started;
    volatile int abort_requested;
    volatile int clipboard_enabled;
    volatile int view_only;

    pthread_mutex_t lock;
    jobject frame_bitmap; /* GlobalRef to Android Bitmap ARGB_8888 */
    int fb_w;
    int fb_h;
    int64_t frame_gen;

    CliprdrClientContext* cliprdr;
    DispClientContext* disp;
    char* local_clipboard_utf8;

    pthread_mutex_t auth_mu;
    pthread_cond_t auth_cv;
    int auth_ready;
    int auth_cancelled;
    char* auth_user;
    char* auth_pass;
    char* auth_domain;

    /* Initial connection params (copied before thread launch) */
    int port;
    char* user;
    char* pass;
    char* domain;
    int req_w;
    int req_h;
    int audio;
    int mic;
    int dynamic_resize;
    int multi_mon;
    char* drive_share_path;
    char* quality;
} EasySshRdpSession;

typedef struct EasySshRdpContext {
    rdpClientContext client;
    EasySshRdpSession* session;
} EasySshRdpContext;

static JNIEnv* get_env(int* attached) {
    JNIEnv* env = NULL;
    *attached = 0;
    if (!g_vm) return NULL;
    jint rc = (*g_vm)->GetEnv(g_vm, (void**)&env, JNI_VERSION_1_6);
    if (rc == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) == 0) {
            *attached = 1;
        } else {
            return NULL;
        }
    } else if (rc != JNI_OK) {
        return NULL;
    }
    return env;
}

static void detach_if_needed(int attached) {
    if (attached && g_vm) {
        (*g_vm)->DetachCurrentThread(g_vm);
    }
}

static void notify_state(int state) {
    if (!g_bridge_obj || !g_mid_state) return;
    int att = 0;
    JNIEnv* env = get_env(&att);
    if (!env) return;
    (*env)->CallVoidMethod(env, g_bridge_obj, g_mid_state, (jint)state);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    detach_if_needed(att);
}

static void notify_error(const char* msg) {
    if (!g_bridge_obj || !g_mid_error || !msg) return;
    int att = 0;
    JNIEnv* env = get_env(&att);
    if (!env) return;
    jstring s = (*env)->NewStringUTF(env, msg);
    if (s) {
        (*env)->CallVoidMethod(env, g_bridge_obj, g_mid_error, s);
        (*env)->DeleteLocalRef(env, s);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    detach_if_needed(att);
}

static void notify_clipboard(const char* utf8) {
    if (!g_bridge_obj || !g_mid_clipboard_rx || !utf8) return;
    int att = 0;
    JNIEnv* env = get_env(&att);
    if (!env) return;
    jstring s = (*env)->NewStringUTF(env, utf8);
    if (s) {
        (*env)->CallVoidMethod(env, g_bridge_obj, g_mid_clipboard_rx, s);
        (*env)->DeleteLocalRef(env, s);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    detach_if_needed(att);
}

static void notify_cert(const char* fp) {
    if (!g_bridge_obj || !g_mid_cert_info || !fp) return;
    int att = 0;
    JNIEnv* env = get_env(&att);
    if (!env) return;
    jstring s = (*env)->NewStringUTF(env, fp);
    if (s) {
        (*env)->CallVoidMethod(env, g_bridge_obj, g_mid_cert_info, s);
        (*env)->DeleteLocalRef(env, s);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    detach_if_needed(att);
}

static void notify_auth_req(const char* current_user) {
    if (!g_bridge_obj || !g_mid_auth_req) return;
    int att = 0;
    JNIEnv* env = get_env(&att);
    if (!env) return;
    jstring s = (*env)->NewStringUTF(env, current_user ? current_user : "");
    if (s) {
        (*env)->CallVoidMethod(env, g_bridge_obj, g_mid_auth_req, s);
        (*env)->DeleteLocalRef(env, s);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    detach_if_needed(att);
}

static void ensure_bitmap_locked(EasySshRdpSession* s, JNIEnv* env, int w, int h) {
    if (w <= 0 || h <= 0) return;
    if (s->frame_bitmap && s->fb_w == w && s->fb_h == h) return;
    if (s->frame_bitmap) {
        (*env)->DeleteGlobalRef(env, s->frame_bitmap);
        s->frame_bitmap = NULL;
    }
    if (!g_bridge_obj || !g_mid_alloc_bitmap) return;
    jobject local_bmp = (*env)->CallObjectMethod(env, g_bridge_obj, g_mid_alloc_bitmap, (jint)w, (jint)h);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return;
    }
    if (local_bmp) {
        s->frame_bitmap = (*env)->NewGlobalRef(env, local_bmp);
        (*env)->DeleteLocalRef(env, local_bmp);
        s->fb_w = w;
        s->fb_h = h;
    }
}

/* ---- FreeRDP graphics callback ---- */
static BOOL easyssh_end_paint(rdpContext* context) {
    EasySshRdpContext* ec = (EasySshRdpContext*)context;
    EasySshRdpSession* s = ec->session;
    rdpGdi* gdi = context->gdi;
    if (!s || !gdi || !gdi->primary_buffer || !gdi->primary || !gdi->primary->hdc || !gdi->primary->hdc->hwnd) {
        return TRUE;
    }
    if (gdi->primary->hdc->hwnd->invalid && gdi->primary->hdc->hwnd->invalid->null) {
        return TRUE;
    }

    int att = 0;
    JNIEnv* env = get_env(&att);
    if (!env) return TRUE;

    int w = (int)gdi->width;
    int h = (int)gdi->height;
    int64_t gen = 0;

    pthread_mutex_lock(&s->lock);
    ensure_bitmap_locked(s, env, w, h);
    if (s->frame_bitmap) {
        AndroidBitmapInfo info;
        void* pixels = NULL;
        if (AndroidBitmap_getInfo(env, s->frame_bitmap, &info) == ANDROID_BITMAP_RESULT_SUCCESS &&
            AndroidBitmap_lockPixels(env, s->frame_bitmap, &pixels) == ANDROID_BITMAP_RESULT_SUCCESS) {
            int copy_h = (int)info.height < h ? (int)info.height : h;
            uint32_t row_bytes = (uint32_t)w * 4u;
            uint32_t dst_stride = info.stride;
            uint32_t src_stride = (uint32_t)gdi->stride;
            uint32_t copy_bytes = row_bytes < dst_stride ? row_bytes : dst_stride;
            if (copy_bytes > src_stride) copy_bytes = src_stride;
            const BYTE* src = gdi->primary_buffer;
            BYTE* dst = (BYTE*)pixels;
            for (int y = 0; y < copy_h; y++) {
                memcpy(dst + (size_t)y * dst_stride, src + (size_t)y * src_stride, copy_bytes);
            }
            AndroidBitmap_unlockPixels(env, s->frame_bitmap);
            s->frame_gen++;
            gen = s->frame_gen;
        }
    }
    pthread_mutex_unlock(&s->lock);

    if (gen > 0 && g_bridge_obj && g_mid_frame_updated) {
        (*env)->CallVoidMethod(env, g_bridge_obj, g_mid_frame_updated, (jlong)gen);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    if (gdi->primary->hdc->hwnd->invalid) {
        gdi->primary->hdc->hwnd->invalid->null = TRUE;
    }
    detach_if_needed(att);
    return TRUE;
}

static BOOL easyssh_desktop_resize(rdpContext* context) {
    rdpGdi* gdi = context->gdi;
    rdpSettings* settings = context->settings;
    if (!gdi || !settings) return TRUE;
    UINT32 w = freerdp_settings_get_uint32(settings, FreeRDP_DesktopWidth);
    UINT32 h = freerdp_settings_get_uint32(settings, FreeRDP_DesktopHeight);
    return gdi_resize(gdi, w, h);
}

/* ---- FreeRDP clipboard (cliprdr) ---- */
static UINT cliprdr_monitor_ready(CliprdrClientContext* cliprdr, const CLIPRDR_MONITOR_READY* monitorReady) {
    CLIPRDR_CAPABILITIES caps;
    CLIPRDR_GENERAL_CAPABILITY_SET gen;
    ZeroMemory(&caps, sizeof(caps));
    ZeroMemory(&gen, sizeof(gen));
    gen.capabilitySetType = CB_CAPSTYPE_GENERAL;
    gen.capabilitySetLength = CB_CAPSTYPE_GENERAL_LEN;
    gen.version = CB_CAPS_VERSION_2;
    gen.generalFlags = CB_USE_LONG_FORMAT_NAMES;
    caps.cCapabilitiesSets = 1;
    caps.capabilitySets = (CLIPRDR_CAPABILITY_SET*)&gen;
    if (cliprdr->ClientCapabilities) {
        return cliprdr->ClientCapabilities(cliprdr, &caps);
    }
    return CHANNEL_RC_OK;
}

static UINT cliprdr_server_caps(CliprdrClientContext* cliprdr, const CLIPRDR_CAPABILITIES* capabilities) {
    return CHANNEL_RC_OK;
}

static UINT cliprdr_server_format_list(CliprdrClientContext* cliprdr, const CLIPRDR_FORMAT_LIST* formatList) {
    EasySshRdpSession* s = (EasySshRdpSession*)cliprdr->custom;
    CLIPRDR_FORMAT_LIST_RESPONSE resp;
    ZeroMemory(&resp, sizeof(resp));
    resp.common.msgFlags = CB_RESPONSE_OK;
    if (cliprdr->ClientFormatListResponse) {
        cliprdr->ClientFormatListResponse(cliprdr, &resp);
    }
    if (!s || !s->clipboard_enabled || !formatList) return CHANNEL_RC_OK;
    for (UINT32 i = 0; i < formatList->numFormats; i++) {
        if (formatList->formats[i].formatId == CF_UNICODETEXT) {
            CLIPRDR_FORMAT_DATA_REQUEST req;
            ZeroMemory(&req, sizeof(req));
            req.requestedFormatId = CF_UNICODETEXT;
            if (cliprdr->ClientFormatDataRequest) {
                return cliprdr->ClientFormatDataRequest(cliprdr, &req);
            }
            break;
        }
    }
    return CHANNEL_RC_OK;
}

static UINT cliprdr_server_format_list_resp(CliprdrClientContext* cliprdr,
                                            const CLIPRDR_FORMAT_LIST_RESPONSE* response) {
    return CHANNEL_RC_OK;
}

static UINT cliprdr_server_format_data_req(CliprdrClientContext* cliprdr,
                                           const CLIPRDR_FORMAT_DATA_REQUEST* request) {
    EasySshRdpSession* s = (EasySshRdpSession*)cliprdr->custom;
    CLIPRDR_FORMAT_DATA_RESPONSE resp;
    ZeroMemory(&resp, sizeof(resp));
    if (!s || !s->clipboard_enabled || !request || request->requestedFormatId != CF_UNICODETEXT) {
        resp.common.msgFlags = CB_RESPONSE_FAIL;
        return cliprdr->ClientFormatDataResponse ? cliprdr->ClientFormatDataResponse(cliprdr, &resp) : CHANNEL_RC_OK;
    }

    char* copy = NULL;
    pthread_mutex_lock(&s->lock);
    if (s->local_clipboard_utf8) copy = strdup(s->local_clipboard_utf8);
    pthread_mutex_unlock(&s->lock);

    if (!copy) {
        resp.common.msgFlags = CB_RESPONSE_FAIL;
        return cliprdr->ClientFormatDataResponse ? cliprdr->ClientFormatDataResponse(cliprdr, &resp) : CHANNEL_RC_OK;
    }

    size_t wlen = 0;
    WCHAR* wbuf = ConvertUtf8ToWCharAlloc(copy, &wlen);
    free(copy);
    if (!wbuf) {
        resp.common.msgFlags = CB_RESPONSE_FAIL;
        return cliprdr->ClientFormatDataResponse ? cliprdr->ClientFormatDataResponse(cliprdr, &resp) : CHANNEL_RC_OK;
    }
    resp.common.msgFlags = CB_RESPONSE_OK;
    resp.requestedFormatData = (const BYTE*)wbuf;
    resp.common.dataLen = (UINT32)((wlen + 1) * sizeof(WCHAR));
    UINT rc = cliprdr->ClientFormatDataResponse ? cliprdr->ClientFormatDataResponse(cliprdr, &resp) : CHANNEL_RC_OK;
    free(wbuf);
    return rc;
}

static UINT cliprdr_server_format_data_resp(CliprdrClientContext* cliprdr,
                                            const CLIPRDR_FORMAT_DATA_RESPONSE* response) {
    EasySshRdpSession* s = (EasySshRdpSession*)cliprdr->custom;
    if (!s || !s->clipboard_enabled || !response) return CHANNEL_RC_OK;
    if (response->common.msgFlags != CB_RESPONSE_OK || !response->requestedFormatData || response->common.dataLen < 2) {
        return CHANNEL_RC_OK;
    }
    size_t nchars = response->common.dataLen / sizeof(WCHAR);
    char* utf8 = ConvertWCharNToUtf8Alloc((const WCHAR*)response->requestedFormatData, nchars, NULL);
    if (utf8) {
        notify_clipboard(utf8);
        free(utf8);
    }
    return CHANNEL_RC_OK;
}

static void on_channel_connected(void* context, const ChannelConnectedEventArgs* e) {
    EasySshRdpContext* ec = (EasySshRdpContext*)context;
    EasySshRdpSession* s = ec ? ec->session : NULL;
    if (!s || !e || !e->name) return;

    if (strcmp(e->name, CLIPRDR_SVC_CHANNEL_NAME) == 0) {
        CliprdrClientContext* c = (CliprdrClientContext*)e->pInterface;
        c->custom = s;
        c->MonitorReady = cliprdr_monitor_ready;
        c->ServerCapabilities = cliprdr_server_caps;
        c->ServerFormatList = cliprdr_server_format_list;
        c->ServerFormatListResponse = cliprdr_server_format_list_resp;
        c->ServerFormatDataRequest = cliprdr_server_format_data_req;
        c->ServerFormatDataResponse = cliprdr_server_format_data_resp;
        pthread_mutex_lock(&s->lock);
        s->cliprdr = c;
        pthread_mutex_unlock(&s->lock);
        LOGI("CLIPRDR channel connected");
    } else if (strcmp(e->name, DISP_DVC_CHANNEL_NAME) == 0) {
        pthread_mutex_lock(&s->lock);
        s->disp = (DispClientContext*)e->pInterface;
        pthread_mutex_unlock(&s->lock);
        LOGI("DISP dynamic resize channel connected");
    }
}

static void on_channel_disconnected(void* context, const ChannelDisconnectedEventArgs* e) {
    EasySshRdpContext* ec = (EasySshRdpContext*)context;
    EasySshRdpSession* s = ec ? ec->session : NULL;
    if (!s || !e || !e->name) return;
    if (strcmp(e->name, CLIPRDR_SVC_CHANNEL_NAME) == 0) {
        pthread_mutex_lock(&s->lock);
        s->cliprdr = NULL;
        pthread_mutex_unlock(&s->lock);
    } else if (strcmp(e->name, DISP_DVC_CHANNEL_NAME) == 0) {
        pthread_mutex_lock(&s->lock);
        s->disp = NULL;
        pthread_mutex_unlock(&s->lock);
    }
}

/* ---- FreeRDP cert & auth callbacks ---- */
static DWORD easyssh_verify_cert_ex(freerdp* instance, const char* host, UINT16 port,
                                    const char* common_name, const char* subject,
                                    const char* issuer, const char* fingerprint, DWORD flags) {
    /* EasySSH connects strictly through an authenticated SSH loopback forward */
    if (!host || strcmp(host, "127.0.0.1") != 0) {
        LOGW("Refusing unexpected non-loopback RDP target host");
        return 0;
    }
    if (fingerprint) notify_cert(fingerprint);
    return 2; /* Session-only accept for SSH-tunneled loopback */
}

static DWORD easyssh_verify_changed_cert_ex(freerdp* instance, const char* host, UINT16 port,
                                            const char* common_name, const char* subject,
                                            const char* issuer, const char* new_fingerprint,
                                            const char* old_subject, const char* old_issuer,
                                            const char* old_fingerprint, DWORD flags) {
    if (!host || strcmp(host, "127.0.0.1") != 0) return 0;
    if (new_fingerprint) notify_cert(new_fingerprint);
    return 2;
}

static BOOL easyssh_authenticate_ex(freerdp* instance, char** username, char** password,
                                    char** domain, rdp_auth_reason reason) {
    EasySshRdpContext* ec = (EasySshRdpContext*)instance->context;
    EasySshRdpSession* s = ec ? ec->session : NULL;
    if (!s || s->abort_requested) return FALSE;

    pthread_mutex_lock(&s->auth_mu);
    s->auth_ready = 0;
    s->auth_cancelled = 0;
    free(s->auth_user); s->auth_user = NULL;
    free(s->auth_pass); s->auth_pass = NULL;
    free(s->auth_domain); s->auth_domain = NULL;
    pthread_mutex_unlock(&s->auth_mu);

    notify_state(STATE_AUTH_REQUIRED);
    notify_auth_req(*username ? *username : (s->user ? s->user : ""));

    pthread_mutex_lock(&s->auth_mu);
    while (!s->auth_ready && !s->auth_cancelled && !s->abort_requested) {
        pthread_cond_wait(&s->auth_cv, &s->auth_mu);
    }
    int ok = s->auth_ready && !s->auth_cancelled && !s->abort_requested;
    if (ok) {
        if (s->auth_user && s->auth_user[0]) {
            free(*username);
            *username = strdup(s->auth_user);
        }
        if (s->auth_pass) {
            free(*password);
            *password = strdup(s->auth_pass);
        }
        if (s->auth_domain && s->auth_domain[0]) {
            free(*domain);
            *domain = strdup(s->auth_domain);
        }
    }
    pthread_mutex_unlock(&s->auth_mu);
    if (ok) notify_state(STATE_CONNECTING);
    return ok ? TRUE : FALSE;
}

static BOOL easyssh_pre_connect(freerdp* instance) {
    rdpContext* ctx = instance->context;
    if (!ctx || !ctx->settings) return FALSE;
    PubSub_SubscribeChannelConnected(ctx->pubSub, on_channel_connected);
    PubSub_SubscribeChannelDisconnected(ctx->pubSub, on_channel_disconnected);
    if (!freerdp_settings_set_uint32(ctx->settings, FreeRDP_OsMajorType, OSMAJORTYPE_UNIX) ||
        !freerdp_settings_set_uint32(ctx->settings, FreeRDP_OsMinorType, OSMINORTYPE_NATIVE_XSERVER)) {
        return FALSE;
    }
    if (freerdp_client_load_addins(ctx->channels, ctx->settings) != 0) {
        LOGW("freerdp_client_load_addins returned non-zero (some optional channels unavailable)");
    }
    return TRUE;
}

static BOOL easyssh_post_connect(freerdp* instance) {
    rdpContext* ctx = instance->context;
    if (!gdi_init(instance, PIXEL_FORMAT_RGBA32)) {
        LOGE("gdi_init failed");
        return FALSE;
    }
    ctx->update->EndPaint = easyssh_end_paint;
    ctx->update->DesktopResize = easyssh_desktop_resize;
    notify_state(STATE_CONNECTED);
    return TRUE;
}

static void easyssh_post_disconnect(freerdp* instance) {
    gdi_free(instance);
}

static void build_args(EasySshRdpSession* s, char* argv_buf[], char storage[][512], int* argc_out) {
    int n = 0;
    snprintf(storage[n], 512, "easyssh-rdp"); argv_buf[n] = storage[n]; n++;
    snprintf(storage[n], 512, "/v:127.0.0.1:%d", s->port); argv_buf[n] = storage[n]; n++;
    if (s->user && s->user[0]) {
        snprintf(storage[n], 512, "/u:%s", s->user); argv_buf[n] = storage[n]; n++;
    }
    if (s->pass && s->pass[0]) {
        snprintf(storage[n], 512, "/p:%s", s->pass); argv_buf[n] = storage[n]; n++;
    }
    if (s->domain && s->domain[0]) {
        snprintf(storage[n], 512, "/d:%s", s->domain); argv_buf[n] = storage[n]; n++;
    }
    int w = s->req_w > 0 ? (s->req_w & ~1) : 1280;
    int h = s->req_h > 0 ? s->req_h : 720;
    snprintf(storage[n], 512, "/w:%d", w); argv_buf[n] = storage[n]; n++;
    snprintf(storage[n], 512, "/h:%d", h); argv_buf[n] = storage[n]; n++;
    snprintf(storage[n], 512, "%s", s->clipboard_enabled ? "+clipboard" : "-clipboard");
    argv_buf[n] = storage[n]; n++;
    if (s->audio) {
        snprintf(storage[n], 512, "/sound:sys:opensles"); argv_buf[n] = storage[n]; n++;
    }
    if (s->mic) {
        snprintf(storage[n], 512, "/microphone:sys:opensles"); argv_buf[n] = storage[n]; n++;
    }
    if (s->drive_share_path && s->drive_share_path[0]) {
        snprintf(storage[n], 512, "/drive:EasySSH,%s", s->drive_share_path); argv_buf[n] = storage[n]; n++;
    }
    if (s->dynamic_resize) {
        snprintf(storage[n], 512, "+dynamic-resolution"); argv_buf[n] = storage[n]; n++;
    }
    if (s->multi_mon) {
        snprintf(storage[n], 512, "/multimon"); argv_buf[n] = storage[n]; n++;
    }
    if (s->quality && strcmp(s->quality, "low") == 0) {
        snprintf(storage[n], 512, "/bpp:16"); argv_buf[n] = storage[n]; n++;
        snprintf(storage[n], 512, "-wallpaper"); argv_buf[n] = storage[n]; n++;
        snprintf(storage[n], 512, "-fonts"); argv_buf[n] = storage[n]; n++;
        snprintf(storage[n], 512, "-themes"); argv_buf[n] = storage[n]; n++;
    } else if (s->quality && strcmp(s->quality, "best") == 0) {
        snprintf(storage[n], 512, "/bpp:32"); argv_buf[n] = storage[n]; n++;
        snprintf(storage[n], 512, "+fonts"); argv_buf[n] = storage[n]; n++;
        snprintf(storage[n], 512, "+aero"); argv_buf[n] = storage[n]; n++;
    } else {
        snprintf(storage[n], 512, "/bpp:32"); argv_buf[n] = storage[n]; n++;
        snprintf(storage[n], 512, "+fonts"); argv_buf[n] = storage[n]; n++;
        snprintf(storage[n], 512, "-wallpaper"); argv_buf[n] = storage[n]; n++;
    }
    snprintf(storage[n], 512, "/cert:ignore"); argv_buf[n] = storage[n]; n++;
    *argc_out = n;
}

static void* rdp_thread_main(void* arg) {
    EasySshRdpSession* s = (EasySshRdpSession*)arg;
    notify_state(STATE_CONNECTING);

    freerdp* instance = freerdp_new();
    if (!instance) {
        notify_error("Failed to allocate FreeRDP instance.");
        notify_state(STATE_ERROR);
        return NULL;
    }
    instance->ContextSize = sizeof(EasySshRdpContext);
    instance->PreConnect = easyssh_pre_connect;
    instance->PostConnect = easyssh_post_connect;
    instance->PostDisconnect = easyssh_post_disconnect;
    instance->VerifyCertificateEx = easyssh_verify_cert_ex;
    instance->VerifyChangedCertificateEx = easyssh_verify_changed_cert_ex;
    instance->AuthenticateEx = easyssh_authenticate_ex;

    if (!freerdp_context_new(instance)) {
        freerdp_free(instance);
        notify_error("Failed to initialize FreeRDP context.");
        notify_state(STATE_ERROR);
        return NULL;
    }

    EasySshRdpContext* ec = (EasySshRdpContext*)instance->context;
    ec->session = s;
    pthread_mutex_lock(&s->lock);
    s->instance = instance;
    pthread_mutex_unlock(&s->lock);

    char storage[28][512];
    char* argv_buf[28];
    int argc = 0;
    build_args(s, argv_buf, storage, &argc);
    int parse_rc = freerdp_client_settings_parse_command_line_arguments(
        instance->context->settings, argc, argv_buf, TRUE);
    if (parse_rc < 0) {
        LOGW("settings parse returned %d (continuing with parsed defaults)", parse_rc);
    }

    /* Enforce loopback target after parsing */
    freerdp_settings_set_string(instance->context->settings, FreeRDP_ServerHostname, "127.0.0.1");
    freerdp_settings_set_uint32(instance->context->settings, FreeRDP_ServerPort, (UINT32)s->port);
    freerdp_settings_set_bool(instance->context->settings, FreeRDP_SoftwareGdi, TRUE);

    if (!freerdp_connect(instance)) {
        UINT32 err = freerdp_get_last_error(instance->context);
        if (!s->abort_requested) {
            char buf[256];
            snprintf(buf, sizeof(buf), "RDP connection failed (0x%08X): %s",
                     err, freerdp_get_last_error_string(err));
            notify_error(buf);
            notify_state(STATE_ERROR);
        } else {
            notify_state(STATE_DISCONNECTED);
        }
        pthread_mutex_lock(&s->lock);
        s->instance = NULL;
        pthread_mutex_unlock(&s->lock);
        freerdp_context_free(instance);
        freerdp_free(instance);
        return NULL;
    }

    while (!s->abort_requested && !freerdp_shall_disconnect_context(instance->context)) {
        HANDLE handles[64];
        DWORD count = freerdp_get_event_handles(instance->context, handles, 64);
        if (count == 0) {
            notify_error("FreeRDP event handles unavailable.");
            notify_state(STATE_ERROR);
            break;
        }
        DWORD status = WaitForMultipleObjects(count, handles, FALSE, 200);
        if (status == WAIT_FAILED) {
            notify_error("FreeRDP event wait failed.");
            notify_state(STATE_ERROR);
            break;
        }
        if (!freerdp_check_event_handles(instance->context)) {
            if (!s->abort_requested) {
                UINT32 err = freerdp_get_last_error(instance->context);
                char buf[256];
                snprintf(buf, sizeof(buf), "RDP session ended (0x%08X): %s",
                         err, freerdp_get_last_error_string(err));
                notify_error(buf);
                notify_state(STATE_DISCONNECTED);
            }
            break;
        }
    }

    freerdp_disconnect(instance);
    pthread_mutex_lock(&s->lock);
    s->instance = NULL;
    s->cliprdr = NULL;
    s->disp = NULL;
    pthread_mutex_unlock(&s->lock);
    freerdp_context_free(instance);
    freerdp_free(instance);
    notify_state(STATE_DISCONNECTED);
    return NULL;
}

static char* dup_jstr(JNIEnv* env, jstring s) {
    if (!s) return NULL;
    const char* utf = (*env)->GetStringUTFChars(env, s, NULL);
    if (!utf) return NULL;
    char* copy = strdup(utf);
    (*env)->ReleaseStringUTFChars(env, s, utf);
    return copy;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jstring JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeGetVersion(JNIEnv* env, jobject thiz) {
    return (*env)->NewStringUTF(env, freerdp_get_version_string());
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeInitBridge(JNIEnv* env, jobject thiz) {
    if (g_bridge_obj) (*env)->DeleteGlobalRef(env, g_bridge_obj);
    g_bridge_obj = (*env)->NewGlobalRef(env, thiz);
    jclass cls = (*env)->GetObjectClass(env, thiz);
    g_mid_state = (*env)->GetMethodID(env, cls, "onNativeState", "(I)V");
    g_mid_error = (*env)->GetMethodID(env, cls, "onNativeError", "(Ljava/lang/String;)V");
    g_mid_alloc_bitmap = (*env)->GetMethodID(env, cls, "onNativeAllocateBitmap", "(II)Landroid/graphics/Bitmap;");
    g_mid_frame_updated = (*env)->GetMethodID(env, cls, "onNativeFrameUpdated", "(J)V");
    g_mid_clipboard_rx = (*env)->GetMethodID(env, cls, "onNativeClipboard", "(Ljava/lang/String;)V");
    g_mid_auth_req = (*env)->GetMethodID(env, cls, "onNativeAuthRequested", "(Ljava/lang/String;)V");
    g_mid_cert_info = (*env)->GetMethodID(env, cls, "onNativeCertInfo", "(Ljava/lang/String;)V");
    (*env)->DeleteLocalRef(env, cls);
}

JNIEXPORT jlong JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeConnect(
    JNIEnv* env, jobject thiz,
    jint localPort, jstring username, jstring password, jstring domain,
    jint width, jint height,
    jboolean audio, jboolean mic, jboolean clipboard,
    jstring driveSharePath, jboolean dynamicResize, jboolean multiMon,
    jboolean viewOnly, jstring quality) {
    EasySshRdpSession* s = (EasySshRdpSession*)calloc(1, sizeof(EasySshRdpSession));
    if (!s) return 0;
    pthread_mutex_init(&s->lock, NULL);
    pthread_mutex_init(&s->auth_mu, NULL);
    pthread_cond_init(&s->auth_cv, NULL);
    s->port = localPort;
    s->user = dup_jstr(env, username);
    s->pass = dup_jstr(env, password);
    s->domain = dup_jstr(env, domain);
    s->req_w = width;
    s->req_h = height;
    s->audio = audio ? 1 : 0;
    s->mic = mic ? 1 : 0;
    s->clipboard_enabled = clipboard ? 1 : 0;
    s->drive_share_path = dup_jstr(env, driveSharePath);
    s->dynamic_resize = dynamicResize ? 1 : 0;
    s->multi_mon = multiMon ? 1 : 0;
    s->view_only = viewOnly ? 1 : 0;
    s->quality = dup_jstr(env, quality);

    if (pthread_create(&s->thread, NULL, rdp_thread_main, s) != 0) {
        free(s->user); free(s->pass); free(s->domain);
        free(s->drive_share_path); free(s->quality);
        pthread_mutex_destroy(&s->lock);
        pthread_mutex_destroy(&s->auth_mu);
        pthread_cond_destroy(&s->auth_cv);
        free(s);
        return 0;
    }
    s->thread_started = 1;
    return (jlong)(intptr_t)s;
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeSubmitAuth(
    JNIEnv* env, jobject thiz, jlong handle, jstring username, jstring password, jstring domain, jboolean cancelled) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (!s) return;
    pthread_mutex_lock(&s->auth_mu);
    free(s->auth_user); s->auth_user = dup_jstr(env, username);
    free(s->auth_pass); s->auth_pass = dup_jstr(env, password);
    free(s->auth_domain); s->auth_domain = dup_jstr(env, domain);
    s->auth_cancelled = cancelled ? 1 : 0;
    s->auth_ready = cancelled ? 0 : 1;
    pthread_cond_broadcast(&s->auth_cv);
    pthread_mutex_unlock(&s->auth_mu);
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeDisconnect(JNIEnv* env, jobject thiz, jlong handle) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (!s) return;
    s->abort_requested = 1;
    pthread_mutex_lock(&s->auth_mu);
    s->auth_cancelled = 1;
    pthread_cond_broadcast(&s->auth_cv);
    pthread_mutex_unlock(&s->auth_mu);

    pthread_mutex_lock(&s->lock);
    if (s->instance && s->instance->context) {
        freerdp_abort_connect_context(s->instance->context);
    }
    pthread_mutex_unlock(&s->lock);

    if (s->thread_started) {
        pthread_join(s->thread, NULL);
        s->thread_started = 0;
    }
    pthread_mutex_lock(&s->lock);
    if (s->frame_bitmap) {
        (*env)->DeleteGlobalRef(env, s->frame_bitmap);
        s->frame_bitmap = NULL;
    }
    free(s->local_clipboard_utf8);
    s->local_clipboard_utf8 = NULL;
    pthread_mutex_unlock(&s->lock);

    free(s->user); free(s->pass); free(s->domain);
    free(s->drive_share_path); free(s->quality);
    free(s->auth_user); free(s->auth_pass); free(s->auth_domain);
    pthread_mutex_destroy(&s->lock);
    pthread_mutex_destroy(&s->auth_mu);
    pthread_cond_destroy(&s->auth_cv);
    free(s);
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeSendMouse(
    JNIEnv* env, jobject thiz, jlong handle, jint x, jint y, jint flags) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (!s || s->view_only) return;
    pthread_mutex_lock(&s->lock);
    if (s->instance && s->instance->context && s->instance->context->input) {
        freerdp_input_send_mouse_event(s->instance->context->input, (UINT16)flags, (UINT16)x, (UINT16)y);
    }
    pthread_mutex_unlock(&s->lock);
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeSendKeyScancode(
    JNIEnv* env, jobject thiz, jlong handle, jint scancode, jboolean down, jboolean extended) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (!s || s->view_only) return;
    pthread_mutex_lock(&s->lock);
    if (s->instance && s->instance->context && s->instance->context->input) {
        freerdp_input_send_keyboard_event_ex(
            s->instance->context->input, down ? TRUE : FALSE, extended ? TRUE : FALSE, (UINT32)scancode);
    }
    pthread_mutex_unlock(&s->lock);
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeSendUnicode(
    JNIEnv* env, jobject thiz, jlong handle, jint codepoint, jboolean down) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (!s || s->view_only) return;
    pthread_mutex_lock(&s->lock);
    if (s->instance && s->instance->context && s->instance->context->input) {
        freerdp_input_send_unicode_keyboard_event(
            s->instance->context->input, down ? KBD_FLAGS_DOWN : KBD_FLAGS_RELEASE, (UINT16)codepoint);
    }
    pthread_mutex_unlock(&s->lock);
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeSetClipboardEnabled(
    JNIEnv* env, jobject thiz, jlong handle, jboolean enabled) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (s) s->clipboard_enabled = enabled ? 1 : 0;
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeSetViewOnly(
    JNIEnv* env, jobject thiz, jlong handle, jboolean viewOnly) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (s) s->view_only = viewOnly ? 1 : 0;
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeSendClipboard(
    JNIEnv* env, jobject thiz, jlong handle, jstring text) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (!s || !s->clipboard_enabled || !text) return;
    char* copy = dup_jstr(env, text);
    if (!copy) return;

    CliprdrClientContext* clip = NULL;
    pthread_mutex_lock(&s->lock);
    free(s->local_clipboard_utf8);
    s->local_clipboard_utf8 = copy;
    clip = s->cliprdr;
    pthread_mutex_unlock(&s->lock);

    if (clip && clip->ClientFormatList) {
        CLIPRDR_FORMAT fmt;
        CLIPRDR_FORMAT_LIST list;
        ZeroMemory(&fmt, sizeof(fmt));
        ZeroMemory(&list, sizeof(list));
        fmt.formatId = CF_UNICODETEXT;
        list.numFormats = 1;
        list.formats = &fmt;
        clip->ClientFormatList(clip, &list);
    }
}

JNIEXPORT void JNICALL
Java_in_pranavakshit_easyssh_remote_FreeRdpBridge_nativeResize(
    JNIEnv* env, jobject thiz, jlong handle, jint width, jint height) {
    EasySshRdpSession* s = (EasySshRdpSession*)(intptr_t)handle;
    if (!s) return;
    if (width < 200) width = 200;
    if (height < 200) height = 200;
    if (width > 8192) width = 8192;
    if (height > 8192) height = 8192;
    width &= ~1;

    DispClientContext* disp = NULL;
    pthread_mutex_lock(&s->lock);
    disp = s->disp;
    pthread_mutex_unlock(&s->lock);

    if (disp && disp->SendMonitorLayout) {
        DISPLAY_CONTROL_MONITOR_LAYOUT layout;
        ZeroMemory(&layout, sizeof(layout));
        layout.Flags = DISPLAY_CONTROL_MONITOR_PRIMARY;
        layout.Width = (UINT32)width;
        layout.Height = (UINT32)height;
        layout.Orientation = ORIENTATION_LANDSCAPE;
        layout.DesktopScaleFactor = 100;
        layout.DeviceScaleFactor = 100;
        disp->SendMonitorLayout(disp, 1, &layout);
    }
}
