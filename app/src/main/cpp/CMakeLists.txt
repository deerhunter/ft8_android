cmake_minimum_required(VERSION 3.22.1)

project(gridfox_ft8 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 99)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(FT8_LIB_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../../../../vendor/ft8_lib)

add_library(
    gridfox_ft8
    SHARED
    native_ft8_jni.cpp
    ${FT8_LIB_ROOT}/common/monitor.c
    ${FT8_LIB_ROOT}/ft8/constants.c
    ${FT8_LIB_ROOT}/ft8/crc.c
    ${FT8_LIB_ROOT}/ft8/decode.c
    ${FT8_LIB_ROOT}/ft8/ldpc.c
    ${FT8_LIB_ROOT}/ft8/message.c
    ${FT8_LIB_ROOT}/ft8/text.c
    ${FT8_LIB_ROOT}/fft/kiss_fft.c
    ${FT8_LIB_ROOT}/fft/kiss_fftr.c
)

target_include_directories(
    gridfox_ft8
    PRIVATE
    ${FT8_LIB_ROOT}
    ${FT8_LIB_ROOT}/common
    ${FT8_LIB_ROOT}/ft8
    ${FT8_LIB_ROOT}/fft
)

find_library(android-lib android)
find_library(log-lib log)

target_link_libraries(
    gridfox_ft8
    ${android-lib}
    ${log-lib}
    m
)
