cmake_minimum_required(VERSION 3.22.1)
project(llama_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Default to sibling clone C:/IDE/Projects/llama.cpp (or C:/DEV/llama.cpp fallback)
set(DEFAULT_LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../llama.cpp")
if(NOT EXISTS "${DEFAULT_LLAMA_CPP_DIR}/CMakeLists.txt")
    if(EXISTS "C:/IDE/Projects/llama.cpp/CMakeLists.txt")
        set(DEFAULT_LLAMA_CPP_DIR "C:/IDE/Projects/llama.cpp")
    else()
        set(DEFAULT_LLAMA_CPP_DIR "C:/DEV/llama.cpp")
    endif()
endif()
set(LLAMA_CPP_DIR "${DEFAULT_LLAMA_CPP_DIR}" CACHE PATH "Path to local llama.cpp repository" FORCE)
file(TO_CMAKE_PATH "${LLAMA_CPP_DIR}" LLAMA_CPP_DIR)

if(NOT EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "llama.cpp not found at ${LLAMA_CPP_DIR}. Verify path or pass -DLLAMA_CPP_DIR=...")
endif()

# 1. Disable desktop binaries, networking, and host-CPU flags before adding llama.cpp
set(BUILD_SHARED_LIBS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS      OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL             OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL          OFF CACHE BOOL "" FORCE)

# Critical for cross-compiling on Windows x64 -> Android arm64-v8a / x86_64
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE         OFF CACHE BOOL "" FORCE)

# Enable x86_64 SIMD (AVX2 + FMA + F16C + SSE4.2) for Android x86_64 emulators/devices
# and ARMv8.2-A dotprod + fp16 SIMD for eligible modern ARM64 tablets/flagships (~4x-8x faster
# quantized Q4_K_M inference vs baseline armv8-a).
if(ANDROID_ABI STREQUAL "x86_64")
    set(GGML_SSE42 ON CACHE BOOL "" FORCE)
    set(GGML_AVX   ON CACHE BOOL "" FORCE)
    set(GGML_AVX2  ON CACHE BOOL "" FORCE)
    set(GGML_FMA   ON CACHE BOOL "" FORCE)
    set(GGML_F16C  ON CACHE BOOL "" FORCE)
elseif(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

# Force -O3 -DNDEBUG for C and C++ (including ggml's C quantization/matmul kernels)
# even in Android Debug APK builds so local GGUF inference isn't 20x-50x slower at -O0.
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -DNDEBUG")
set(CMAKE_C_FLAGS_DEBUG "-O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS_DEBUG "-O3 -DNDEBUG")

# 2. Out-of-tree source directories REQUIRE an explicit binary output directory
add_subdirectory("${LLAMA_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama_build")

# 3. Build the Aegin JNI shared library
add_library(llama_jni SHARED
    llama_jni.cpp
)

target_include_directories(llama_jni PRIVATE
    "${LLAMA_CPP_DIR}/include"
    "${LLAMA_CPP_DIR}/ggml/include"
)

target_compile_options(llama_jni PRIVATE
    -O3
    -fvisibility=hidden
    -Wall
    -Wextra
)

target_link_options(llama_jni PRIVATE
    "-Wl,-z,max-page-size=16384"
)

target_link_libraries(llama_jni PRIVATE
    llama
    ggml
    android
    log
)

# 4. Optional on-device whisper.cpp JNI bridge (shares ggml target from llama.cpp)
set(DEFAULT_WHISPER_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../whisper.cpp")
if(NOT EXISTS "${DEFAULT_WHISPER_CPP_DIR}/include/whisper.h")
    if(EXISTS "C:/IDE/Projects/whisper.cpp/include/whisper.h")
        set(DEFAULT_WHISPER_CPP_DIR "C:/IDE/Projects/whisper.cpp")
    elseif(EXISTS "C:/DEV/whisper.cpp/include/whisper.h")
        set(DEFAULT_WHISPER_CPP_DIR "C:/DEV/whisper.cpp")
    endif()
endif()
set(WHISPER_CPP_DIR "${DEFAULT_WHISPER_CPP_DIR}" CACHE PATH "Path to local whisper.cpp repository" FORCE)
file(TO_CMAKE_PATH "${WHISPER_CPP_DIR}" WHISPER_CPP_DIR)

if(EXISTS "${WHISPER_CPP_DIR}/src/whisper.cpp")
    message(STATUS "Building whisper_jni from ${WHISPER_CPP_DIR}")
    set(WHISPER_SOURCES
        whisper_jni.cpp
        "${WHISPER_CPP_DIR}/src/whisper.cpp"
    )
    if(EXISTS "${WHISPER_CPP_DIR}/src/aneforge/whisper-aneforge.cpp")
        list(APPEND WHISPER_SOURCES "${WHISPER_CPP_DIR}/src/aneforge/whisper-aneforge.cpp")
    endif()

    add_library(whisper_jni SHARED ${WHISPER_SOURCES})
    target_include_directories(whisper_jni PRIVATE
        "${WHISPER_CPP_DIR}/include"
        "${WHISPER_CPP_DIR}/src"
        "${LLAMA_CPP_DIR}/ggml/include"
    )
    target_compile_definitions(whisper_jni PRIVATE
        WHISPER_VERSION="1.7.4"
    )
    target_compile_options(whisper_jni PRIVATE
        -O3
        -fvisibility=hidden
    )
    target_link_options(whisper_jni PRIVATE
        "-Wl,-z,max-page-size=16384"
    )
    target_link_libraries(whisper_jni PRIVATE
        ggml
        android
        log
    )
else()
    message(STATUS "whisper.cpp not found at ${WHISPER_CPP_DIR}; skipping whisper_jni build.")
endif()

# 5. Acoustic echo cancellation + resampling for hands-free barge-in (vendored SpeexDSP 1.2.1, BSD-3-Clause).
set(SPEEXDSP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/speexdsp")
add_library(aegin_aec SHARED
    aec_jni.cpp
    "${SPEEXDSP_DIR}/libspeexdsp/mdf.c"
    "${SPEEXDSP_DIR}/libspeexdsp/preprocess.c"
    "${SPEEXDSP_DIR}/libspeexdsp/fftwrap.c"
    "${SPEEXDSP_DIR}/libspeexdsp/smallft.c"
    "${SPEEXDSP_DIR}/libspeexdsp/filterbank.c"
    "${SPEEXDSP_DIR}/libspeexdsp/resample.c"
)
target_include_directories(aegin_aec PRIVATE
    "${SPEEXDSP_DIR}/include"
    "${SPEEXDSP_DIR}/libspeexdsp"
)
target_compile_definitions(aegin_aec PRIVATE FLOATING_POINT USE_SMALLFT EXPORT=)
target_compile_options(aegin_aec PRIVATE -O3 -fvisibility=hidden -Wno-unused-parameter -Wno-sign-compare)
target_link_options(aegin_aec PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(aegin_aec PRIVATE m android log)
