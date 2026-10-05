cmake_minimum_required(VERSION 3.22)

project("latools_privilege")

set(CMAKE_CXX_STANDARD 17)

add_compile_options(-fdata-sections -ffunction-sections -fno-exceptions -fno-rtti -fno-threadsafe-statics)

find_package(boringssl REQUIRED CONFIG)

# ADB wireless-debugging pairing primitives (SPAKE2 + HKDF).
add_library(adb SHARED
        adb_pairing.cpp
        misc.cpp)

target_link_libraries(adb log boringssl::crypto_static)

# Shizuku's privileged bootstrap, shipped as an executable named libshizuku.so
# and run over adb as the shell user. Kept as upstream has it.
add_executable(libshizuku.so
        starter.cpp misc.cpp selinux.cpp cgroup.cpp)

target_link_libraries(libshizuku.so log)