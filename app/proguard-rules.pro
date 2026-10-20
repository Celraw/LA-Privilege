# AIDL generated code: the user service stub and the exported privilege
# service are looked up by name / crossed process boundaries, so they must
# survive shrinking and obfuscation untouched.
-keep class com.latools.privilege.IPrivilegeShell { *; }
-keep class com.latools.privilege.IPrivilegeShell$Stub { *; }
-keep class com.latools.privilege.IPrivilegeService { *; }
-keep class com.latools.privilege.IPrivilegeService$Stub { *; }
-keep class com.latools.privilege.IPrivilegeCallback { *; }
-keep class com.latools.privilege.IPrivilegeCallback$Stub { *; }

# Shizuku instantiates the user service class from our APK by name.
-keep class com.latools.privilege.shell.PrivilegeShellService { *; }

# rish 客户端侧入口：由**终端进程**的 BaseDexClassLoader 按类名从本 APK 加载
# （moe.shizuku.manager.shell.Shell），R8 一旦改名/裁剪，终端里只会看到
# "Class not found" —— 报错点不在本应用里，极难排查。

# Privilege provider libraries.
-keep class rikka.shizuku.** { *; }
-keep class com.rosan.dhizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn com.rosan.dhizuku.**

# ---------------------------------------------------------------------------
# rikka.rish -- the interactive shell ("rish") that the SERVER runs.
#
# R8 removed this whole package in release builds, and the server then died at
# startup with:
#
#   F shizuku_server: runtime.cc:862] Pending exception
#     java.lang.ClassNotFoundException: rikka.rish.RishTerminal
#
# Why it got removed: RishTerminal is only referenced from Rish.java, and the
# server never calls Rish directly (it is the entry point for the terminal
# feature, reached by class name at runtime). R8 sees "never called" and drops
# the chain -- the reference in Rish.java does not save it once Rish itself is
# only reachable dynamically.
#
# ⚠️ This is a latent hole in upstream Shizuku's own keep rules, NOT something
# this project introduced. It stays invisible until someone builds a *release*
# (minified) server: debug builds skip R8 entirely, so the class is always
# present there and everything looks fine.
#
# Symptom to recognize: activation appears to succeed ("shizuku_starter exit
# with 0") but no shell process is left behind -- the server crashed right
# after being started.
-keep class rikka.rish.** { *; }
-dontwarn rikka.rish.**

# ---------------------------------------------------------------------------
# Server-side entry points and their reflection surface.
#
# The server main class is passed as a STRING to app_process:
#     app_process ... rikka.shizuku.server.ShizukuService
# and rikka.shizuku.server.util.Logger / LoggerKt look classes up by name.
# Shrinking anything in these packages can break the server in ways that only
# show up at runtime in the shell process, where a debugger is awkward to attach.
-keep class com.latools.privilege.server.** { *; }
-keep class rikka.shizuku.server.** { *; }
-keep class rikka.hidden.** { *; }
# moe.shizuku.* 里只有下面这些包是**按类名**被加载的，其余直接引用即可，
# 交给 R8 裁剪：
#   - manager.shell.Shell  : 终端进程用 BaseDexClassLoader 按名从本 APK 加载（rish）
#   - starter.ServiceStarter: app_process 用字符串类名启动内嵌服务端
#   - server.*             : 服务端进程内部的反射/日志按名查找
-dontwarn moe.shizuku.**

# app_process helpers (com.rosan.app_process) reach into hidden framework classes
# that are absent from the public SDK stubs -- LoadedApk is the first one R8 hits:
#
#   ERROR: R8: Missing class android.app.LoadedApk (referenced from:
#     com.rosan.app_process.NewProcess.createAppContext(...))
#
# Those classes DO exist at runtime: the server runs on the boot classpath where
# they are present. So this is a compile-time stub gap, not a real missing dep.
#
# Why this matters: without the rule the **release** build fails while **debug**
# succeeds (debug does not run R8). The failure therefore only appears the first
# time you try to ship, which is a nasty surprise.
-dontwarn com.rosan.app_process.**
-keep class com.rosan.app_process.** { *; }

# Boot image tooling (core/tasks) pulls in optional compressors.
-dontwarn com.github.luben.zstd.**
-dontwarn org.tukaani.xz.**
-dontwarn org.apache.commons.compress.**

# 实测：把整包 keep 收窄成三个精确 keep 后 APK 只小了约 0 MB，
# 但服务端/终端按类名加载的风险是真实的（只在运行时暴露），因此保持整包 keep。
-keep class moe.shizuku.** { *; }
