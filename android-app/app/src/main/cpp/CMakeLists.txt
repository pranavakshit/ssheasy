# EasySSH Android FreeRDP 3.x JNI Bridge (Apache-2.0)
# Cross-compiled in WSL2 via scripts/build-freerdp-android.sh against the
# prebuilt libfreerdp3.so, libfreerdp-client3.so, and libwinpr3.so libs.
cmake_minimum_required(VERSION 3.18)
project("easyssh-freerdp" LANGUAGES C)

set(FREERDP_DIST_DIR "${CMAKE_PREFIX_PATH}" CACHE PATH "Prebuilt FreeRDP ABI prefix directory")

add_library(easyssh-freerdp SHARED easyssh_freerdp_jni.c)

target_include_directories(easyssh-freerdp PRIVATE
    "${FREERDP_DIST_DIR}/include/freerdp3"
    "${FREERDP_DIST_DIR}/include/winpr3"
    "${FREERDP_DIST_DIR}/include/openssl"
)

add_library(freerdp3-prebuilt SHARED IMPORTED)
set_target_properties(freerdp3-prebuilt PROPERTIES IMPORTED_LOCATION "${FREERDP_DIST_DIR}/libfreerdp3.so")

add_library(freerdp-client3-prebuilt SHARED IMPORTED)
set_target_properties(freerdp-client3-prebuilt PROPERTIES IMPORTED_LOCATION "${FREERDP_DIST_DIR}/libfreerdp-client3.so")

add_library(winpr3-prebuilt SHARED IMPORTED)
set_target_properties(winpr3-prebuilt PROPERTIES IMPORTED_LOCATION "${FREERDP_DIST_DIR}/libwinpr3.so")

find_library(log-lib log)
find_library(jnigraphics-lib jnigraphics)
find_library(dl-lib dl)

# Android 15+ 16 KB page-size alignment compatibility
target_link_options(easyssh-freerdp PRIVATE "-Wl,-z,max-page-size=16384")

target_compile_options(easyssh-freerdp PRIVATE -Wall -Wextra -Wno-unused-parameter -O2)

target_link_libraries(easyssh-freerdp
    freerdp3-prebuilt
    freerdp-client3-prebuilt
    winpr3-prebuilt
    ${log-lib}
    ${jnigraphics-lib}
    ${dl-lib}
)
