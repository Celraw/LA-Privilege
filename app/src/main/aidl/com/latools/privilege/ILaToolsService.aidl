// LA 工具箱专属高权限通道。
//
// 与对外公开的 IPrivilegeService 的区别：
//   · IPrivilegeService —— **权限中枢**，任何应用都能申请，按 uid + 用户批准授权；
//   · ILaToolsService   —— **专属通道**，只服务于与本模块同签名的应用（LA 工具箱），
//                          不需要逐个批准，并且能操作"保护名单""保活""自我保护"
//                          这类只应该由我们自己人碰的管理动作。
//
// 签名校验在服务实现里**逐调用**做（见 LaToolsService.requireFamily）；
// 不依赖清单上的 android:permission，是因为那样要求 LA 工具箱也改清单，
// 而这条通道的定位就是"自家应用开箱即用"。
//
// ⚠️ 本文件在提权模块与 LA 工具箱两侧各有一份，必须**逐字一致** ——
//    AIDL 的事务号按方法声明顺序分配，任何顺序/签名差异都会导致跨进程调用错位
//    （表现为"调 A 执行了 B"，极难排查）。
//    改动流程：先改模块侧，再把同一份内容复制到工具箱侧；两边的 getApiVersion 同步递增。
//    新增方法**只能追加到末尾**，绝不能插在中间。
package com.latools.privilege;

interface ILaToolsService {
    /** 契约版本，新增方法时递增（客户端据此做能力探测）。当前 2。 */
    int getApiVersion();

    /** 后端、家族策略、保护名单的当前状态（JSON，字段稳定）。 */
    String getStatus();

    /** 以当前可用后端执行命令；返回 [exitCode, stdout, stderr]。 */
    String[] exec(String command);

    /** 该包是否属于同签名家族。 */
    boolean isFamily(String packageName);

    /** 「同签名家族默认高权限」开关。 */
    boolean isFamilyAutoGrant();
    boolean setFamilyAutoGrant(boolean enabled);

    /** 让某个包加入/退出"受保护"名单（拒绝被强停/停用/卸载/清数据）。 */
    boolean setProtected(String packageName, boolean protect);

    /** 拉起某个包（被杀之后的复活动作）。 */
    boolean bringToFront(String packageName);

    /**
     * 接收「静默唤醒」令牌（LA 工具箱 → 模块）。
     *
     * ## 为什么要有这个交换
     *
     * 工具箱的静默唤醒 Provider 必须导出（调用方是 Shizuku 借来的 uid 2000），
     * 而**签名级权限对借来的身份无效** —— shell 是 AOSP 用系统密钥签的，不是我们的签名
     * （实测被系统拒绝）。所以鉴权退到「uid=2000 + 令牌」双因子。
     *
     * 令牌由工具箱每次安装随机生成，经这条**已按签名逐调用校验**的通道交给模块，
     * 避免在两个 APK 里硬编码密钥（反编译可得）。每次安装的令牌都不同。
     */
    boolean setWakeToken(String token);

    // ---- 自我保护（系统级防卸载 / 防冻结）----------------------------------
    //
    // 为什么放在模块侧而不是工具箱自己调：
    //   1. 防卸载要 DevicePolicyManager.setUninstallBlocked，只有 **device owner** 能对
    //      其它包调用。本模块自己就是 device owner（`dpm list-owners` 可查），工具箱不是。
    //   2. 防冻结要把包加进 Doze 白名单（`cmd deviceidle whitelist`），需要 shell/root 身份，
    //      也只有本模块手里有。
    //
    // 所以工具箱只负责「开关」，真正的系统操作由模块执行。两边通过下面 4 个方法对接。

    /**
     * 系统级防卸载：把 [packageName] 标记为不可卸载 / 不可停用。
     *
     * 调的是 `DevicePolicyManager.setUninstallBlocked(admin, pkg, blocked)`。
     * 生效后系统会拒绝该包的 `pm uninstall` 与 `pm disable-user`，
     * 从设置里点「卸载」也会被拦下。
     *
     * @return true 表示操作已被系统接受。模块不是 device owner 时返回 false。
     */
    boolean setUninstallBlocked(String packageName, boolean blocked);

    /** 查询 [packageName] 当前是否被标记为不可卸载。 */
    boolean isUninstallBlocked(String packageName);

    /**
     * 防停用 / 防冻结：开启或关闭**看护脚本**。
     *
     * ## 这不是 Doze 白名单
     *
     * 第一版这里做的是 `cmd deviceidle whitelist`（省电白名单）—— 那是**后台**冻结，
     * 用户要的是**应用被停用/冻结**（`pm disable-user`、被冻结后拉不回来）：
     *
     * ```
     * 「后台冻结」= 系统限制它联网/唤醒       ← Doze 白名单能缓解
     * 「停用冻结」= enabled 状态被改成 2/3     ← 只有 pm enable 能救回来
     * 「进程被杀」= stopped=true               ← 只有 am start 能清掉
     * ```
     *
     * 所以这个开关控制的是模块里**已有的**看护脚本（`KeepAliveManager`）：
     * 它会周期检查同签名家族（含工具箱）的 `enabled` 状态，是 2/3 就 `pm enable`；
     * 被杀了就 `am start` 拉回来。开启 = 启动看护，关闭 = 停掉看护。
     *
     * @return true 表示看护脚本已成功拉起 / 已停止。
     */
    boolean setFreezeGuard(boolean enabled);

    /** 查询看护脚本当前是否在运行。 */
    boolean isFreezeGuard();
}
