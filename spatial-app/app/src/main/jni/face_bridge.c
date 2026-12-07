// Bridges PICO's public eye/face tracking client library into PSPL.
//
// The library ships with the headset system image (/system_ext/lib64) and is listed in
// public.libraries.txt, so an ordinary app may load it. Spatial SDK 6.3.4 does not wrap
// face tracking, but the native client does expose it.
//
// Verified on PICO Space Pro (PICO OS 6.3):
//   CreateClient()                              -> client
//   StartAlgorithm(client, 7, "8", timeout)     -> 0  (mode passed as decimal string)
//   GetFaceTrackingData(client, 0, 0, buffer)   -> 0  (int64 timestamp, float[72], ...)
#include <jni.h>
#include <dlfcn.h>
#include <stdint.h>
#include <string.h>

#define FACE_WEIGHTS 72
#define FACE_BUFFER 8192
#define ALGORITHM_TYPE 7
#define FACE_MODE_STRING "8"

static void *g_library;
static void *g_client;
static int (*g_startAlgorithm)(void *, int, const char *, int);
static int (*g_stopAlgorithm)(void *, int, const char *, ...);
static int (*g_getFaceTrackingData)(void *, long, int, void *);
static int g_running;

static void *lookup(const char *name) {
    return dlsym(g_library, name);
}

static int ensureClient(void) {
    if (g_client) return 0;
    if (!g_library) {
        g_library = dlopen("libeyetrackingclient.pxr.so", RTLD_NOW);
        if (!g_library) return -1;
        void *(*createClient)(void) = lookup("CreateClient");
        g_startAlgorithm = lookup("_ZN3PXR14TrackingClient14StartAlgorithmENS_13AlgorithmTypeEPKci");
        g_stopAlgorithm = lookup("_ZN3PXR14TrackingClient13StopAlgorithmENS_13AlgorithmTypeEPKc");
        g_getFaceTrackingData = lookup("_ZN3PXR14TrackingClient19GetFaceTrackingDataEliP10PicoFTInfo");
        if (!createClient || !g_startAlgorithm || !g_getFaceTrackingData) return -2;
        g_client = createClient();
        if (!g_client) return -3;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeStart(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    if (g_running) return 0;
    int ready = ensureClient();
    if (ready != 0) return ready;
    int result = g_startAlgorithm(g_client, ALGORITHM_TYPE, FACE_MODE_STRING, 8000);
    if (result != 0) return -100 + result;
    g_running = 1;
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeRead(JNIEnv *env, jobject thiz, jfloatArray out) {
    (void)thiz;
    if (!g_running || !g_getFaceTrackingData || !out) return -1;
    if ((*env)->GetArrayLength(env, out) < FACE_WEIGHTS) return -2;

    static unsigned char buffer[FACE_BUFFER];
    memset(buffer, 0, sizeof buffer);
    int result = g_getFaceTrackingData(g_client, 0, 0, buffer);
    if (result != 0) return result;

    jfloat weights[FACE_WEIGHTS];
    memcpy(weights, buffer + 8, sizeof weights);
    (*env)->SetFloatArrayRegion(env, out, 0, FACE_WEIGHTS, weights);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeStop(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    if (!g_running) return;
    if (g_stopAlgorithm && g_client) g_stopAlgorithm(g_client, ALGORITHM_TYPE, FACE_MODE_STRING);
    g_running = 0;
}

// ---- head 6DoF -------------------------------------------------------------------------
// libtrackingclient.pxr.so talks to the `pvrtracking` system service. Only a real app
// process (untrusted_app) may reach it; a `run-as` shell process is denied by SELinux.
static void *g_trackLibrary;
static void *g_trackClient;
static int (*g_getHeadTrackingData)(void *, long, void *);

JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeHeadStart(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    if (g_trackClient) return 0;
    if (!g_trackLibrary) {
        g_trackLibrary = dlopen("libtrackingclient.pxr.so", RTLD_NOW);
        if (!g_trackLibrary) return -1;
        void *(*createClient)(void) = dlsym(g_trackLibrary, "CreateClient");
        g_getHeadTrackingData = dlsym(g_trackLibrary, "GetHeadTrackingData");
        if (!createClient || !g_getHeadTrackingData) return -2;
        g_trackClient = createClient();
        if (!g_trackClient) return -3;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeHeadRead(JNIEnv *env, jobject thiz, jfloatArray out) {
    (void)thiz;
    if (!g_trackClient || !g_getHeadTrackingData || !out) return -1;
    if ((*env)->GetArrayLength(env, out) < 7) return -2;

    static unsigned char buffer[2048];
    memset(buffer, 0, sizeof buffer);
    int result = g_getHeadTrackingData(g_trackClient, 0, buffer);
    if (result != 0) return result;

    // int64 timestamp, then double px/py/pz and double qx/qy/qz/qw (quaternion norm 1.0).
    const double *pose = (const double *)(buffer + 8);
    jfloat values[7];
    for (int i = 0; i < 7; i++) values[i] = (jfloat)pose[i];
    (*env)->SetFloatArrayRegion(env, out, 0, 7, values);
    return 0;
}

// ---- hand ------------------------------------------------------------------------------
static void *g_handLibrary;
static void *g_handClient;
static int (*g_getHandState)(void *, const void *, void *);
static int (*g_startHandTracking)(void *);

JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeHandStart(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    if (g_handClient) return 0;
    if (!g_handLibrary) {
        g_handLibrary = dlopen("libtrackingclient.pxr.so", RTLD_NOW);
        if (!g_handLibrary) return -1;
        void *(*createClient)(void) = dlsym(g_handLibrary, "CreateClient");
        g_getHandState = dlsym(g_handLibrary, "_ZN3PXR14TrackingClient12GetHandStateEPKNS_6common16PicoHandTracking15HandStateParam_EPNS2_13HandState_algE");
        g_startHandTracking = dlsym(g_handLibrary, "StartHandTracking");
        if (!createClient || !g_getHandState) return -2;
        g_handClient = createClient();
        if (!g_handClient) return -3;
        if (g_startHandTracking) g_startHandTracking(g_handClient);
    }
    return 0;
}

/** Copies the raw HandState_alg bytes for [hand] (0 or 1) so the layout can be inspected. */JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeHandRead(JNIEnv *env, jobject thiz, jint hand, jint mode, jbyteArray out) {
    (void)thiz;
    if (!g_handClient || !g_getHandState || !out) return -1;
    jsize length = (*env)->GetArrayLength(env, out);
    if (length < 64) return -2;

    unsigned char param[64];
    memset(param, 0, sizeof param);
    *(int *)(param + 8) = (int)hand;
    *(int *)(param + 12) = (int)mode;

    static unsigned char result[8192];
    memset(result, 0, sizeof result);
    int code = g_getHandState(g_handClient, param, result);
    if (code != 0) return code;

    jsize copy = length < (jsize)sizeof result ? length : (jsize)sizeof result;
    (*env)->SetByteArrayRegion(env, out, 0, copy, (const jbyte *)result);
    return 0;
}



// ---- body (Swift) ----------------------------------------------------------------------
// Reports whether the headset estimates torso joints without PICO Motion Trackers.
static int (*g_getBodyTrackingData)(void *, long, void *);

JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeBodyRead(JNIEnv *env, jobject thiz, jfloatArray out) {
    (void)thiz;
    if (!g_handLibrary || !out) return -1;
    if (!g_getBodyTrackingData) {
        g_getBodyTrackingData = dlsym(g_handLibrary, "GetBodyTrackingData");
        if (!g_getBodyTrackingData) return -2;
    }
    if ((*env)->GetArrayLength(env, out) < 64) return -3;

    static unsigned char buffer[16384];
    memset(buffer, 0, sizeof buffer);
    int result = g_getBodyTrackingData(g_handClient, 0, buffer);
    if (result != 0) return result;

    jfloat values[64];
    memcpy(values, buffer, sizeof values);
    (*env)->SetFloatArrayRegion(env, out, 0, 64, values);
    return 0;
}
/** Reads 26 hand joints as [qx,qy,qz,qw,px,py,pz] triples. Returns the tracking state byte. */
JNIEXPORT jint JNICALL
Java_com_pspl_spatiallive_content_FaceCaptureNative_nativeHandJoints(JNIEnv *env, jobject thiz, jint hand, jint mode, jfloatArray out) {
    (void)thiz;
    if (!g_handClient || !g_getHandState || !out) return -1;
    if ((*env)->GetArrayLength(env, out) < 26 * 7) return -2;

    unsigned char param[64];
    memset(param, 0, sizeof param);
    *(int *)(param + 8) = (int)hand;
    *(int *)(param + 12) = (int)mode;

    static unsigned char result[4096];
    memset(result, 0, sizeof result);
    int code = g_getHandState(g_handClient, param, result);
    if (code != 0) return code;

    int state = result[0];
    if (state != 5) return 0;

    jfloat values[26 * 7];
    const unsigned char *joint = result + 16;
    for (int i = 0; i < 26; i++) {
        memcpy(&values[i * 7], joint, 7 * sizeof(float));
        joint += 40;
    }
    (*env)->SetFloatArrayRegion(env, out, 0, 26 * 7, values);
    return state;
}