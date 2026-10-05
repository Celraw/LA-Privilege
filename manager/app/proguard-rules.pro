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

# Privilege provider libraries.
-keep class rikka.shizuku.** { *; }
-keep class com.rosan.dhizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn com.rosan.dhizuku.**

# Boot image tooling (core/tasks) pulls in optional compressors.
-dontwarn com.github.luben.zstd.**
-dontwarn org.tukaani.xz.**
-dontwarn org.apache.commons.compress.**
