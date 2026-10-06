# LA Privilege

**高级权限管理器** —— 一个彻底移除 Root 依赖的集中式权限中枢。

本应用通过 **Shizuku**（ADB / shell 身份）与 **Dhizuku**（Device Owner 身份）获取高级权限，
再把这些权限**授权给其他应用**使用，同时支持安装运行 **AxManager 格式的免 Root 模块**。

- 包名：`com.latools.privilege`
- 最低版本：Android 12（API 31）
- 编译版本：API 37

---

## 与 KernelSU Manager 的关系

本工程由 KernelSU 的 Manager 应用改造而来，但**内核态与 Root 用户态代码已全部移除**：

| 已删除 | 说明 |
| --- | --- |
| `kernel/` | 内核模块（supercall、allowlist、sucompat、app_profile……） |
| `userspace/ksud` | Rust 用户态守护进程 |
| `userspace/meta-overlayfs` | 模块挂载实现 |
| `uapi/` `js/` `website/` `scripts/` | 内核接口、WebUI JS 库、文档站、构建脚本 |
| `manager/app/src/main/cpp/` | JNI supercall 桥（`ksu.cc` / `jni.cc` / `adbroot.cc`） |
| `manager/.../magica/` | 基于 zygote preload 的 Root 服务 |
| `Natives.kt` | 直连内核的 supercall 封装 |
| `libsu` 依赖 | root shell（`su`）执行层 |

保留并改造的部分：Compose UI 骨架（Material 3 + Miuix 双主题）、模块管理界面、
下载器、Markdown 渲染、设置存储。

---

## 架构

```
com.latools.privilege
├── privilege/                 权限核心层
│   ├── PrivilegeManager.kt    中央调度：后端选择、状态、命令与文件通道、授权记账
│   ├── ShizukuBackend.kt      Shizuku 后端（绑定 shell 身份的 UserService）
│   ├── DhizukuBackend.kt      Dhizuku 后端（device owner 远程进程）
│   ├── PrivilegeStatus.kt / PrivilegeBackend.kt / ShellResult.kt
├── shell/
│   └── PrivilegeShellService.kt  运行在 shell/root 身份的 UserService 实现
├── server/
│   └── PrivilegeService.kt    对外导出的 AIDL 服务（其他应用绑定入口）
├── grant/
│   ├── GrantStore.kt          授权列表持久化（按 uid）
│   └── PendingGrantRequests.kt 待处理的授权请求
├── module/
│   ├── AxModuleManager.kt     AxManager 插件：安装 / 卸载 / 启停 / Action / WebUI
│   └── AxModule.kt            插件模型与 module.prop 解析
└── ui/                        Compose 界面（首页 / 授权管理 / 模块 / 设置 / 关于）
```

### 权限后端

两个后端都是**非 Root** 的：

- **Shizuku**：Shizuku 以 ADB（uid 2000）或 Root 启动后向应用发放 binder。
  本应用通过 `Shizuku.bindUserService()` 绑定自己的 `PrivilegeShellService`，
  在 shell 身份下执行命令与读写文件（现代 Shizuku 推荐做法，取代已废弃的 `newProcess`）。
- **Dhizuku**：Dhizuku 把 Device Owner（或 Profile Owner）身份开放给其他应用。
  本应用调用 `Dhizuku.newProcess()` 以该身份执行命令。

两者都支持命令执行与文件读写；Shizuku 走 binder 直传，Dhizuku 走 base64 分块隧道。

### 对外授权（中央模块契约）

其他应用绑定 `com.latools.privilege.server.PrivilegeService`：

```xml
<service android:name="…ClientService" />
<queries>
    <package android:name="com.latools.privilege" />
</queries>
```

```kotlin
val intent = Intent("com.latools.privilege.action.PRIVILEGE_SERVICE")
    .setPackage("com.latools.privilege")
bindService(intent, connection, Context.BIND_AUTO_CREATE)

// 绑定成功后
val service = IPrivilegeService.Stub.asInterface(binder)
service.requestGrant(callback)          // 请求用户授权，结果异步回调
if (service.apiVersion >= 2) {
    // 必须由当前处于前台的申请方启动，效果与 Dhizuku.requestPermission() 相同。
    startActivity(service.grantIntent)
}
val result = service.exec("id -u")      // [exitCode, stdout, stderr]
```

调用顺序必须是 `requestGrant(callback)` 后立即启动 `grantIntent`。Intent 内含与当前
Binder UID 绑定的一次性令牌，其他应用无法伪造或领取这次授权请求。API v1 客户端仍可
运行，但只能通过通知进入授权页；升级到 API v2 才能直接在当前应用上方弹出。

`exec` / `execAsync` 会校验调用方 UID、包名、签名及对应后端，未授权返回 `code = -13`。
授权列表可在应用内「授权管理」页面随时撤销。

### 模块系统（AxManager 插件）

模块遵循 [AxManager 插件协议](https://fahrez182.github.io/AxManager/plugin/what-is-plugin.html)，
安装到 `/data/user_de/0/com.android.shell/axeron/plugins/<MODID>/`：

```
<MODID>/
├── module.prop         # 必需：id / name / version / versionCode / author / description / axeronPlugin
├── action.sh           # 可选：Action 按钮执行的脚本
├── uninstall.sh        # 可选：卸载时执行
├── customize.sh        # 可选：安装后执行
├── system/bin          # 可选：加入 PATH
└── webroot/index.html  # 可选：模块 WebUI
```

安装流程：应用端解析 zip → 校验 `module.prop` 与 id 合法性 → 通过权限后端逐文件写入
目标目录（防目录穿越，跳过 `META-INF/`）→ `chmod -R 755` → 尽力执行 `customize.sh`。

---

## 构建

```bash
cd manager
./gradlew :app:assembleDebug     # 或 assembleRelease
```

需要 JDK 21 与 Android SDK（compileSdk 37、build-tools 37.0.0）。
发布签名通过 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` 属性提供
（参见 `manager/sign.example.properties`）。

可用 `-PLATOOLS_NAME=` 与 `-PLATOOLS_PACKAGE_NAME=` 覆盖应用名与包名。

---

## 已移除的 Root 能力对照

| 原功能 | 现状 |
| --- | --- |
| Superuser 授权列表、su 日志 | 移除；改为「授权管理」（本模块对外的授权） |
| App Profile（SELinux / uid / gid / capability） | 移除；应用隔离不再由本应用控制 |
| 内核刷写（boot 镜像 patch、LKM、KMI） | 移除 |
| KernelSU 模块（overlay 挂载） | 替换为 AxManager 免 Root 插件 |
| ksud 命令通道 | 替换为 Shizuku UserService / Dhizuku 远程进程 |
| ksud HTTP WebUI 服务 | 替换为单页 `webroot/index.html` 内嵌加载 |

---

## 许可

本项目源自 KernelSU（GPL-3.0），继续遵循同一许可，详见 `LICENSE`。
Shizuku API 与 Dhizuku API 分别归其作者所有。
