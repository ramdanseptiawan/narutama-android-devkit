#include <dlfcn.h>
#include <jni.h>
#include <limits.h>
#include <malloc.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef jint (*CreateJavaVm)(JavaVM **, void **, void *);

static int report_version(JNIEnv *env) {
    jclass system = (*env)->FindClass(env, "java/lang/System");
    jmethodID property = (*env)->GetStaticMethodID(env, system, "getProperty", "(Ljava/lang/String;)Ljava/lang/String;");
    jstring key = (*env)->NewStringUTF(env, "java.version");
    jstring version = (jstring) (*env)->CallStaticObjectMethod(env, system, property, key);
    if ((*env)->ExceptionCheck(env) || !version) return 6;
    const char *text = (*env)->GetStringUTFChars(env, version, NULL);
    printf("openjdk version \"%s\"\n", text);
    (*env)->ReleaseStringUTFChars(env, version, text);
    return 0;
}

static int resolve_jar_main_class(JNIEnv *env, const char *jar_path, char *out_buf, size_t out_size) {
    jclass jar_cls = (*env)->FindClass(env, "java/util/jar/JarFile");
    if (!jar_cls) return 11;
    jmethodID jar_ctor = (*env)->GetMethodID(env, jar_cls, "<init>", "(Ljava/lang/String;)V");
    jmethodID get_manifest = (*env)->GetMethodID(env, jar_cls, "getManifest", "()Ljava/util/jar/Manifest;");
    jmethodID close_jar = (*env)->GetMethodID(env, jar_cls, "close", "()V");
    if (!jar_ctor || !get_manifest || !close_jar) return 11;

    jstring jpath = (*env)->NewStringUTF(env, jar_path);
    jobject jar_obj = (*env)->NewObject(env, jar_cls, jar_ctor, jpath);
    (*env)->DeleteLocalRef(env, jpath);
    if ((*env)->ExceptionCheck(env) || !jar_obj) return 12;

    jobject manifest = (*env)->CallObjectMethod(env, jar_obj, get_manifest);
    (*env)->CallVoidMethod(env, jar_obj, close_jar);
    (*env)->DeleteLocalRef(env, jar_obj);
    if ((*env)->ExceptionCheck(env) || !manifest) {
        fprintf(stderr, "no main manifest attribute, in %s\n", jar_path);
        return 13;
    }

    jclass manifest_cls = (*env)->FindClass(env, "java/util/jar/Manifest");
    jmethodID get_attrs = (*env)->GetMethodID(env, manifest_cls, "getMainAttributes", "()Ljava/util/jar/Attributes;");
    jobject attrs = (*env)->CallObjectMethod(env, manifest, get_attrs);
    (*env)->DeleteLocalRef(env, manifest);
    if (!attrs) return 13;

    jclass attrs_cls = (*env)->FindClass(env, "java/util/jar/Attributes");
    jmethodID get_value = (*env)->GetMethodID(env, attrs_cls, "getValue", "(Ljava/lang/String;)Ljava/lang/String;");
    jstring key = (*env)->NewStringUTF(env, "Main-Class");
    jstring main_str = (jstring)(*env)->CallObjectMethod(env, attrs, get_value, key);
    (*env)->DeleteLocalRef(env, key);
    (*env)->DeleteLocalRef(env, attrs);
    if (!main_str) {
        fprintf(stderr, "no main manifest attribute, in %s\n", jar_path);
        return 13;
    }

    const char *utf = (*env)->GetStringUTFChars(env, main_str, NULL);
    if (!utf || strlen(utf) >= out_size) {
        if (utf) (*env)->ReleaseStringUTFChars(env, main_str, utf);
        (*env)->DeleteLocalRef(env, main_str);
        return 14;
    }
    strncpy(out_buf, utf, out_size - 1);
    out_buf[out_size - 1] = '\0';
    (*env)->ReleaseStringUTFChars(env, main_str, utf);
    (*env)->DeleteLocalRef(env, main_str);
    return 0;
}

static int invoke_main(JNIEnv *env, char *main_class, int count, char **arguments) {
    for (char *separator = main_class; *separator; ++separator) {
        if (*separator == '.') *separator = '/';
    }
    jclass target = (*env)->FindClass(env, main_class);
    if (!target) return 8;
    jmethodID main_method = (*env)->GetStaticMethodID(env, target, "main", "([Ljava/lang/String;)V");
    if (!main_method) return 9;
    jclass string = (*env)->FindClass(env, "java/lang/String");
    jobjectArray args = (*env)->NewObjectArray(env, count, string, NULL);
    for (int index = 0; index < count; ++index) {
        jstring value = (*env)->NewStringUTF(env, arguments[index]);
        (*env)->SetObjectArrayElement(env, args, index, value);
        (*env)->DeleteLocalRef(env, value);
    }
    (*env)->CallStaticVoidMethod(env, target, main_method, args);
    return (*env)->ExceptionCheck(env) ? 10 : 0;
}

int main(int argc, char **argv) {
    if (!mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE)) {
        fputs("Could not configure HotSpot pointer compatibility.\n", stderr);
        return 2;
    }
    const char *home = getenv("JAVA_HOME");
    if (!home) { fputs("Missing embedded JAVA_HOME\n", stderr); return 2; }
    char jvm_path[PATH_MAX], java_home[PATH_MAX + 32], class_path[PATH_MAX + 32];
    char user_home[PATH_MAX + 32], java_temp[PATH_MAX + 32], max_heap_opt[64], *main_class = NULL;
    char *jar_path = NULL;
    char jar_main_class[512];
    snprintf(jvm_path, sizeof(jvm_path), "%s/lib/server/libjvm.so", home);
    snprintf(java_home, sizeof(java_home), "-Djava.home=%s", home);
    snprintf(user_home, sizeof(user_home), "-Duser.home=%s", getenv("HOME") ? getenv("HOME") : home);
    snprintf(java_temp, sizeof(java_temp), "-Djava.io.tmpdir=%s", getenv("TMPDIR") ? getenv("TMPDIR") : home);
    void *library = dlopen(jvm_path, RTLD_NOW | RTLD_GLOBAL);
    if (!library) { fprintf(stderr, "Loading HotSpot: %s\n", dlerror()); return 3; }
    CreateJavaVm create_vm = (CreateJavaVm) dlsym(library, "JNI_CreateJavaVM");
    if (!create_vm) { fprintf(stderr, "Finding JVM entry point: %s\n", dlerror()); return 4; }

    int caller_has_xmx = 0;
    for (int i = 1; i < argc; ++i) {
        if (!strncmp(argv[i], "-Xmx", 4)) { caller_has_xmx = 1; break; }
        if (argv[i][0] != '-') break;
    }
    const char *env_xmx = getenv("NARUTAMA_JVM_XMX");
    int valid_env_xmx = 0;
    if (env_xmx && env_xmx[0] >= '1' && env_xmx[0] <= '9') {
        size_t len = strlen(env_xmx);
        if (len >= 2 && len <= 12 && (env_xmx[len - 1] == 'm' || env_xmx[len - 1] == 'M' || env_xmx[len - 1] == 'g' || env_xmx[len - 1] == 'G')) {
            valid_env_xmx = 1;
            for (size_t j = 0; j < len - 1; ++j) {
                if (env_xmx[j] < '0' || env_xmx[j] > '9') { valid_env_xmx = 0; break; }
            }
        }
    }
    snprintf(max_heap_opt, sizeof(max_heap_opt), "-Xmx%s", valid_env_xmx ? env_xmx : "768m");

    JavaVMOption *options = calloc((size_t) argc + 16, sizeof(*options));
    if (!options) return 4;
    int count = 0, index = 1;
    options[count++].optionString = java_home;
    options[count++].optionString = user_home;
    options[count++].optionString = java_temp;
    options[count++].optionString = "-Xms32m";
    if (!caller_has_xmx) {
        options[count++].optionString = max_heap_opt;
    }
    options[count++].optionString = "-Djava.awt.headless=true";
    options[count++].optionString = "-Djdk.lang.Process.launchMechanism=FORK";
    options[count++].optionString = "-Dorg.gradle.native=false";
    options[count++].optionString = "-Dorg.gradle.vfs.watch=false";
    const char *executable = strrchr(argv[0], '/');
    executable = executable ? executable + 1 : argv[0];
    char javac_class[] = "com.sun.tools.javac.Main";
    char keytool_class[] = "sun.security.tools.keytool.Main";
    if (!strcmp(executable, "javac")) main_class = javac_class;
    if (!strcmp(executable, "keytool")) main_class = keytool_class;
    char jlink_class[] = "jdk.tools.jlink.internal.Main";
    char jmod_class[] = "jdk.tools.jmod.Main";
    if (!strcmp(executable, "jmod")) { main_class = jmod_class; options[count++].optionString = "--add-modules=jdk.jlink"; }
    if (!strcmp(executable, "jlink")) {
        main_class = jlink_class;
        options[count++].optionString = "--add-modules=jdk.jlink";
    }
    for (; !main_class && index < argc; ++index) {
        char *arg = argv[index];
        if (!strcmp(arg, "-version") || !strcmp(arg, "--version")) break;
        if (!strcmp(arg, "-cp") || !strcmp(arg, "-classpath") || !strcmp(arg, "--class-path")) {
            if (++index >= argc) return 2;
            snprintf(class_path, sizeof(class_path), "-Djava.class.path=%s", argv[index]);
            options[count++].optionString = class_path;
        } else if (!strcmp(arg, "-jar")) {
            if (++index >= argc) return 2;
            jar_path = argv[index];
            snprintf(class_path, sizeof(class_path), "-Djava.class.path=%s", jar_path);
            options[count++].optionString = class_path;
            ++index;
            break;
        } else if (*arg == '-') {
            options[count++].optionString = arg;
        } else {
            main_class = arg;
            ++index;
            break;
        }
    }
    JavaVMInitArgs configuration = {.version = JNI_VERSION_1_6, .nOptions = count, .options = options,
                                   .ignoreUnrecognized = JNI_FALSE};
    JavaVM *vm = NULL;
    JNIEnv *env = NULL;
    jint status = create_vm(&vm, (void **) &env, &configuration);
    if (status != JNI_OK) { fprintf(stderr, "Starting HotSpot: %d\n", status); return 5; }
    if (jar_path) {
        int jar_rc = resolve_jar_main_class(env, jar_path, jar_main_class, sizeof(jar_main_class));
        if (jar_rc != 0) {
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionDescribe(env);
            (*vm)->DestroyJavaVM(vm);
            return jar_rc;
        }
        main_class = jar_main_class;
    }
    int result = main_class ? invoke_main(env, main_class, argc - index, argv + index) : report_version(env);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionDescribe(env);
    return (*vm)->DestroyJavaVM(vm) == JNI_OK ? result : 7;
}