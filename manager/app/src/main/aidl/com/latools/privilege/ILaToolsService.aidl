// LA 工具箱专属高权限通道。
//
// 与对外公开的 IPrivilegeService 的区别：
//   · IPrivilegeService —— **权限中枢**，任何应用都能申请，按 uid + 用户批准授权；
//   · ILaToolsService   —— **专属通道**，只服务于与本模块同签名的应用（LA 工具箱），
//                          不需要逐个批准，并且能操作"保护名单""保活"这类
//                          只应该由我们自己人碰的管理动作。
//
// 签名校验在服务实现里**逐调用**做（见 LaToolsService.requireFamily）；
// 不依赖清单上的 android:permission，是因为那样要求 LA 工具箱也改清单，
// 而这条通道的定位就是"自家应用开箱即用"。
package com.latools.privilege;

interface ILaToolsService {
    /** 契约版本，新增方法时递增（客户端据此做能力探测）。 */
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
     * 令牌由工具箱**每次安装随机生成**（不硬编码在 APK 里，避免反编译可得），
     * 通过**这条已按签名逐调用校验的通道**交给模块。模块存起来，唤醒时出示。
     *
     * 这样两个 APK 里都没有硬编码密钥，且每次安装的令牌都不同。
     */
    boolean setWakeToken(String token);
}
