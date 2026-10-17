# The vendored shell server is started with
#   app_process /system/bin ... moe.shizuku.server.ShizukuService
# while CLASSPATH points at our APK. app_process only sees the PRIMARY dex, so
# every class the server needs at startup must be kept there — otherwise the
# process dies with ClassNotFoundException.
-keep class moe.shizuku.server.** { *; }
-keep class moe.shizuku.starter.** { *; }
-keep class moe.shizuku.common.** { *; }
-keep class moe.shizuku.api.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class rikka.sui.** { *; }
-keep class rikka.rish.** { *; }
-keep class rikka.hidden.** { *; }

# rish 的客户端侧入口：终端进程用 app_process + CLASSPATH=<本 APK> 启动它，
# 只读得到**主 dex**。它同时还要在那里被 BaseDexClassLoader 按类名加载，
# 所以必须钉在主 dex 里。
-keep class moe.shizuku.manager.shell.** { *; }
