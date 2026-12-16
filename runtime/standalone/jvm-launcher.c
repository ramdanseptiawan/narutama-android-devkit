#include <dlfcn.h>
#include <jni.h>
#include <limits.h>
#include <malloc.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

typedef jint (*CreateJavaVm)(JavaVM **, void **, void *);

static int report_version(JNIEnv *env, FILE *stream) {
    jclass system = (*env)->FindClass(env, "java/lang/System");
    if (!system) return 6;
    jmethodID property = (*env)->GetStaticMethodID(env, system, "getProperty", "(Ljava/lang/String;)Ljava/lang/String;");
    if (!property) return 6;
    jstring key = (*env)->NewStringUTF(env, "java.version");
    jstring version = (jstring) (*env)->CallStaticObjectMethod(env, system, property, key);
    (*env)->DeleteLocalRef(env, key);
    if ((*env)->ExceptionCheck(env) || !version) return 6;
    const char *text = (*env)->GetStringUTFChars(env, version, NULL);
    fprintf(stream, "openjdk version \"%s\"\n", text);
    fflush(stream);
    (*env)->ReleaseStringUTFChars(env, version, text);
    (*env)->DeleteLocalRef(env, version);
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

static int invoke_main(JNIEnv *env, const char *raw_main_class, int count, char **arguments) {
    char main_class[512];
    if (strlen(raw_main_class) >= sizeof(main_class)) return 8;
    strncpy(main_class, raw_main_class, sizeof(main_class) - 1);
    main_class[sizeof(main_class) - 1] = '\0';
    for (char *separator = main_class; *separator; ++separator) {
        if (*separator == '.') *separator = '/';
    }
    jclass target = (*env)->FindClass(env, main_class);
    if (!target) return 8;
    jmethodID main_method = (*env)->GetStaticMethodID(env, target, "main", "([Ljava/lang/String;)V");
    if (!main_method) return 9;
    jclass string = (*env)->FindClass(env, "java/lang/String");
    jobjectArray args = (*env)->NewObjectArray(env, count, string, NULL);
    if (!args) return 10;
    for (int index = 0; index < count; ++index) {
        jstring value = (*env)->NewStringUTF(env, arguments[index]);
        (*env)->SetObjectArrayElement(env, args, index, value);
        (*env)->DeleteLocalRef(env, value);
    }
    (*env)->CallStaticVoidMethod(env, target, main_method, args);
    return (*env)->ExceptionCheck(env) ? 10 : 0;
}

static int has_libjvm(const char *candidate_home) {
    if (!candidate_home || !candidate_home[0]) return 0;
    char probe[PATH_MAX];
    int written = snprintf(probe, sizeof(probe), "%s/lib/server/libjvm.so", candidate_home);
    if (written <= 0 || (size_t) written >= sizeof(probe)) return 0;
    return access(probe, R_OK) == 0;
}

static int resolve_home_from_bin_dir(const char *bin_dir, char *out_home) {
    char parent[PATH_MAX];
    int written = snprintf(parent, sizeof(parent), "%s/..", bin_dir);
    if (written <= 0 || (size_t) written >= sizeof(parent)) return 0;
    if (!realpath(parent, out_home)) return 0;
    return has_libjvm(out_home);
}

static int resolve_java_home(const char *argv0, char *out_home) {
    if (argv0 && argv0[0]) {
        const char *slash = strrchr(argv0, '/');
        if (slash) {
            char bin_dir[PATH_MAX];
            size_t dir_len = (size_t)(slash - argv0);
            if (dir_len > 0 && dir_len < sizeof(bin_dir)) {
                memcpy(bin_dir, argv0, dir_len);
                bin_dir[dir_len] = '\0';
                if (resolve_home_from_bin_dir(bin_dir, out_home)) return 1;
            }
        } else {
            const char *path_env = getenv("PATH");
            if (path_env) {
                const char *cursor = path_env;
                while (*cursor) {
                    const char *colon = strchr(cursor, ':');
                    size_t seg_len = colon ? (size_t)(colon - cursor) : strlen(cursor);
                    if (seg_len > 0 && seg_len < PATH_MAX - 64) {
                        char candidate_bin[PATH_MAX];
                        char candidate_exec[PATH_MAX];
                        memcpy(candidate_bin, cursor, seg_len);
                        candidate_bin[seg_len] = '\0';
                        snprintf(candidate_exec, sizeof(candidate_exec), "%s/%s", candidate_bin, argv0);
                        if (access(candidate_exec, X_OK) == 0 && resolve_home_from_bin_dir(candidate_bin, out_home)) {
                            return 1;
                        }
                    }
                    if (!colon) break;
                    cursor = colon + 1;
                }
            }
        }
    }
    const char *env_home = getenv("JAVA_HOME");
    if (!env_home || !env_home[0]) return 0;
    if (realpath(env_home, out_home) && has_libjvm(out_home)) return 1;
    if (strlen(env_home) < PATH_MAX && has_libjvm(env_home)) {
        strcpy(out_home, env_home);
        return 1;
    }
    return 0;
}

static void ensure_jdk_linker_paths(const char *home, char **argv) {
    char required_prefix[PATH_MAX * 2 + 32];
    int req_len = snprintf(required_prefix, sizeof(required_prefix), "%s/lib:%s/lib/server", home, home);
    if (req_len <= 0 || (size_t) req_len >= sizeof(required_prefix)) return;

    setenv("JAVA_HOME", home, 1);

    const char *current_ld = getenv("LD_LIBRARY_PATH");
    if (current_ld && !strncmp(current_ld, required_prefix, (size_t) req_len) &&
        (current_ld[req_len] == '\0' || current_ld[req_len] == ':')) {
        return;
    }
    const char *synced_for = getenv("NARUTAMA_JVM_LD_SYNCED");
    if (synced_for && !strcmp(synced_for, home)) {
        return;
    }

    char self_exe[PATH_MAX];
    ssize_t link_len = readlink("/proc/self/exe", self_exe, sizeof(self_exe) - 1);
    if (link_len <= 0) return;
    self_exe[link_len] = '\0';

    size_t new_ld_size = (size_t) req_len + (current_ld ? strlen(current_ld) : 0) + 8;
    char *new_ld = malloc(new_ld_size);
    if (!new_ld) return;
    if (current_ld && current_ld[0]) {
        snprintf(new_ld, new_ld_size, "%s:%s", required_prefix, current_ld);
    } else {
        snprintf(new_ld, new_ld_size, "%s", required_prefix);
    }
    setenv("LD_LIBRARY_PATH", new_ld, 1);
    setenv("NARUTAMA_JVM_LD_SYNCED", home, 1);
    free(new_ld);
    execv(self_exe, argv);
}

static int is_two_arg_module_option(const char *arg) {
    return !strcmp(arg, "--add-opens") ||
           !strcmp(arg, "--add-exports") ||
           !strcmp(arg, "--add-reads") ||
           !strcmp(arg, "--add-modules") ||
           !strcmp(arg, "--limit-modules") ||
           !strcmp(arg, "--patch-module");
}

int main(int argc, char **argv) {
    if (!mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE)) {
        fputs("Could not configure HotSpot pointer compatibility.\n", stderr);
        return 2;
    }
    char home[PATH_MAX];
    if (!resolve_java_home(argc > 0 ? argv[0] : NULL, home)) {
        fputs("Missing or invalid embedded JAVA_HOME\n", stderr);
        return 2;
    }
    ensure_jdk_linker_paths(home, argv);

    char jvm_path[PATH_MAX], java_home[PATH_MAX + 32], class_path[PATH_MAX * 4];
    char user_home[PATH_MAX + 32], java_temp[PATH_MAX + 32], max_heap_opt[64];
    const char *main_class = NULL;
    char *jar_path = NULL;
    char jar_main_class[512];
    snprintf(jvm_path, sizeof(jvm_path), "%s/lib/server/libjvm.so", home);
    snprintf(java_home, sizeof(java_home), "-Djava.home=%s", home);
    snprintf(user_home, sizeof(user_home), "-Duser.home=%s", getenv("HOME") ? getenv("HOME") : home);
    snprintf(java_temp, sizeof(java_temp), "-Djava.io.tmpdir=%s", getenv("TMPDIR") ? getenv("TMPDIR") : home);

    void *library = dlopen(jvm_path, RTLD_NOW | RTLD_GLOBAL);
    if (!library) { fprintf(stderr, "Loading HotSpot (%s): %s\n", jvm_path, dlerror()); return 3; }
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
        if (len >= 2 && len <= 12 &&
            (env_xmx[len - 1] == 'm' || env_xmx[len - 1] == 'M' || env_xmx[len - 1] == 'g' || env_xmx[len - 1] == 'G')) {
            valid_env_xmx = 1;
            for (size_t j = 0; j < len - 1; ++j) {
                if (env_xmx[j] < '0' || env_xmx[j] > '9') { valid_env_xmx = 0; break; }
            }
        }
    }
    snprintf(max_heap_opt, sizeof(max_heap_opt), "-Xmx%s", valid_env_xmx ? env_xmx : "768m");

    JavaVMOption *options = calloc((size_t) argc + 20, sizeof(*options));
    char **allocated_opts = calloc((size_t) argc + 4, sizeof(char *));
    if (!options || !allocated_opts) {
        free(options);
        free(allocated_opts);
        return 4;
    }
    int alloc_count = 0;
    int count = 0, index = 1;
    int show_version = 0;
    int version_to_stdout = 0;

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

    const char *executable = (argc > 0 && argv[0]) ? strrchr(argv[0], '/') : NULL;
    executable = executable ? executable + 1 : ((argc > 0 && argv[0]) ? argv[0] : "java");

    if (!strcmp(executable, "javac")) {
        main_class = "com.sun.tools.javac.Main";
        options[count++].optionString = "--add-modules=jdk.compiler";
    } else if (!strcmp(executable, "javadoc")) {
        main_class = "jdk.javadoc.internal.tool.Main";
        options[count++].optionString = "--add-modules=jdk.javadoc";
    } else if (!strcmp(executable, "jar")) {
        main_class = "sun.tools.jar.Main";
        options[count++].optionString = "--add-modules=jdk.jartool";
    } else if (!strcmp(executable, "jarsigner")) {
        main_class = "sun.security.tools.jarsigner.Main";
        options[count++].optionString = "--add-modules=jdk.jartool";
    } else if (!strcmp(executable, "javap")) {
        main_class = "com.sun.tools.javap.Main";
        options[count++].optionString = "--add-modules=jdk.jdeps";
    } else if (!strcmp(executable, "jdeps")) {
        main_class = "com.sun.tools.jdeps.Main";
        options[count++].optionString = "--add-modules=jdk.jdeps";
    } else if (!strcmp(executable, "keytool")) {
        main_class = "sun.security.tools.keytool.Main";
    } else if (!strcmp(executable, "jmod")) {
        main_class = "jdk.tools.jmod.Main";
        options[count++].optionString = "--add-modules=jdk.jlink";
    } else if (!strcmp(executable, "jlink")) {
        main_class = "jdk.tools.jlink.internal.Main";
        options[count++].optionString = "--add-modules=jdk.jlink";
    }

    for (; !main_class && index < argc; ++index) {
        char *arg = argv[index];
        if (!strcmp(arg, "-version")) {
            version_to_stdout = 0;
            break;
        }
        if (!strcmp(arg, "--version")) {
            version_to_stdout = 1;
            break;
        }
        if (!strcmp(arg, "-showversion")) {
            show_version = 1;
            version_to_stdout = 0;
            continue;
        }
        if (!strcmp(arg, "--show-version")) {
            show_version = 1;
            version_to_stdout = 1;
            continue;
        }
        if (!strcmp(arg, "-server") || !strcmp(arg, "-client")) {
            continue;
        }
        if (!strcmp(arg, "-cp") || !strcmp(arg, "-classpath") || !strcmp(arg, "--class-path")) {
            if (++index >= argc) { free(options); free(allocated_opts); return 2; }
            size_t cp_len = strlen(argv[index]) + 24;
            if (cp_len <= sizeof(class_path)) {
                snprintf(class_path, sizeof(class_path), "-Djava.class.path=%s", argv[index]);
                options[count++].optionString = class_path;
            } else {
                char *dyn_cp = malloc(cp_len);
                if (!dyn_cp) { free(options); free(allocated_opts); return 4; }
                snprintf(dyn_cp, cp_len, "-Djava.class.path=%s", argv[index]);
                allocated_opts[alloc_count++] = dyn_cp;
                options[count++].optionString = dyn_cp;
            }
        } else if (!strcmp(arg, "-jar")) {
            if (++index >= argc) { free(options); free(allocated_opts); return 2; }
            jar_path = argv[index];
            snprintf(class_path, sizeof(class_path), "-Djava.class.path=%s", jar_path);
            options[count++].optionString = class_path;
            ++index;
            break;
        } else if (is_two_arg_module_option(arg)) {
            if (++index >= argc) { free(options); free(allocated_opts); return 2; }
            size_t combined_len = strlen(arg) + strlen(argv[index]) + 2;
            char *combined = malloc(combined_len);
            if (!combined) { free(options); free(allocated_opts); return 4; }
            snprintf(combined, combined_len, "%s=%s", arg, argv[index]);
            allocated_opts[alloc_count++] = combined;
            options[count++].optionString = combined;
        } else if (*arg == '-') {
            options[count++].optionString = arg;
        } else {
            main_class = arg;
            ++index;
            break;
        }
    }

    JavaVMInitArgs configuration = {
        .version = JNI_VERSION_1_6,
        .nOptions = count,
        .options = options,
        .ignoreUnrecognized = JNI_TRUE
    };
    JavaVM *vm = NULL;
    JNIEnv *env = NULL;
    jint status = create_vm(&vm, (void **) &env, &configuration);
    if (status != JNI_OK) {
        fprintf(stderr, "Starting HotSpot: %d\n", status);
        for (int i = 0; i < alloc_count; ++i) free(allocated_opts[i]);
        free(allocated_opts);
        free(options);
        return 5;
    }

    if (show_version) {
        report_version(env, version_to_stdout ? stdout : stderr);
    }

    int result = 0;
    if (jar_path) {
        int jar_rc = resolve_jar_main_class(env, jar_path, jar_main_class, sizeof(jar_main_class));
        if (jar_rc != 0) {
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionDescribe(env);
            (*vm)->DestroyJavaVM(vm);
            for (int i = 0; i < alloc_count; ++i) free(allocated_opts[i]);
            free(allocated_opts);
            free(options);
            return jar_rc;
        }
        main_class = jar_main_class;
    }

    result = main_class
        ? invoke_main(env, main_class, argc - index, argv + index)
        : report_version(env, version_to_stdout ? stdout : stderr);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionDescribe(env);
    jint destroy_rc = (*vm)->DestroyJavaVM(vm);

    for (int i = 0; i < alloc_count; ++i) free(allocated_opts[i]);
    free(allocated_opts);
    free(options);
    return destroy_rc == JNI_OK ? result : 7;
}
