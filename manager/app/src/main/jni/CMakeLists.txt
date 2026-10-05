cmake_minimum_required(VERSION 3.22)

project("latools_privilege")

set(CMAKE_CXX_STANDARD 17)

add_compile_options(-fdata-sections -ffunction-sections -fno-exceptions -fno-rtti -fno-threadsafe-statics)

# Android 15+ can run on 16 KB page size devices; without this the packaged
# executables and libraries fail the platform's alignment check.
add_link_options(-Wl,-z,max-page-size=16384)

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

# Shizuku's rish native library (rikka.rish). The vendored server loads it while
# starting up - Service -> RishConfig.loadLibrary() looks for
# "librish.so" under -Dshizuku.library.path, which the starter points at this
# APK's native library dir. Without it the server dies with
# UnsatisfiedLinkError before it can publish its binder.
add_library(rish SHARED
        rish/main.cpp
        rish/pts.cpp
        rish/rikka_rish_RishTerminal.cpp
        rish/rikka_rish_RishHost.cpp)

target_link_libraries(rish log)