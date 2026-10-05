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
