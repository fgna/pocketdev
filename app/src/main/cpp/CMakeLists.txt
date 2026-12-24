cmake_minimum_required(VERSION 3.22.1)
project(pocketdev_llama C CXX)

# Without a library for its processor, Android would refuse to install the app at all.
if (ANDROID AND NOT CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64")
    add_library(pocketdev-llama SHARED unsupported.c)
    target_link_options(pocketdev-llama PRIVATE -Wl,--build-id=none)
    return()
endif()

# llama/ is an unchanged part of llama.cpp, see scripts/update-llama.sh.
set(LLAMA ${CMAKE_CURRENT_SOURCE_DIR}/llama)
set(GGML ${LLAMA}/ggml/src)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)

# An unoptimized model runner is unusable, so debug builds of the app get the same one.
add_compile_options(-O3 -DNDEBUG -UDEBUG -w -fvisibility=hidden -ffunction-sections -fdata-sections)
# The place of the checkout must not end up in the library.
add_compile_options(-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=.)

# Upstream generates these headers. ggml.c refuses to compile if its major version is another one.
file(STRINGS ${LLAMA}/COMMIT COMMIT LIMIT_COUNT 1)
file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/version/ggml-version.h
    "#pragma once\n#define GGML_VERSION \"1\"\n#define GGML_COMMIT \"${COMMIT}\"\n#define GGML_VERSION_MAJOR 1\n#define GGML_VERSION_MINOR 0\n#define GGML_VERSION_PATCH 0\n")
file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/version/llama-version.h
    "#pragma once\n#define LLAMA_VERSION \"0\"\n#define LLAMA_COMMIT \"${COMMIT}\"\n")

set(INCLUDES ${LLAMA}/include ${LLAMA}/ggml/include ${GGML} ${GGML}/ggml-cpu ${LLAMA}/src ${CMAKE_CURRENT_BINARY_DIR}/version)
add_compile_definitions(_GNU_SOURCE GGML_USE_CPU GGML_USE_CPU_REPACK)

file(GLOB LLAMA_SOURCES CONFIGURE_DEPENDS ${LLAMA}/src/*.cpp)
file(GLOB LLAMA_MODELS CONFIGURE_DEPENDS ${LLAMA}/src/models/*.cpp)
add_library(llama OBJECT ${LLAMA_SOURCES} ${LLAMA_MODELS}
    ${GGML}/ggml.c ${GGML}/ggml.cpp ${GGML}/ggml-alloc.c ${GGML}/ggml-backend.cpp ${GGML}/ggml-backend-meta.cpp
    ${GGML}/ggml-backend-reg.cpp ${GGML}/ggml-backend-dl.cpp ${GGML}/ggml-opt.cpp ${GGML}/ggml-threading.cpp
    ${GGML}/ggml-quants.c ${GGML}/gguf.cpp)
target_include_directories(llama PRIVATE ${INCLUDES})
set_target_properties(llama PROPERTIES UNITY_BUILD ON UNITY_BUILD_BATCH_SIZE 16)
get_target_property(ALL_SOURCES llama SOURCES)
list(REMOVE_ITEM ALL_SOURCES ${LLAMA_MODELS})
set_source_files_properties(${ALL_SOURCES} PROPERTIES SKIP_UNITY_BUILD_INCLUSION ON)

find_package(Threads REQUIRED)

# One library for each instruction set; the app loads the one that the phone supports.
function(add_engine name arch)
    file(GLOB CPU_SOURCES CONFIGURE_DEPENDS ${GGML}/ggml-cpu/*.c ${GGML}/ggml-cpu/*.cpp ${GGML}/ggml-cpu/amx/*.cpp
        ${GGML}/ggml-cpu/tiled/*.cpp ${GGML}/ggml-cpu/llamafile/*.cpp
        ${GGML}/ggml-cpu/arch/${arch}/quants.c ${GGML}/ggml-cpu/arch/${arch}/repack.cpp)
    add_library(${name} SHARED engine.cpp ${CPU_SOURCES} $<TARGET_OBJECTS:llama>)
    target_include_directories(${name} PRIVATE ${INCLUDES})
    target_compile_definitions(${name} PRIVATE GGML_USE_LLAMAFILE)
    target_compile_options(${name} PRIVATE ${ARGN})
    target_link_libraries(${name} PRIVATE Threads::Threads ${CMAKE_DL_LIBS})
    target_link_options(${name} PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--build-id=none)
endfunction()

if (CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
    add_engine(pocketdev-llama arm -march=armv8-a)
    add_engine(pocketdev-llama-dotprod arm -march=armv8.2-a+dotprod+fp16)
elseif (CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
    # Only for the tests on a development computer.
    add_engine(pocketdev-llama x86 -march=x86-64-v2)
else()
    message(FATAL_ERROR "Local models need a 64-bit processor")
endif()
