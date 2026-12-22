cmake_minimum_required(VERSION 3.22.1)
project(narutama_pty C)

add_library(narutama_pty SHARED narutama_pty.c)
target_compile_options(narutama_pty PRIVATE -Wall -Wextra -O2)
target_link_options(narutama_pty PRIVATE -Wl,-z,max-page-size=16384)

# Source-built 16 KB-aligned ARM64 JVM/JDK tool launcher (java, javac, javadoc, jar, jarsigner, javap, jdeps, keytool, jlink, jmod).
# Output as lib*.so PIE executable so Android PackageManager extracts it with +x in nativeLibraryDir under W^X (API 29+).
add_executable(narutama_jvm_launcher ../../../../../runtime/standalone/jvm-launcher.c)
target_compile_options(narutama_jvm_launcher PRIVATE -Wall -Wextra -O2 -fPIE)
target_link_libraries(narutama_jvm_launcher PRIVATE dl)
target_link_options(narutama_jvm_launcher PRIVATE -pie -Wl,-z,max-page-size=16384)
set_target_properties(
    narutama_jvm_launcher
    PROPERTIES
    OUTPUT_NAME "libnarutama_jvm_launcher.so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
)

# Source-built 16 KB-aligned ARM64 AI CLI launcher (codex, claude, agy) so on-demand
# companion agent packs work even when the base APK ships without bundled AI CLIs.
add_executable(narutama_cli_launcher ../../../../../runtime/standalone/agent-launcher.c)
target_compile_options(narutama_cli_launcher PRIVATE -Wall -Wextra -O2 -fPIE)
target_link_options(narutama_cli_launcher PRIVATE -pie -Wl,-z,max-page-size=16384)
set_target_properties(
    narutama_cli_launcher
    PROPERTIES
    OUTPUT_NAME "libnarutama_cli_launcher.so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
)
