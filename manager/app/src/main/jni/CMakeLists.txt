cmake_minimum_required(VERSION 3.22)

project("la_privilege_adb")

set(CMAKE_CXX_STANDARD 17)

add_compile_options(-fdata-sections -ffunction-sections -fno-exceptions -fno-rtti -fno-threadsafe-statics)

find_package(boringssl REQUIRED CONFIG)

# Only the pairing primitives (SPAKE2 + HKDF) are needed here. The privileged
# service itself still starts through app_process, so Shizuku's starter target
# is not built.
add_library(adb SHARED
        adb_pairing.cpp
        misc.cpp)

target_link_libraries(adb log boringssl::crypto_static)