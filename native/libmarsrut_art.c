#define _GNU_SOURCE
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <jni.h>
#include <poll.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

#define LOG_TAG "MarsrutArt"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define MAX_HOOKS 128
#define MAX_PARAMS 64
#define ACC_PUBLIC 0x0001u
#define ACC_PRIVATE 0x0002u
#define ACC_STATIC 0x0008u
#define ACC_NATIVE 0x0100u
#define ACC_ABSTRACT 0x0400u

typedef struct {
    uint64_t hook_id;
    uint64_t caller_sp;
    uint64_t x[8];
    double d[8];
    uint64_t ret_i;
    double ret_f;
} JniCallFrame;

typedef struct {
    int used;
    int is_static;
    int is_ctor;
    char ret_type;
    int param_count;
    char param_types[MAX_PARAMS];
    jobject backup_method_ref;
    void* orig_art;
    void* backup_art;
} HookSlot;

typedef void (*ArtCopyFromFn)(void* dst, void* src, uint32_t ptr_size);

extern void* const marsrut_hook_stubs[MAX_HOOKS];

static pthread_mutex_t g_mutex = PTHREAD_MUTEX_INITIALIZER;
static JavaVM* g_vm = NULL;
static HookSlot g_slots[MAX_HOOKS];
static int g_next_slot = 0;
static volatile int g_injected_started = 0;

static size_t g_art_size = 0;
static int g_off_acc = -1;
static int g_off_dex = -1;
static int g_dex_wide = 1;
static int g_off_jni = -1;
static int g_off_quick = -1;
static void* g_generic_jni_trampoline = NULL;
static ArtCopyFromFn g_art_copy_from = NULL;

static jclass g_bridge_cls = NULL;
static jclass g_backup_bank_cls = NULL;
static void* g_backup_slots[MAX_HOOKS];
static int g_backup_slot_count = 0;
static jmethodID g_on_dispatch_mid = NULL;
static jfieldID g_art_method_fid = NULL;
static jclass g_exec_cls = NULL, g_method_cls = NULL, g_ctor_cls = NULL, g_accobj_cls = NULL;
static jfieldID g_acc_fid = NULL, g_decl_fid = NULL, g_decl_ov_fid = NULL;
static jfieldID g_dex_idx_fid = NULL, g_has_real_fid = NULL, g_params_fid = NULL, g_ov_fid = NULL;

static jclass g_obj_cls, g_bool_cls, g_byte_cls, g_char_cls, g_short_cls;
static jclass g_int_cls, g_long_cls, g_float_cls, g_double_cls;
static jmethodID g_bool_valOf, g_byte_valOf, g_char_valOf, g_short_valOf;
static jmethodID g_int_valOf, g_long_valOf, g_float_valOf, g_double_valOf;
static jmethodID g_bool_val, g_byte_val, g_char_val, g_short_val;
static jmethodID g_int_val, g_long_val, g_float_val, g_double_val;

static void probe_native_dummy(JNIEnv* env, jclass cls, jint a, jlong b) {
    (void)env; (void)cls; (void)a; (void)b;
}

static char classify_java_type(const char* name) {
    if (!name) return 'L';
    if (strcmp(name, "void") == 0) return 'V';
    if (strcmp(name, "boolean") == 0) return 'Z';
    if (strcmp(name, "byte") == 0) return 'B';
    if (strcmp(name, "char") == 0) return 'C';
    if (strcmp(name, "short") == 0) return 'S';
    if (strcmp(name, "int") == 0) return 'I';
    if (strcmp(name, "long") == 0) return 'J';
    if (strcmp(name, "float") == 0) return 'F';
    if (strcmp(name, "double") == 0) return 'D';
    if (name[0] == '[') return '[';
    return 'L';
}

static void clear_exception_if_any(JNIEnv* env) {
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }
}

static void init_cached_jni(JNIEnv* env) {
    if (g_obj_cls) return;
    jclass tmp;
    tmp = (*env)->FindClass(env, "java/lang/Object");
    g_obj_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Boolean");
    g_bool_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Byte");
    g_byte_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Character");
    g_char_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Short");
    g_short_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Integer");
    g_int_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Long");
    g_long_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Float");
    g_float_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/Double");
    g_double_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    g_bool_valOf = (*env)->GetStaticMethodID(env, g_bool_cls, "valueOf", "(Z)Ljava/lang/Boolean;");
    g_byte_valOf = (*env)->GetStaticMethodID(env, g_byte_cls, "valueOf", "(B)Ljava/lang/Byte;");
    g_char_valOf = (*env)->GetStaticMethodID(env, g_char_cls, "valueOf", "(C)Ljava/lang/Character;");
    g_short_valOf = (*env)->GetStaticMethodID(env, g_short_cls, "valueOf", "(S)Ljava/lang/Short;");
    g_int_valOf = (*env)->GetStaticMethodID(env, g_int_cls, "valueOf", "(I)Ljava/lang/Integer;");
    g_long_valOf = (*env)->GetStaticMethodID(env, g_long_cls, "valueOf", "(J)Ljava/lang/Long;");
    g_float_valOf = (*env)->GetStaticMethodID(env, g_float_cls, "valueOf", "(F)Ljava/lang/Float;");
    g_double_valOf = (*env)->GetStaticMethodID(env, g_double_cls, "valueOf", "(D)Ljava/lang/Double;");

    g_bool_val = (*env)->GetMethodID(env, g_bool_cls, "booleanValue", "()Z");
    g_byte_val = (*env)->GetMethodID(env, g_byte_cls, "byteValue", "()B");
    g_char_val = (*env)->GetMethodID(env, g_char_cls, "charValue", "()C");
    g_short_val = (*env)->GetMethodID(env, g_short_cls, "shortValue", "()S");
    g_int_val = (*env)->GetMethodID(env, g_int_cls, "intValue", "()I");
    g_long_val = (*env)->GetMethodID(env, g_long_cls, "longValue", "()J");
    g_float_val = (*env)->GetMethodID(env, g_float_cls, "floatValue", "()F");
    g_double_val = (*env)->GetMethodID(env, g_double_cls, "doubleValue", "()D");

    tmp = (*env)->FindClass(env, "java/lang/reflect/Executable");
    g_exec_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/reflect/Method");
    g_method_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/reflect/Constructor");
    g_ctor_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    tmp = (*env)->FindClass(env, "java/lang/reflect/AccessibleObject");
    g_accobj_cls = tmp ? (jclass)(*env)->NewGlobalRef(env, tmp) : NULL;
    if (tmp) (*env)->DeleteLocalRef(env, tmp);

    g_art_method_fid = (*env)->GetFieldID(env, g_exec_cls, "artMethod", "J");
    g_acc_fid = (*env)->GetFieldID(env, g_exec_cls, "accessFlags", "I");
    g_decl_fid = (*env)->GetFieldID(env, g_exec_cls, "declaringClass", "Ljava/lang/Class;");
    g_decl_ov_fid = (*env)->GetFieldID(env, g_exec_cls, "declaringClassOfOverriddenMethod", "Ljava/lang/Class;");
    g_dex_idx_fid = (*env)->GetFieldID(env, g_exec_cls, "dexMethodIndex", "I");
    g_has_real_fid = (*env)->GetFieldID(env, g_exec_cls, "hasRealParameterData", "Z");
    g_params_fid = (*env)->GetFieldID(env, g_exec_cls, "parameters", "[Ljava/lang/reflect/Parameter;");
    g_ov_fid = (*env)->GetFieldID(env, g_accobj_cls, "override", "Z");
}

/**
 * A JNI object argument is an indirect-ref handle (an aligned pointer into the
 * thread's local reference table). Register values that are small integers come
 * from a primitive argument that was mis-classified as an object (or a clobbered
 * hook id). Handing those to SetObjectArrayElement crashes the host process;
 * dropping them keeps the host alive and lets the Java hook see a null argument.
 */
static int plausible_jobject(uintptr_t v) {
    return v > 0x10000ULL && (v & 7ULL) == 0ULL;
}

void marsrut_jni_dispatch(JniCallFrame* f) {
    if (!f) return;
    f->ret_i = 0;
    f->ret_f = 0.0;
    int idx = (int)f->hook_id;
    if (idx < 0 || idx >= MAX_HOOKS || !g_slots[idx].used) return;
    HookSlot* s = &g_slots[idx];
    JNIEnv* env = (JNIEnv*)f->x[0];
    if (!env || !g_bridge_cls || !g_on_dispatch_mid) return;
    jobject thiz = s->is_static ? NULL : (jobject)f->x[1];
    if (thiz && !plausible_jobject((uintptr_t)thiz)) thiz = NULL;

    int pcount = s->param_count;
    if (pcount > MAX_PARAMS) pcount = MAX_PARAMS;

    jobjectArray args = NULL;
    if (pcount > 0) {
        args = (*env)->NewObjectArray(env, pcount, g_obj_cls, NULL);
        if (!args || (*env)->ExceptionCheck(env)) {
            if (args) (*env)->DeleteLocalRef(env, args);
            return;
        }
    }

    int ri = 2; // x2..x7
    int rf = 0; // d0..d7
    int stk = 0;
    for (int i = 0; i < pcount; i++) {
        char t = s->param_types[i];
        jobject elem = NULL;
        if (t == 'F' || t == 'D') {
            double dv = 0.0;
            float fv = 0.0f;
            if (rf < 8) {
                if (t == 'F') memcpy(&fv, &f->d[rf], sizeof(float));
                else dv = f->d[rf];
                rf++;
            } else {
                uint64_t* sp = (uint64_t*)(f->caller_sp + stk * 8);
                stk++;
                if (t == 'F') memcpy(&fv, sp, sizeof(float));
                else memcpy(&dv, sp, sizeof(double));
            }
            if (t == 'F') {
                if (g_float_cls && g_float_valOf) {
                    elem = (*env)->CallStaticObjectMethod(env, g_float_cls, g_float_valOf, (jfloat)fv);
                }
            } else if (g_double_cls && g_double_valOf) {
                elem = (*env)->CallStaticObjectMethod(env, g_double_cls, g_double_valOf, (jdouble)dv);
            }
        } else {
            uint64_t raw;
            if (ri < 8) {
                raw = f->x[ri++];
            } else {
                raw = *(uint64_t*)(f->caller_sp + stk * 8);
                stk++;
            }
            switch (t) {
                case 'Z': if (g_bool_cls && g_bool_valOf) elem = (*env)->CallStaticObjectMethod(env, g_bool_cls, g_bool_valOf, (jboolean)(raw != 0)); break;
                case 'B': if (g_byte_cls && g_byte_valOf) elem = (*env)->CallStaticObjectMethod(env, g_byte_cls, g_byte_valOf, (jbyte)raw); break;
                case 'C': if (g_char_cls && g_char_valOf) elem = (*env)->CallStaticObjectMethod(env, g_char_cls, g_char_valOf, (jchar)raw); break;
                case 'S': if (g_short_cls && g_short_valOf) elem = (*env)->CallStaticObjectMethod(env, g_short_cls, g_short_valOf, (jshort)raw); break;
                case 'I': if (g_int_cls && g_int_valOf) elem = (*env)->CallStaticObjectMethod(env, g_int_cls, g_int_valOf, (jint)raw); break;
                case 'J': if (g_long_cls && g_long_valOf) elem = (*env)->CallStaticObjectMethod(env, g_long_cls, g_long_valOf, (jlong)raw); break;
                case 'L':
                case '[': elem = plausible_jobject((uintptr_t)raw) ? (jobject)raw : NULL; break;
                default: break;
            }
        }
        if ((*env)->ExceptionCheck(env)) {
            if (elem && t != 'L' && t != '[') (*env)->DeleteLocalRef(env, elem);
            if (args) (*env)->DeleteLocalRef(env, args);
            return;
        }
        if (elem && args) {
            (*env)->SetObjectArrayElement(env, args, i, elem);
            if (t != 'L' && t != '[') (*env)->DeleteLocalRef(env, elem);
            if ((*env)->ExceptionCheck(env)) {
                if (args) (*env)->DeleteLocalRef(env, args);
                return;
            }
        }
    }

    jobject res = (*env)->CallStaticObjectMethod(env, g_bridge_cls, g_on_dispatch_mid, (jint)idx, thiz, args);
    if (args) (*env)->DeleteLocalRef(env, args);

    // Leave any Java exception pending so ART GenericJniMethodEnd throws it naturally.
    if ((*env)->ExceptionCheck(env)) {
        if (res) (*env)->DeleteLocalRef(env, res);
        return;
    }

    if (s->ret_type == 'V') {
        if (res) (*env)->DeleteLocalRef(env, res);
        return;
    }
    if (s->ret_type == 'L' || s->ret_type == '[') {
        f->ret_i = (uint64_t)res;
        return;
    }
    if (!res) return;
    switch (s->ret_type) {
        case 'Z': f->ret_i = (*env)->CallBooleanMethod(env, res, g_bool_val) ? 1ULL : 0ULL; break;
        case 'B': f->ret_i = (uint64_t)(int64_t)(*env)->CallByteMethod(env, res, g_byte_val); break;
        case 'C': f->ret_i = (uint64_t)(uint16_t)(*env)->CallCharMethod(env, res, g_char_val); break;
        case 'S': f->ret_i = (uint64_t)(int64_t)(*env)->CallShortMethod(env, res, g_short_val); break;
        case 'I': f->ret_i = (uint64_t)(int64_t)(*env)->CallIntMethod(env, res, g_int_val); break;
        case 'J': f->ret_i = (uint64_t)(*env)->CallLongMethod(env, res, g_long_val); break;
        case 'F': {
            float fv = (*env)->CallFloatMethod(env, res, g_float_val);
            if (!(*env)->ExceptionCheck(env)) memcpy(&f->ret_f, &fv, sizeof(float));
            break;
        }
        case 'D': {
            double dv = (*env)->CallDoubleMethod(env, res, g_double_val);
            if (!(*env)->ExceptionCheck(env)) f->ret_f = dv;
            break;
        }
    }
    (*env)->DeleteLocalRef(env, res);
}

static void* find_sym_via_self_maps(const char* lib_suffix, const char* sym_name);
static int ends_with(const char* s, const char* suffix);

#define ASENSOR_TYPE_ACCELEROMETER_ID 1
#define ASENSOR_TYPE_STEP_DETECTOR_ID 18
#define ASENSOR_TYPE_STEP_COUNTER_ID 19
#define ASENSOR_TYPE_ACCEL_UNCAL_ID 35
#define MAX_STEP_TUBES 16

typedef struct {
    int32_t version;
    int32_t sensor;
    int32_t type;
    int32_t reserved0;
    int64_t timestamp;
    union {
        float data[16];
        uint64_t step_counter;
        uint64_t u64_data[8];
    };
    uint32_t flags;
    int32_t reserved1[3];
} MarsrutASensorEvent;

typedef char MarsrutASensorEventSizeCheck[(sizeof(MarsrutASensorEvent) == 104) ? 1 : -1];

typedef int64_t (*SensorQueueWriteFn)(const void* sp_tube, const MarsrutASensorEvent* events, size_t count);
typedef int (*BitTubeGetSendFdFn)(const void* tube);
typedef void (*RefBaseIncDecFn)(const void* ref, const void* id);

typedef struct {
    void* tube;
    int32_t handle;
    int32_t type;
} StepTubeEntry;

static pthread_mutex_t g_sensor_mutex = PTHREAD_MUTEX_INITIALIZER;
static int g_sensor_hook_installed = 0;
static SensorQueueWriteFn g_orig_seq_write = NULL;
static BitTubeGetSendFdFn g_bittube_get_send_fd = NULL;
static RefBaseIncDecFn g_ref_inc_strong = NULL;
static RefBaseIncDecFn g_ref_dec_strong = NULL;
static StepTubeEntry g_step_tubes[MAX_STEP_TUBES];

static volatile int g_step_active = 0;
static volatile int g_step_enabled = 0;
static volatile uint64_t g_step_total_cur = 0;
static volatile float g_step_stride_hz = 2.5f;
static volatile float g_step_speed_ms = 0.0f;

static uint64_t g_last_app_step_total = 0;
static uint64_t g_monotonic_step_counter = 0;
static uint64_t g_hw_step_anchor = 0;
static int g_has_hw_step_anchor = 0;
static const int g_ref_tag = 0x4D525354;

static double fast_sin_rad(double x) {
    const double two_pi = 6.28318530717958647692;
    const double pi = 3.14159265358979323846;
    x = x - (double)((int64_t)(x / two_pi)) * two_pi;
    if (x > pi) x -= two_pi;
    else if (x < -pi) x += two_pi;
    double x2 = x * x;
    return x * (1.0 - x2 * (1.0 / 6.0 - x2 * (1.0 / 120.0 - x2 / 5040.0)));
}

static double fast_cos_rad(double x) {
    return fast_sin_rad(x + 1.57079632679489661923);
}

static int64_t now_boottime_ns(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_BOOTTIME, &ts) != 0) {
        clock_gettime(CLOCK_MONOTONIC, &ts);
    }
    return (int64_t)ts.tv_sec * 1000000000LL + (int64_t)ts.tv_nsec;
}

static int is_tube_alive(void* tube) {
    if (!tube || !g_bittube_get_send_fd) return 0;
    int fd = g_bittube_get_send_fd(tube);
    if (fd < 0) return 0;
    struct pollfd pfd;
    pfd.fd = fd;
    pfd.events = 0;
    pfd.revents = 0;
    int pr = poll(&pfd, 1, 0);
    if (pr < 0) return 0;
    if (pfd.revents & (POLLERR | POLLHUP | POLLNVAL)) return 0;
    return 1;
}

static void release_all_step_tubes_locked(void) {
    for (int i = 0; i < MAX_STEP_TUBES; i++) {
        if (g_step_tubes[i].tube) {
            if (g_ref_dec_strong) g_ref_dec_strong(g_step_tubes[i].tube, &g_ref_tag);
            g_step_tubes[i].tube = NULL;
            g_step_tubes[i].handle = 0;
            g_step_tubes[i].type = 0;
        }
    }
}

static void track_step_tube(void* tube, int32_t handle, int32_t type) {
    if (!tube || !g_ref_inc_strong || !g_ref_dec_strong || !g_bittube_get_send_fd) return;
    if (pthread_mutex_trylock(&g_sensor_mutex) != 0) return;
    int empty_idx = -1;
    for (int i = 0; i < MAX_STEP_TUBES; i++) {
        void* cur = g_step_tubes[i].tube;
        if (cur) {
            if (!is_tube_alive(cur)) {
                g_ref_dec_strong(cur, &g_ref_tag);
                g_step_tubes[i].tube = NULL;
                g_step_tubes[i].handle = 0;
                g_step_tubes[i].type = 0;
            } else if (cur == tube && g_step_tubes[i].type == type) {
                g_step_tubes[i].handle = handle;
                pthread_mutex_unlock(&g_sensor_mutex);
                return;
            }
        }
        if (!g_step_tubes[i].tube && empty_idx < 0) {
            empty_idx = i;
        }
    }
    if (empty_idx < 0) {
        empty_idx = 0;
        if (g_step_tubes[0].tube) {
            g_ref_dec_strong(g_step_tubes[0].tube, &g_ref_tag);
            g_step_tubes[0].tube = NULL;
        }
    }
    g_ref_inc_strong(tube, &g_ref_tag);
    g_step_tubes[empty_idx].tube = tube;
    g_step_tubes[empty_idx].handle = handle;
    g_step_tubes[empty_idx].type = type;
    pthread_mutex_unlock(&g_sensor_mutex);
}

static int64_t hook_SensorEventQueue_write(const void* sp_tube, const MarsrutASensorEvent* events, size_t count) {
    if (!g_orig_seq_write) return -EINVAL;
    if (!events || count == 0) {
        return g_orig_seq_write(sp_tube, events, count);
    }

    void* tube = sp_tube ? *(void* const*)sp_tube : NULL;
    int active = g_step_active && g_step_enabled;
    float stride = g_step_stride_hz;
    float speed = g_step_speed_ms;
    if (stride < 0.5f) stride = 0.5f;

    int needs_rewrite = 0;
    for (size_t i = 0; i < count; i++) {
        int32_t tp = events[i].type;
        if (tp == ASENSOR_TYPE_STEP_COUNTER_ID || tp == ASENSOR_TYPE_STEP_DETECTOR_ID) {
            track_step_tube(tube, events[i].sensor, tp);
            if (tp == ASENSOR_TYPE_STEP_COUNTER_ID) {
                if (!g_has_hw_step_anchor) {
                    g_hw_step_anchor = events[i].step_counter;
                    g_has_hw_step_anchor = 1;
                    if (g_monotonic_step_counter < g_hw_step_anchor) {
                        g_monotonic_step_counter = g_hw_step_anchor;
                    }
                }
                if (active) needs_rewrite = 1;
            }
        } else if (active && speed > 0.2f &&
                   (tp == ASENSOR_TYPE_ACCELEROMETER_ID || tp == ASENSOR_TYPE_ACCEL_UNCAL_ID)) {
            needs_rewrite = 1;
        }
    }

    if (!needs_rewrite) {
        return g_orig_seq_write(sp_tube, events, count);
    }

    MarsrutASensorEvent tmp[32];
    size_t off = 0;
    int64_t total_written = 0;
    while (off < count) {
        size_t chunk = count - off;
        if (chunk > 32) chunk = 32;
        memcpy(tmp, events + off, chunk * sizeof(MarsrutASensorEvent));
        for (size_t k = 0; k < chunk; k++) {
            int32_t tp = tmp[k].type;
            if (tp == ASENSOR_TYPE_STEP_COUNTER_ID) {
                uint64_t cur_val = g_monotonic_step_counter;
                if (tmp[k].step_counter > cur_val) {
                    cur_val = tmp[k].step_counter;
                    g_monotonic_step_counter = cur_val;
                }
                tmp[k].step_counter = cur_val;
            } else if ((tp == ASENSOR_TYPE_ACCELEROMETER_ID || tp == ASENSOR_TYPE_ACCEL_UNCAL_ID)
                       && speed > 0.2f) {
                double t_sec = (double)tmp[k].timestamp * 1e-9;
                double phase = t_sec * 6.283185307179586 * (double)stride;
                double amp = speed > 2.8f ? 1.55 : 0.95;
                tmp[k].data[0] += (float)(0.35 * amp * fast_cos_rad(phase * 0.5));
                tmp[k].data[1] += (float)(0.70 * amp * fast_sin_rad(phase));
                tmp[k].data[2] += (float)(1.35 * amp * fast_sin_rad(phase * 2.0));
            }
        }
        int64_t w = g_orig_seq_write(sp_tube, tmp, chunk);
        if (w < 0) {
            return total_written > 0 ? total_written : w;
        }
        total_written += w;
        off += chunk;
    }
    return total_written;
}

static int query_addr_writable(uintptr_t addr, int* out_is_writable) {
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    char line[512];
    int found = 0;
    while (fgets(line, sizeof(line), f)) {
        uintptr_t start = 0, end = 0;
        char perms[8] = {0};
        if (sscanf(line, "%lx-%lx %7s", &start, &end, perms) >= 3) {
            if (addr >= start && addr < end) {
                *out_is_writable = (perms[1] == 'w') ? 1 : 0;
                found = 1;
                break;
            }
        }
    }
    fclose(f);
    return found;
}

static void** find_elf_got_slot(uintptr_t base, const char* const* sym_names, int sym_count) {
    const Elf64_Ehdr* eh = (const Elf64_Ehdr*)base;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64) {
        return NULL;
    }
    const Elf64_Phdr* ph = (const Elf64_Phdr*)(base + eh->e_phoff);
    uintptr_t min_vaddr = UINTPTR_MAX;
    const Elf64_Dyn* dyn = NULL;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD && ph[i].p_vaddr < min_vaddr) {
            min_vaddr = ph[i].p_vaddr;
        }
    }
    if (min_vaddr == UINTPTR_MAX) min_vaddr = 0;
    uintptr_t load_bias = base - min_vaddr;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_DYNAMIC) {
            dyn = (const Elf64_Dyn*)(load_bias + ph[i].p_vaddr);
            break;
        }
    }
    if (!dyn) return NULL;

    uintptr_t symtab_raw = 0, strtab_raw = 0, jmprel_raw = 0, rela_raw = 0;
    size_t pltrelsz = 0, relasz = 0;
    for (const Elf64_Dyn* d = dyn; d->d_tag != DT_NULL; d++) {
        if (d->d_tag == DT_SYMTAB) symtab_raw = (uintptr_t)d->d_un.d_ptr;
        else if (d->d_tag == DT_STRTAB) strtab_raw = (uintptr_t)d->d_un.d_ptr;
        else if (d->d_tag == DT_JMPREL) jmprel_raw = (uintptr_t)d->d_un.d_ptr;
        else if (d->d_tag == DT_PLTRELSZ) pltrelsz = (size_t)d->d_un.d_val;
        else if (d->d_tag == DT_RELA) rela_raw = (uintptr_t)d->d_un.d_ptr;
        else if (d->d_tag == DT_RELASZ) relasz = (size_t)d->d_un.d_val;
    }
    if (!symtab_raw || !strtab_raw) return NULL;
    const Elf64_Sym* syms = (const Elf64_Sym*)(symtab_raw < base ? load_bias + symtab_raw : symtab_raw);
    const char* strtab = (const char*)(strtab_raw < base ? load_bias + strtab_raw : strtab_raw);

    const uintptr_t tables[2] = { jmprel_raw, rela_raw };
    const size_t sizes[2] = { pltrelsz, relasz };
    for (int t = 0; t < 2; t++) {
        if (!tables[t] || sizes[t] < sizeof(Elf64_Rela)) continue;
        const Elf64_Rela* relas = (const Elf64_Rela*)(tables[t] < base ? load_bias + tables[t] : tables[t]);
        size_t n = sizes[t] / sizeof(Elf64_Rela);
        for (size_t i = 0; i < n; i++) {
            uint32_t rtype = (uint32_t)ELF64_R_TYPE(relas[i].r_info);
            if (rtype != R_AARCH64_JUMP_SLOT && rtype != R_AARCH64_GLOB_DAT) continue;
            uint32_t sidx = (uint32_t)ELF64_R_SYM(relas[i].r_info);
            const char* name = strtab + syms[sidx].st_name;
            for (int k = 0; k < sym_count; k++) {
                if (strcmp(name, sym_names[k]) == 0) {
                    return (void**)(load_bias + relas[i].r_offset);
                }
            }
        }
    }
    return NULL;
}

static jboolean JNICALL nativeInitSensorHook(JNIEnv* env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&g_sensor_mutex);
    if (g_sensor_hook_installed) {
        pthread_mutex_unlock(&g_sensor_mutex);
        return JNI_TRUE;
    }

    FILE* f = fopen("/proc/self/maps", "r");
    uintptr_t sensor_base = 0;
    if (f) {
        char line[512];
        while (fgets(line, sizeof(line), f)) {
            uintptr_t start = 0, end = 0, off = 0;
            char perms[8] = {0}, dev[16] = {0}, mapped[256] = {0};
            unsigned long inode = 0;
            if (sscanf(line, "%lx-%lx %7s %lx %15s %lu %255s",
                       &start, &end, perms, &off, dev, &inode, mapped) >= 7) {
                if (off == 0 && perms[0] == 'r' && ends_with(mapped, "/libsensorservice.so")) {
                    sensor_base = start;
                    break;
                }
            }
        }
        fclose(f);
    }
    if (!sensor_base) {
        pthread_mutex_unlock(&g_sensor_mutex);
        ALOGE("libsensorservice.so not loaded in process");
        return JNI_FALSE;
    }

    static const char* const kWriteSyms[] = {
        "_ZN7android16SensorEventQueue5writeERKNS_2spINS_7BitTubeEEEPK12ASensorEventm",
        "_ZN7android16SensorEventQueue5writeERKNS_2spINS_7BitTubeEEEPK12ASensorEventj"
    };
    void** got_slot = find_elf_got_slot(sensor_base, kWriteSyms, 2);
    if (!got_slot) {
        pthread_mutex_unlock(&g_sensor_mutex);
        ALOGE("SensorEventQueue::write GOT slot not found in libsensorservice.so");
        return JNI_FALSE;
    }

    g_bittube_get_send_fd = (BitTubeGetSendFdFn)find_sym_via_self_maps(
            "/libsensor.so", "_ZNK7android7BitTube9getSendFdEv");
    g_ref_inc_strong = (RefBaseIncDecFn)find_sym_via_self_maps(
            "/libutils.so", "_ZNK7android7RefBase9incStrongEPKv");
    g_ref_dec_strong = (RefBaseIncDecFn)find_sym_via_self_maps(
            "/libutils.so", "_ZNK7android7RefBase9decStrongEPKv");

    long psz = sysconf(_SC_PAGESIZE);
    if (psz <= 0) psz = 4096;
    uintptr_t page_start = (uintptr_t)got_slot & ~((uintptr_t)psz - 1u);
    int was_writable = 1;
    query_addr_writable((uintptr_t)got_slot, &was_writable);

    if (!was_writable && mprotect((void*)page_start, (size_t)psz, PROT_READ | PROT_WRITE) != 0) {
        pthread_mutex_unlock(&g_sensor_mutex);
        ALOGE("mprotect GOT RW failed: errno=%d", errno);
        return JNI_FALSE;
    }

    void* orig = *got_slot;
    if (orig != (void*)hook_SensorEventQueue_write) {
        g_orig_seq_write = (SensorQueueWriteFn)orig;
        __sync_synchronize();
        *got_slot = (void*)hook_SensorEventQueue_write;
        __sync_synchronize();
    }
    if (!was_writable) {
        mprotect((void*)page_start, (size_t)psz, PROT_READ);
    }

    g_sensor_hook_installed = (g_orig_seq_write != NULL) ? 1 : 0;
    ALOGI("Sensor GOT hook installed: slot=%p orig=%p sendFd=%p ref=(%p/%p)",
          (void*)got_slot, (void*)g_orig_seq_write, (void*)g_bittube_get_send_fd,
          (void*)g_ref_inc_strong, (void*)g_ref_dec_strong);

    pthread_mutex_unlock(&g_sensor_mutex);
    return g_sensor_hook_installed ? JNI_TRUE : JNI_FALSE;
}

static void JNICALL nativePushSensorStep(
        JNIEnv* env, jclass cls,
        jboolean active, jboolean stepEnabled, jlong stepTotal, jfloat strideHz, jfloat speed) {
    (void)env; (void)cls;
    uint64_t new_total = (stepTotal > 0) ? (uint64_t)stepTotal : 0ULL;

    pthread_mutex_lock(&g_sensor_mutex);
    g_step_active = active ? 1 : 0;
    g_step_enabled = stepEnabled ? 1 : 0;
    g_step_stride_hz = strideHz;
    g_step_speed_ms = speed;

    if (!active || !stepEnabled) {
        g_last_app_step_total = new_total;
        release_all_step_tubes_locked();
        pthread_mutex_unlock(&g_sensor_mutex);
        return;
    }

    uint64_t delta = 0;
    if (new_total > g_last_app_step_total) {
        delta = new_total - g_last_app_step_total;
    } else if (new_total < g_last_app_step_total) {
        delta = new_total;
    }
    g_last_app_step_total = new_total;
    g_step_total_cur = new_total;

    if (delta > 0 && g_orig_seq_write) {
        g_monotonic_step_counter += delta;
        int64_t ts_ns = now_boottime_ns();
        for (int i = 0; i < MAX_STEP_TUBES; i++) {
            void* tube = g_step_tubes[i].tube;
            if (!tube) continue;
            if (!is_tube_alive(tube)) {
                if (g_ref_dec_strong) g_ref_dec_strong(tube, &g_ref_tag);
                g_step_tubes[i].tube = NULL;
                continue;
            }
            if (g_step_tubes[i].type == ASENSOR_TYPE_STEP_COUNTER_ID) {
                MarsrutASensorEvent ev;
                memset(&ev, 0, sizeof(ev));
                ev.version = (int32_t)sizeof(MarsrutASensorEvent);
                ev.sensor = g_step_tubes[i].handle;
                ev.type = ASENSOR_TYPE_STEP_COUNTER_ID;
                ev.timestamp = ts_ns;
                ev.step_counter = g_monotonic_step_counter;
                int64_t wr = g_orig_seq_write(&tube, &ev, 1);
                if (wr < 0 && wr != -EAGAIN) {
                    if (g_ref_dec_strong) g_ref_dec_strong(tube, &g_ref_tag);
                    g_step_tubes[i].tube = NULL;
                }
            } else if (g_step_tubes[i].type == ASENSOR_TYPE_STEP_DETECTOR_ID) {
                uint64_t pulses = delta > 4 ? 4 : delta;
                for (uint64_t p = 0; p < pulses; p++) {
                    MarsrutASensorEvent ev;
                    memset(&ev, 0, sizeof(ev));
                    ev.version = (int32_t)sizeof(MarsrutASensorEvent);
                    ev.sensor = g_step_tubes[i].handle;
                    ev.type = ASENSOR_TYPE_STEP_DETECTOR_ID;
                    ev.timestamp = ts_ns + (int64_t)(p * 1000LL);
                    ev.data[0] = 1.0f;
                    int64_t wr = g_orig_seq_write(&tube, &ev, 1);
                    if (wr < 0 && wr != -EAGAIN) {
                        if (g_ref_dec_strong) g_ref_dec_strong(tube, &g_ref_tag);
                        g_step_tubes[i].tube = NULL;
                        break;
                    }
                }
            }
        }
    }
    pthread_mutex_unlock(&g_sensor_mutex);
}

static void* resolve_quick_generic_jni_trampoline(void) {
    void* fn = find_sym_via_self_maps("/libart.so", "_ZNK3art11ClassLinker21IsQuickGenericJniStubEPKv");
    if (!fn) {
        ALOGE("IsQuickGenericJniStub symbol not found in libart.so");
        return NULL;
    }
    const uint32_t* insns = (const uint32_t*)fn;
    uint64_t adrp_val[32] = {0};
    uint8_t adrp_ok[32] = {0};
    for (int i = 0; i < 16; i++) {
        uint32_t insn = insns[i];
        uintptr_t pc = (uintptr_t)&insns[i];
        if ((insn & 0x9F000000u) == 0x90000000u) {
            uint32_t rd = insn & 0x1Fu;
            uint64_t immlo = (insn >> 29) & 0x3u;
            int64_t immhi = ((int64_t)((int32_t)(insn << 8))) >> 13;
            int64_t page_off = ((immhi << 2) | (int64_t)immlo) << 12;
            adrp_val[rd] = (uint64_t)((pc & ~0xFFFull) + page_off);
            adrp_ok[rd] = 1;
        } else if ((insn & 0xFF800000u) == 0x91000000u) {
            uint32_t rn = (insn >> 5) & 0x1Fu;
            if (adrp_ok[rn]) {
                uint64_t imm12 = (insn >> 10) & 0xFFFull;
                if ((insn >> 22) & 1u) imm12 <<= 12;
                uintptr_t target = (uintptr_t)(adrp_val[rn] + imm12);
                ALOGI("Decoded art_quick_generic_jni_trampoline=%p from IsQuickGenericJniStub=%p",
                      (void*)target, fn);
                return (void*)target;
            }
        }
    }
    return NULL;
}

static int init_backup_bank_slots(JNIEnv* env, jclass bridgeCls) {
    if (g_backup_slot_count == MAX_HOOKS && g_backup_bank_cls != NULL) {
        return 1;
    }
    jclass clsCls = (*env)->FindClass(env, "java/lang/Class");
    jclass clCls = (*env)->FindClass(env, "java/lang/ClassLoader");
    jmethodID getClMid = clsCls ? (*env)->GetMethodID(env, clsCls, "getClassLoader", "()Ljava/lang/ClassLoader;") : NULL;
    jmethodID loadClsMid = clCls ? (*env)->GetMethodID(env, clCls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;") : NULL;
    jobject modCl = (getClMid && bridgeCls) ? (*env)->CallObjectMethod(env, bridgeCls, getClMid) : NULL;
    clear_exception_if_any(env);

    jclass bankCls = NULL;
    if (modCl && loadClsMid) {
        jstring bankName = (*env)->NewStringUTF(env, "com.marsrut.studio.hook.BackupBank");
        bankCls = (jclass)(*env)->CallObjectMethod(env, modCl, loadClsMid, bankName);
        if (bankName) (*env)->DeleteLocalRef(env, bankName);
        clear_exception_if_any(env);
    }
    if (!bankCls) {
        bankCls = (*env)->FindClass(env, "com/marsrut/studio/hook/BackupBank");
        clear_exception_if_any(env);
    }
    if (modCl) (*env)->DeleteLocalRef(env, modCl);
    if (clCls) (*env)->DeleteLocalRef(env, clCls);
    if (clsCls) (*env)->DeleteLocalRef(env, clsCls);

    if (!bankCls) {
        ALOGE("Failed to load BackupBank class");
        return 0;
    }

    // Ensure BackupBank completes <clinit> cleanly before any ArtMethod slot is reused.
    jmethodID touchMid = (*env)->GetStaticMethodID(env, bankCls, "touch", "()V");
    if (!touchMid || (*env)->ExceptionCheck(env)) {
        clear_exception_if_any(env);
        (*env)->DeleteLocalRef(env, bankCls);
        ALOGE("BackupBank.touch() missing");
        return 0;
    }
    (*env)->CallStaticVoidMethod(env, bankCls, touchMid);
    if ((*env)->ExceptionCheck(env)) {
        clear_exception_if_any(env);
        (*env)->DeleteLocalRef(env, bankCls);
        ALOGE("BackupBank.touch() threw");
        return 0;
    }

    g_backup_bank_cls = (jclass)(*env)->NewGlobalRef(env, bankCls);
    (*env)->DeleteLocalRef(env, bankCls);
    if (!g_backup_bank_cls) return 0;

    int count = 0;
    for (int i = 0; i < MAX_HOOKS; i++) {
        char mname[16];
        snprintf(mname, sizeof(mname), "b%d", i);
        jmethodID mid = (*env)->GetStaticMethodID(env, g_backup_bank_cls, mname, "()V");
        if (!mid || (*env)->ExceptionCheck(env)) {
            clear_exception_if_any(env);
            break;
        }
        jobject rm = (*env)->ToReflectedMethod(env, g_backup_bank_cls, mid, JNI_TRUE);
        if (!rm || (*env)->ExceptionCheck(env)) {
            clear_exception_if_any(env);
            if (rm) (*env)->DeleteLocalRef(env, rm);
            break;
        }
        void* slotArt = (void*)(uintptr_t)(*env)->GetLongField(env, rm, g_art_method_fid);
        (*env)->DeleteLocalRef(env, rm);
        if (!slotArt) break;
        g_backup_slots[i] = slotArt;
        count++;
    }
    g_backup_slot_count = count;
    return count == MAX_HOOKS;
}

static jboolean JNICALL nativeInitArtEngine(JNIEnv* env, jclass cls, jclass probeCls) {
    pthread_mutex_lock(&g_mutex);
    if (g_generic_jni_trampoline != NULL) {
        pthread_mutex_unlock(&g_mutex);
        return JNI_TRUE;
    }
    (*env)->GetJavaVM(env, &g_vm);
    g_bridge_cls = (jclass)(*env)->NewGlobalRef(env, cls);
    g_on_dispatch_mid = (*env)->GetStaticMethodID(
            env, cls, "onNativeDispatch", "(ILjava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;");
    init_cached_jni(env);

    if (!g_art_method_fid || !probeCls) {
        pthread_mutex_unlock(&g_mutex);
        return JNI_FALSE;
    }

    JNINativeMethod nm = { "m3", "(IJ)V", (void*)probe_native_dummy };
    if ((*env)->RegisterNatives(env, probeCls, &nm, 1) != 0) {
        clear_exception_if_any(env);
        pthread_mutex_unlock(&g_mutex);
        return JNI_FALSE;
    }

    jmethodID mid1 = (*env)->GetStaticMethodID(env, probeCls, "m1", "()V");
    jmethodID mid2 = (*env)->GetStaticMethodID(env, probeCls, "m2", "()V");
    jmethodID mid3 = (*env)->GetStaticMethodID(env, probeCls, "m3", "(IJ)V");
    jobject r1 = (*env)->ToReflectedMethod(env, probeCls, mid1, JNI_TRUE);
    jobject r2 = (*env)->ToReflectedMethod(env, probeCls, mid2, JNI_TRUE);
    jobject r3 = (*env)->ToReflectedMethod(env, probeCls, mid3, JNI_TRUE);

    uintptr_t p1 = (uintptr_t)(*env)->GetLongField(env, r1, g_art_method_fid);
    uintptr_t p2 = (uintptr_t)(*env)->GetLongField(env, r2, g_art_method_fid);
    uintptr_t p3 = (uintptr_t)(*env)->GetLongField(env, r3, g_art_method_fid);
    jint di1 = r1 ? (*env)->GetIntField(env, r1, g_dex_idx_fid) : -1;
    jint di2 = r2 ? (*env)->GetIntField(env, r2, g_dex_idx_fid) : -1;
    jint di3 = r3 ? (*env)->GetIntField(env, r3, g_dex_idx_fid) : -1;
    if (r1) (*env)->DeleteLocalRef(env, r1);
    if (r2) (*env)->DeleteLocalRef(env, r2);
    if (r3) (*env)->DeleteLocalRef(env, r3);

    uintptr_t d12 = p2 > p1 ? p2 - p1 : p1 - p2;
    uintptr_t d23 = p3 > p2 ? p3 - p2 : p2 - p3;
    uintptr_t d13 = p3 > p1 ? p3 - p1 : p1 - p3;
    size_t sz = d12;
    if (d23 && (!sz || d23 < sz)) sz = d23;
    if (d13 && (!sz || d13 < sz)) sz = d13;
    g_art_size = sz;

    for (size_t off = 0; off + 4 <= sz; off += 4) {
        uint32_t v1 = *(uint32_t*)(p1 + off) & 0x0FFFu;
        uint32_t v2 = *(uint32_t*)(p2 + off) & 0x0FFFu;
        uint32_t v3 = *(uint32_t*)(p3 + off) & 0x0FFFu;
        if (v1 == 0x001au && v2 == 0x0009u && v3 == 0x0109u) {
            g_off_acc = (int)off;
            break;
        }
    }
    // dex_method_index_ must match the original class's oat method table. The
    // BackupBank slots have their own (much larger) indices; if we leave them in
    // the copied ArtMethod, ART aborts with "method_index < num_methods_" when
    // stack-walking a hooked framework method.
    for (size_t off = 0; off + 4 <= sz; off += 4) {
        if (*(jint*)(p1 + off) == di1 && *(jint*)(p2 + off) == di2 && *(jint*)(p3 + off) == di3) {
            g_off_dex = (int)off;
            break;
        }
    }
    if (g_off_dex < 0) {
        for (size_t off = 0; off + 2 <= sz; off += 2) {
            if (*(uint16_t*)(p1 + off) == (uint16_t)di1 &&
                *(uint16_t*)(p2 + off) == (uint16_t)di2 &&
                *(uint16_t*)(p3 + off) == (uint16_t)di3) {
                g_off_dex = (int)off;
                g_dex_wide = 0;
                break;
            }
        }
    }
    for (size_t off = 0; off + 8 <= sz; off += 8) {
        if (*(uintptr_t*)(p3 + off) == (uintptr_t)probe_native_dummy) {
            g_off_jni = (int)off;
            g_off_quick = (int)(off + 8);
            break;
        }
    }

    g_generic_jni_trampoline = resolve_quick_generic_jni_trampoline();
    if (!g_generic_jni_trampoline && g_off_quick > 0) {
        g_generic_jni_trampoline = *(void**)(p3 + g_off_quick);
    }
    g_art_copy_from = (ArtCopyFromFn)find_sym_via_self_maps(
            "/libart.so", "_ZN3art9ArtMethod8CopyFromEPS0_NS_11PointerSizeE");
    int bankOk = init_backup_bank_slots(env, cls);

    ALOGI("ART probed: size=%zu acc=%d dex=%d(wide=%d) di=%d/%d/%d jni=%d quick=%d tramp=%p copyFrom=%p bank=%d/%d",
          g_art_size, g_off_acc, g_off_dex, g_dex_wide, (int)di1, (int)di2, (int)di3,
          g_off_jni, g_off_quick, g_generic_jni_trampoline,
          (void*)g_art_copy_from, g_backup_slot_count, MAX_HOOKS);

    int ok = (g_art_size >= 24 && g_off_acc >= 0 && g_off_dex >= 0 && g_off_jni >= 0 && g_off_quick >= 0 &&
              g_generic_jni_trampoline != NULL && bankOk);
    if (!ok) {
        g_generic_jni_trampoline = NULL;
    }
    pthread_mutex_unlock(&g_mutex);
    return ok ? JNI_TRUE : JNI_FALSE;
}

static jobject JNICALL nativeHookMember(JNIEnv* env, jclass cls, jobject member, jintArray outSlotIdx) {
    (void)cls;
    pthread_mutex_lock(&g_mutex);
    if (g_next_slot >= MAX_HOOKS || !g_generic_jni_trampoline || !member) {
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }

    uintptr_t origPtr = (uintptr_t)(*env)->GetLongField(env, member, g_art_method_fid);
    if (!origPtr) {
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }
    for (int i = 0; i < g_next_slot; i++) {
        if ((uintptr_t)g_slots[i].orig_art == origPtr) {
            if (outSlotIdx && (*env)->GetArrayLength(env, outSlotIdx) > 0) {
                jint val = i;
                (*env)->SetIntArrayRegion(env, outSlotIdx, 0, 1, &val);
            }
            jobject existing = (*env)->NewLocalRef(env, g_slots[i].backup_method_ref);
            pthread_mutex_unlock(&g_mutex);
            return existing;
        }
    }

    uint32_t origFlags = *(uint32_t*)(origPtr + g_off_acc);
    if ((origFlags & ACC_ABSTRACT) != 0) {
        ALOGE("Skipping abstract method hook");
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }

    int idx = g_next_slot;
    void* backupArt = (idx < g_backup_slot_count) ? g_backup_slots[idx] : NULL;
    if (!backupArt) {
        ALOGE("No BackupBank ArtMethod slot available for idx=%d", idx);
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }

    HookSlot* s = &g_slots[idx];
    memset(s, 0, sizeof(*s));
    s->used = 1;
    s->is_ctor = (*env)->IsInstanceOf(env, member, g_ctor_cls) ? 1 : 0;

    jmethodID getMod = (*env)->GetMethodID(env, g_exec_cls, "getModifiers", "()I");
    int mods = (*env)->CallIntMethod(env, member, getMod);
    s->is_static = (!s->is_ctor && (mods & (int)ACC_STATIC)) ? 1 : 0;

    jmethodID getParamTypes = (*env)->GetMethodID(env, g_exec_cls, "getParameterTypes", "()[Ljava/lang/Class;");
    jobjectArray ptArr = (jobjectArray)(*env)->CallObjectMethod(env, member, getParamTypes);
    int rawParamCount = ptArr ? (*env)->GetArrayLength(env, ptArr) : 0;
    if (rawParamCount > MAX_PARAMS) {
        if (ptArr) (*env)->DeleteLocalRef(env, ptArr);
        memset(s, 0, sizeof(*s));
        ALOGE("Too many parameters (%d > %d)", rawParamCount, MAX_PARAMS);
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }
    s->param_count = rawParamCount;

    jclass clsCls = (*env)->FindClass(env, "java/lang/Class");
    jmethodID getNameMid = (*env)->GetMethodID(env, clsCls, "getName", "()Ljava/lang/String;");
    for (int i = 0; i < s->param_count; i++) {
        jobject pcls = (*env)->GetObjectArrayElement(env, ptArr, i);
        jstring pname = (jstring)(*env)->CallObjectMethod(env, pcls, getNameMid);
        const char* utf = (*env)->GetStringUTFChars(env, pname, NULL);
        s->param_types[i] = classify_java_type(utf);
        (*env)->ReleaseStringUTFChars(env, pname, utf);
        (*env)->DeleteLocalRef(env, pname);
        (*env)->DeleteLocalRef(env, pcls);
    }
    if (ptArr) (*env)->DeleteLocalRef(env, ptArr);

    if (s->is_ctor) {
        s->ret_type = 'V';
    } else {
        jmethodID getRet = (*env)->GetMethodID(env, g_method_cls, "getReturnType", "()Ljava/lang/Class;");
        jobject rcls = (*env)->CallObjectMethod(env, member, getRet);
        jstring rname = (jstring)(*env)->CallObjectMethod(env, rcls, getNameMid);
        const char* rutf = (*env)->GetStringUTFChars(env, rname, NULL);
        s->ret_type = classify_java_type(rutf);
        (*env)->ReleaseStringUTFChars(env, rname, rutf);
        (*env)->DeleteLocalRef(env, rname);
        (*env)->DeleteLocalRef(env, rcls);
    }
    if (clsCls) (*env)->DeleteLocalRef(env, clsCls);

    void* origArt = (void*)origPtr;
    if (g_art_copy_from) {
        g_art_copy_from(backupArt, origArt, (uint32_t)sizeof(void*));
    } else {
        memcpy(backupArt, origArt, g_art_size);
    }
    // Keep the backup's oat method index consistent with the original declaring class.
    if (g_off_dex >= 0) {
        jint origDex = (*env)->GetIntField(env, member, g_dex_idx_fid);
        ALOGI("Hook idx=%d origDex=%d backupDexBefore=%d wide=%d", idx, (int)origDex,
              g_dex_wide ? *(jint*)((uintptr_t)backupArt + g_off_dex)
                         : (jint)*(uint16_t*)((uintptr_t)backupArt + g_off_dex),
              g_dex_wide);
        if (g_dex_wide) *(jint*)((uintptr_t)backupArt + g_off_dex) = origDex;
        else *(uint16_t*)((uintptr_t)backupArt + g_off_dex) = (uint16_t)origDex;
        ALOGI("Hook idx=%d backupDexAfter=%d", idx,
              g_dex_wide ? *(jint*)((uintptr_t)backupArt + g_off_dex)
                         : (jint)*(uint16_t*)((uintptr_t)backupArt + g_off_dex));
    } else {
        ALOGE("Hook idx=%d dex offset unknown - oat index mismatch risk", idx);
    }
    s->orig_art = origArt;
    s->backup_art = backupArt;

    // Make backup direct (ACC_PRIVATE for non-static non-ctor virtual methods, else ACC_PUBLIC)
    uint32_t bflags = *(uint32_t*)((uintptr_t)backupArt + g_off_acc);
    if (!s->is_static && !s->is_ctor) {
        bflags = (bflags & ~0x0005u) | ACC_PRIVATE;
    } else {
        bflags = (bflags & ~0x0006u) | ACC_PUBLIC;
    }
    if ((bflags & ACC_NATIVE) == 0) {
        bflags |= 0x00080000u; // kAccSkipAccessChecks (valid only on non-native ArtMethod)
    }
    *(uint32_t*)((uintptr_t)backupArt + g_off_acc) = bflags;
    __builtin___clear_cache((char*)backupArt, (char*)backupArt + g_art_size);

    jobject backupMethod = (*env)->AllocObject(env, g_method_cls);
    (*env)->SetIntField(env, backupMethod, g_acc_fid, ((*env)->GetIntField(env, member, g_acc_fid) & ~0x0006) | 0x0001);
    jobject declClsObj = (*env)->GetObjectField(env, member, g_decl_fid);
    jobject declOvObj = (*env)->GetObjectField(env, member, g_decl_ov_fid);
    jobject paramsObj = (*env)->GetObjectField(env, member, g_params_fid);
    (*env)->SetObjectField(env, backupMethod, g_decl_fid, declClsObj);
    (*env)->SetObjectField(env, backupMethod, g_decl_ov_fid, declOvObj);
    (*env)->SetIntField(env, backupMethod, g_dex_idx_fid, (*env)->GetIntField(env, member, g_dex_idx_fid));
    (*env)->SetBooleanField(env, backupMethod, g_has_real_fid, (*env)->GetBooleanField(env, member, g_has_real_fid));
    (*env)->SetObjectField(env, backupMethod, g_params_fid, paramsObj);
    (*env)->SetBooleanField(env, backupMethod, g_ov_fid, JNI_TRUE);
    (*env)->SetLongField(env, backupMethod, g_art_method_fid, (jlong)(uintptr_t)backupArt);
    if (declClsObj) (*env)->DeleteLocalRef(env, declClsObj);
    if (declOvObj) (*env)->DeleteLocalRef(env, declOvObj);
    if (paramsObj) (*env)->DeleteLocalRef(env, paramsObj);

    s->backup_method_ref = (*env)->NewGlobalRef(env, backupMethod);

    g_next_slot++;

    if (outSlotIdx && (*env)->GetArrayLength(env, outSlotIdx) > 0) {
        jint val = idx;
        (*env)->SetIntArrayRegion(env, outSlotIdx, 0, 1, &val);
    }

    // Publish backup state cleanly before redirecting orig ArtMethod to generic JNI stub.
    __sync_synchronize();
    *(void**)((uintptr_t)origArt + g_off_jni) = marsrut_hook_stubs[idx];
    *(void**)((uintptr_t)origArt + g_off_quick) = g_generic_jni_trampoline;
    uint32_t flags = (origFlags & 0x000310FFu) | ACC_NATIVE;
    *(uint32_t*)((uintptr_t)origArt + g_off_acc) = flags;
    __builtin___clear_cache((char*)origArt, (char*)origArt + g_art_size);
    __sync_synchronize();

    pthread_mutex_unlock(&g_mutex);
    return backupMethod;
}

/**
 * FL/LHooker-style hook: patch only the target's JNI/quick entry points, and use a REAL
 * Java method (declared in our payload) as the backup container. Only the quick entry of
 * that real method is replaced with the target's original quick entry, so its declaring
 * class and dex_method_index stay valid -> no ART oat "method_index < num_methods_" abort.
 * Returns the slot index and the backup Method to invoke for original behaviour.
 */
static jobject JNICALL nativeHookMemberWithCopy(JNIEnv* env, jclass cls,
                                                jobject member, jobject copyMethod, jintArray outSlotIdx) {
    (void)cls;
    pthread_mutex_lock(&g_mutex);
    if (g_next_slot >= MAX_HOOKS || !g_generic_jni_trampoline || !member || !copyMethod ||
        g_off_jni < 0 || g_off_quick < 0 || g_off_acc < 0) {
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }
    uintptr_t origPtr = (uintptr_t)(*env)->GetLongField(env, member, g_art_method_fid);
    uintptr_t copyPtr = (uintptr_t)(*env)->GetLongField(env, copyMethod, g_art_method_fid);
    if (!origPtr || !copyPtr) {
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }
    int idx = g_next_slot;
    HookSlot* s = &g_slots[idx];
    memset(s, 0, sizeof(*s));
    s->used = 1;
    s->is_ctor = (*env)->IsInstanceOf(env, member, g_ctor_cls) ? 1 : 0;

    jmethodID getMod = (*env)->GetMethodID(env, g_exec_cls, "getModifiers", "()I");
    int mods = (*env)->CallIntMethod(env, member, getMod);
    s->is_static = (!s->is_ctor && (mods & (int)ACC_STATIC)) ? 1 : 0;

    jmethodID getParamTypes = (*env)->GetMethodID(env, g_exec_cls, "getParameterTypes", "()[Ljava/lang/Class;");
    jobjectArray ptArr = (jobjectArray)(*env)->CallObjectMethod(env, member, getParamTypes);
    int rawParamCount = ptArr ? (*env)->GetArrayLength(env, ptArr) : 0;
    if (rawParamCount > MAX_PARAMS) {
        if (ptArr) (*env)->DeleteLocalRef(env, ptArr);
        memset(s, 0, sizeof(*s));
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }
    s->param_count = rawParamCount;
    jclass clsCls = (*env)->FindClass(env, "java/lang/Class");
    jmethodID getNameMid = (*env)->GetMethodID(env, clsCls, "getName", "()Ljava/lang/String;");
    for (int i = 0; i < s->param_count; i++) {
        jobject pcls = (*env)->GetObjectArrayElement(env, ptArr, i);
        jstring pname = (jstring)(*env)->CallObjectMethod(env, pcls, getNameMid);
        const char* utf = (*env)->GetStringUTFChars(env, pname, NULL);
        s->param_types[i] = classify_java_type(utf);
        (*env)->ReleaseStringUTFChars(env, pname, utf);
        (*env)->DeleteLocalRef(env, pname);
        (*env)->DeleteLocalRef(env, pcls);
    }
    if (ptArr) (*env)->DeleteLocalRef(env, ptArr);
    if (s->is_ctor) {
        s->ret_type = 'V';
    } else {
        jmethodID getRet = (*env)->GetMethodID(env, g_method_cls, "getReturnType", "()Ljava/lang/Class;");
        jobject rcls = (jobject)(*env)->CallObjectMethod(env, member, getRet);
        jstring rname = (jstring)(*env)->CallObjectMethod(env, rcls, getNameMid);
        const char* rutf = (*env)->GetStringUTFChars(env, rname, NULL);
        s->ret_type = classify_java_type(rutf);
        (*env)->ReleaseStringUTFChars(env, rname, rutf);
        (*env)->DeleteLocalRef(env, rname);
        (*env)->DeleteLocalRef(env, rcls);
    }
    if (clsCls) (*env)->DeleteLocalRef(env, clsCls);

    // Keep the copy method's own declaring class / dex index / flags. Borrow only the
    // original code entry so Method.invoke(copy) executes the original implementation.
    void* origQuick = *(void**)((uintptr_t)origPtr + g_off_quick);
    void* origJni = *(void**)((uintptr_t)origPtr + g_off_jni);
    *(void**)((uintptr_t)copyPtr + g_off_quick) = origQuick;
    *(void**)((uintptr_t)copyPtr + g_off_jni) = origJni;
    __builtin___clear_cache((char*)copyPtr, (char*)copyPtr + g_art_size);

    s->orig_art = (void*)origPtr;
    s->backup_art = (void*)copyPtr;
    s->backup_method_ref = (*env)->NewGlobalRef(env, copyMethod);

    // Redirect the real target to our generic-JNI dispatcher.
    uint32_t origFlags = *(uint32_t*)((uintptr_t)origPtr + g_off_acc);
    if ((origFlags & ACC_ABSTRACT) != 0) {
        (*env)->DeleteGlobalRef(env, s->backup_method_ref);
        memset(s, 0, sizeof(*s));
        pthread_mutex_unlock(&g_mutex);
        return NULL;
    }
    __sync_synchronize();
    *(void**)((uintptr_t)origPtr + g_off_jni) = marsrut_hook_stubs[idx];
    *(void**)((uintptr_t)origPtr + g_off_quick) = g_generic_jni_trampoline;
    *(uint32_t*)((uintptr_t)origPtr + g_off_acc) = (origFlags & 0x000310FFu) | ACC_NATIVE;
    __builtin___clear_cache((char*)origPtr, (char*)origPtr + g_art_size);
    __sync_synchronize();

    g_next_slot++;
    if (outSlotIdx && (*env)->GetArrayLength(env, outSlotIdx) > 0) {
        jint val = idx;
        (*env)->SetIntArrayRegion(env, outSlotIdx, 0, 1, &val);
    }
    pthread_mutex_unlock(&g_mutex);
    return (*env)->NewLocalRef(env, copyMethod);
}

typedef struct {
    char target_pkg[128];
    char apk_path[512];
} WorkerArgs;

static int ends_with(const char* s, const char* suffix) {
    if (!s || !suffix) return 0;
    size_t sl = strlen(s), xl = strlen(suffix);
    return sl >= xl && strcmp(s + (sl - xl), suffix) == 0;
}

static uint32_t gnu_hash_str(const char* s) {
    uint32_t h = 5381u;
    for (const unsigned char* p = (const unsigned char*)s; *p; p++) {
        h = (h << 5) + h + *p;
    }
    return h;
}

static void* find_elf_mem_sym(uintptr_t base, const char* sym_name) {
    const Elf64_Ehdr* eh = (const Elf64_Ehdr*)base;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64) {
        return NULL;
    }
    const Elf64_Phdr* ph = (const Elf64_Phdr*)(base + eh->e_phoff);
    uintptr_t min_vaddr = UINTPTR_MAX;
    const Elf64_Dyn* dyn = NULL;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD && ph[i].p_vaddr < min_vaddr) {
            min_vaddr = ph[i].p_vaddr;
        }
    }
    if (min_vaddr == UINTPTR_MAX) min_vaddr = 0;
    uintptr_t load_bias = base - min_vaddr;

    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_DYNAMIC) {
            dyn = (const Elf64_Dyn*)(load_bias + ph[i].p_vaddr);
            break;
        }
    }
    if (!dyn) return NULL;

    uintptr_t symtab_raw = 0, strtab_raw = 0, gnu_hash_raw = 0, sysv_hash_raw = 0;
    for (const Elf64_Dyn* d = dyn; d->d_tag != DT_NULL; d++) {
        if (d->d_tag == DT_SYMTAB) symtab_raw = (uintptr_t)d->d_un.d_ptr;
        else if (d->d_tag == DT_STRTAB) strtab_raw = (uintptr_t)d->d_un.d_ptr;
        else if (d->d_tag == DT_GNU_HASH) gnu_hash_raw = (uintptr_t)d->d_un.d_ptr;
        else if (d->d_tag == DT_HASH) sysv_hash_raw = (uintptr_t)d->d_un.d_ptr;
    }
    if (!symtab_raw || !strtab_raw) return NULL;

    const Elf64_Sym* syms = (const Elf64_Sym*)(symtab_raw < base ? load_bias + symtab_raw : symtab_raw);
    const char* strtab = (const char*)(strtab_raw < base ? load_bias + strtab_raw : strtab_raw);

    if (gnu_hash_raw) {
        const uint32_t* gh = (const uint32_t*)(gnu_hash_raw < base ? load_bias + gnu_hash_raw : gnu_hash_raw);
        uint32_t nbuckets = gh[0], symoffset = gh[1], bloom_size = gh[2];
        if (nbuckets > 0 && bloom_size > 0) {
            const uint64_t* bloom = (const uint64_t*)(gh + 4);
            const uint32_t* buckets = (const uint32_t*)(bloom + bloom_size);
            const uint32_t* chains = buckets + nbuckets;

            uint32_t h = gnu_hash_str(sym_name);
            uint32_t symidx = buckets[h % nbuckets];
            if (symidx >= symoffset) {
                uint32_t h1 = h | 1u;
                for (;;) {
                    uint32_t ch = chains[symidx - symoffset];
                    if ((ch | 1u) == h1) {
                        const char* cand = strtab + syms[symidx].st_name;
                        if (strcmp(cand, sym_name) == 0 && syms[symidx].st_value != 0) {
                            return (void*)(load_bias + syms[symidx].st_value);
                        }
                    }
                    if (ch & 1u) break;
                    symidx++;
                }
            }
        }
    }

    if (sysv_hash_raw) {
        const uint32_t* sh = (const uint32_t*)(sysv_hash_raw < base ? load_bias + sysv_hash_raw : sysv_hash_raw);
        uint32_t nchain = sh[1];
        for (uint32_t i = 0; i < nchain; i++) {
            if (syms[i].st_value != 0 && strcmp(strtab + syms[i].st_name, sym_name) == 0) {
                return (void*)(load_bias + syms[i].st_value);
            }
        }
    }
    return NULL;
}

static void* find_sym_via_self_maps(const char* lib_suffix, const char* sym_name) {
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) return NULL;
    char line[512];
    void* res = NULL;
    while (fgets(line, sizeof(line), f)) {
        uintptr_t start = 0, end = 0, offset = 0;
        char perms[8] = {0}, dev[16] = {0}, mapped[256] = {0};
        unsigned long inode = 0;
        if (sscanf(line, "%lx-%lx %7s %lx %15s %lu %255s",
                   &start, &end, perms, &offset, dev, &inode, mapped) >= 7) {
            if (offset == 0 && perms[0] == 'r' && ends_with(mapped, lib_suffix)) {
                res = find_elf_mem_sym(start, sym_name);
                if (res) break;
            }
        }
    }
    fclose(f);
    return res;
}

static JavaVM* find_created_javavm(void) {
    typedef jint (*GetVMsFn)(JavaVM**, jsize, jsize*);
    GetVMsFn fn = (GetVMsFn)dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs");
    if (!fn) {
        fn = (GetVMsFn)find_sym_via_self_maps("/libnativehelper.so", "JNI_GetCreatedJavaVMs");
    }
    if (!fn) {
        fn = (GetVMsFn)find_sym_via_self_maps("/libart.so", "JNI_GetCreatedJavaVMs");
    }
    if (!fn) {
        ALOGE("JNI_GetCreatedJavaVMs symbol not found");
        return NULL;
    }
    JavaVM* vms[4] = {0};
    jsize n = 0;
    if (fn(vms, 4, &n) != JNI_OK || n <= 0) {
        ALOGE("JNI_GetCreatedJavaVMs returned %d VMs", (int)n);
        return NULL;
    }
    return vms[0];
}

static void exempt_hidden_apis(JNIEnv* env) {
    jclass vmRtCls = (*env)->FindClass(env, "dalvik/system/VMRuntime");
    if (!vmRtCls || (*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return; }
    jmethodID getRt = (*env)->GetStaticMethodID(env, vmRtCls, "getRuntime", "()Ldalvik/system/VMRuntime;");
    jmethodID setEx = (*env)->GetMethodID(env, vmRtCls, "setHiddenApiExemptions", "([Ljava/lang/String;)V");
    if (!getRt || !setEx || (*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return; }
    jobject rt = (*env)->CallStaticObjectMethod(env, vmRtCls, getRt);
    jclass strCls = (*env)->FindClass(env, "java/lang/String");
    jobjectArray arr = (*env)->NewObjectArray(env, 1, strCls, (*env)->NewStringUTF(env, "L"));
    if (rt && arr) {
        (*env)->CallVoidMethod(env, rt, setEx, arr);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static jobject get_target_classloader(JNIEnv* env) {
    jclass atCls = (*env)->FindClass(env, "android/app/ActivityThread");
    if (atCls && !(*env)->ExceptionCheck(env)) {
        jmethodID curAt = (*env)->GetStaticMethodID(env, atCls, "currentActivityThread", "()Landroid/app/ActivityThread;");
        jobject at = curAt ? (*env)->CallStaticObjectMethod(env, atCls, curAt) : NULL;
        if (at && !(*env)->ExceptionCheck(env)) {
            jmethodID getApp = (*env)->GetMethodID(env, atCls, "getApplication", "()Landroid/app/Application;");
            jobject app = getApp ? (*env)->CallObjectMethod(env, at, getApp) : NULL;
            if (app && !(*env)->ExceptionCheck(env)) {
                jclass ctxCls = (*env)->FindClass(env, "android/content/Context");
                jmethodID getCl = (*env)->GetMethodID(env, ctxCls, "getClassLoader", "()Ljava/lang/ClassLoader;");
                jobject cl = getCl ? (*env)->CallObjectMethod(env, app, getCl) : NULL;
                if (cl && !(*env)->ExceptionCheck(env)) return cl;
            }
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            jmethodID getSysCtx = (*env)->GetMethodID(env, atCls, "getSystemContext", "()Landroid/app/ContextImpl;");
            jobject sysCtx = getSysCtx ? (*env)->CallObjectMethod(env, at, getSysCtx) : NULL;
            if (sysCtx && !(*env)->ExceptionCheck(env)) {
                jclass ctxCls = (*env)->FindClass(env, "android/content/Context");
                jmethodID getCl = (*env)->GetMethodID(env, ctxCls, "getClassLoader", "()Ljava/lang/ClassLoader;");
                jobject cl = getCl ? (*env)->CallObjectMethod(env, sysCtx, getCl) : NULL;
                if (cl && !(*env)->ExceptionCheck(env)) return cl;
            }
        }
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    jclass clCls = (*env)->FindClass(env, "java/lang/ClassLoader");
    jmethodID getSysCl = (*env)->GetStaticMethodID(env, clCls, "getSystemClassLoader", "()Ljava/lang/ClassLoader;");
    return (*env)->CallStaticObjectMethod(env, clCls, getSysCl);
}

static void* marsrut_worker_thread(void* arg) {
    WorkerArgs* wa = (WorkerArgs*)arg;
    JavaVM* vm = find_created_javavm();
    if (!vm) {
        free(wa);
        return NULL;
    }

    JNIEnv* env = NULL;
    JavaVMAttachArgs aargs = { JNI_VERSION_1_6, "MarsrutInjectWorker", NULL };
    if ((*vm)->AttachCurrentThreadAsDaemon(vm, &env, &aargs) != JNI_OK || !env) {
        ALOGE("AttachCurrentThreadAsDaemon failed");
        free(wa);
        return NULL;
    }

    exempt_hidden_apis(env);
    jobject parentCl = get_target_classloader(env);
    if (!parentCl) {
        ALOGE("Failed to obtain target ClassLoader");
        (*vm)->DetachCurrentThread(vm);
        free(wa);
        return NULL;
    }

    jclass pathClCls = (*env)->FindClass(env, "dalvik/system/PathClassLoader");
    jmethodID pathInit = (*env)->GetMethodID(
            env, pathClCls, "<init>", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/ClassLoader;)V");
    jstring jApk = (*env)->NewStringUTF(env, wa->apk_path);
    jobject modCl = (*env)->NewObject(env, pathClCls, pathInit, jApk, NULL, parentCl);
    if (!modCl || (*env)->ExceptionCheck(env)) {
        ALOGE("PathClassLoader failed for %s", wa->apk_path);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); }
        (*vm)->DetachCurrentThread(vm);
        free(wa);
        return NULL;
    }

    jmethodID loadClsMid = (*env)->GetMethodID(env, pathClCls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
    jstring bridgeName = (*env)->NewStringUTF(env, "com.marsrut.studio.hook.NativeHookBridge");
    jclass bridgeCls = (jclass)(*env)->CallObjectMethod(env, modCl, loadClsMid, bridgeName);
    if (!bridgeCls || (*env)->ExceptionCheck(env)) {
        ALOGE("Failed to load NativeHookBridge");
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); }
        (*vm)->DetachCurrentThread(vm);
        free(wa);
        return NULL;
    }

    JNINativeMethod methods[] = {
        { "nativeInitArtEngine", "(Ljava/lang/Class;)Z", (void*)nativeInitArtEngine },
        { "nativeHookMember", "(Ljava/lang/reflect/Member;[I)Ljava/lang/reflect/Method;", (void*)nativeHookMember },
        { "nativeHookMemberWithCopy", "(Ljava/lang/reflect/Member;Ljava/lang/reflect/Method;[I)Ljava/lang/reflect/Method;", (void*)nativeHookMemberWithCopy },
        { "nativeInitSensorHook", "()Z", (void*)nativeInitSensorHook },
        { "nativePushSensorStep", "(ZZJFF)V", (void*)nativePushSensorStep }
    };
    if ((*env)->RegisterNatives(env, bridgeCls, methods, 5) != 0) {
        ALOGE("RegisterNatives on NativeHookBridge failed");
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); }
        (*vm)->DetachCurrentThread(vm);
        free(wa);
        return NULL;
    }

    // No com.android.phone injection: the ART method flags we change while
    // hooking are persisted by Android 14+ into that process's runtime app image
    // (cache/oat_primary/.../TeleService.art). A stale image marks the telephony
    // methods native without an implementation and crash-loops the phone service
    // even after our app is removed. SIM spoofing stays disabled; removing the
    // special bridge also removes the flag/RegisterNatives race.

    jmethodID entryMid = (*env)->GetStaticMethodID(
            env, bridgeCls, "initFromNative",
            "(Ljava/lang/String;Ljava/lang/ClassLoader;Ljava/lang/String;)V");
    jstring jTarget = (*env)->NewStringUTF(env, wa->target_pkg);
    (*env)->CallStaticVoidMethod(env, bridgeCls, entryMid, jTarget, parentCl, jApk);
    if ((*env)->ExceptionCheck(env)) {
        ALOGE("NativeHookBridge.initFromNative threw exception");
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    } else {
        ALOGI("Successfully initialized native hooks in %s", wa->target_pkg);
    }

    (*vm)->DetachCurrentThread(vm);
    free(wa);
    return NULL;
}

/**
 * Entry point invoked via ptrace + dlsym inside remote system_server or GMS.
 * Format of spec: "<target_pkg>|<apk_path>" (e.g. "android|/data/app/.../base.apk").
 * Must stay non-blocking (<1ms) so the hijacked thread resumes immediately.
 */
__attribute__((visibility("default")))
int marsrut_inject_entry(const char* spec) {
    if (!spec) return -1;
    if (__sync_lock_test_and_set(&g_injected_started, 1) != 0) {
        ALOGI("Already initialized in this process");
        return 0;
    }

    WorkerArgs* wa = (WorkerArgs*)calloc(1, sizeof(WorkerArgs));
    if (!wa) {
        g_injected_started = 0;
        return -2;
    }

    const char* sep = strchr(spec, '|');
    if (!sep) {
        free(wa);
        g_injected_started = 0;
        return -3;
    }
    size_t tlen = (size_t)(sep - spec);
    if (tlen >= sizeof(wa->target_pkg)) tlen = sizeof(wa->target_pkg) - 1;
    memcpy(wa->target_pkg, spec, tlen);
    snprintf(wa->apk_path, sizeof(wa->apk_path), "%s", sep + 1);

    pthread_t th;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    int rc = pthread_create(&th, &attr, marsrut_worker_thread, wa);
    pthread_attr_destroy(&attr);
    if (rc != 0) {
        free(wa);
        g_injected_started = 0;
        return -4;
    }
    return 1;
}
