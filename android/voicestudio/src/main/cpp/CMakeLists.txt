cmake_minimum_required(VERSION 3.22.1)
project(voicemp3 C)

# LAME 3.100 (LGPL, see lame/LICENSE) built from source as its own shared library.
file(GLOB LAME_SOURCES lame/libmp3lame/*.c)
add_library(voicemp3 SHARED mp3.c ${LAME_SOURCES})
target_include_directories(voicemp3 PRIVATE lame/include lame/libmp3lame)
target_compile_definitions(voicemp3 PRIVATE STDC_HEADERS HAVE_LIMITS_H HAVE_STDINT_H ieee754_float32_t=float)
target_compile_options(voicemp3 PRIVATE -O2 -ffunction-sections -fdata-sections -fvisibility=hidden -w)
# 16 KB pages are required by newer Android phones.
target_link_options(voicemp3 PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--build-id=none)
target_link_libraries(voicemp3 m)
