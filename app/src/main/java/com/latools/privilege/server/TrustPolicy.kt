package com.latools.privilege.server

/**
 * 「完全信任」的**纯判定逻辑**。
 *
 * ## 这个开关的语义（一句话）
 *
 * 完全信任 = **模块不再对它做任何命令拦截**。
 * 理由很直接：这个功能的立意是"我们自己写的应用"，它的命令和模块的命令是同源的 ——
 * 再去逐条检查自己人，只会把正常功能拦死（真机上就发生过：工具箱调用模块去开
 * 无障碍服务，被自己的守卫以"篡改安全设置"为由拒绝，功能直接不可用）。
 *
 * ## 三条放行来源（都不可伪造或需用户显式同意）
 *
 * | 来源 | 判据 | 谁能拿到 |
 * | --- | --- | --- |
 * | 同签名家族 | 签名证书一致 | 只有持有我们私钥的构建 |
 * | 用户手动「完全信任」 | 用户在本模块界面点开关 | 任何已授权应用，由用户决定 |
 * | 模块自己 | 自身 uid | 模块内部调用 |
 *
 * ## 为什么抽成纯对象
 *
 * [CommandGuard] 混了 Binder 调用方解析、豁免判断、发通知、抛异常四件事，
 * 只有"豁免判断"是策略、也是唯一需要反复回归的部分。抽出来之后可以用普通 JVM
 * 单测覆盖（见 `TrustPolicyTest`）—— 否则要验证它只能靠真机装两个应用对打，
 * 成本高到实际不会做。
 */
internal object TrustPolicy {

    /**
     * 该调用方是否**完全信任**（即：所有命令一律放行，不做任何拦截）。
     *
     * @param callerPackage 调用方包名；为 null 表示解析不出来（uid 2000/1000 转发等）
     * @param exemptCallers 免检集合：同签名家族 + 模块自己
     * @param trustedPackages 用户显式「完全信任」的包名
     */
    fun isFullyTrusted(
        callerPackage: String?,
        exemptCallers: Set<String>,
        trustedPackages: Set<String>,
    ): Boolean {
        if (callerPackage.isNullOrBlank()) return false
        return callerPackage in exemptCallers || callerPackage in trustedPackages
    }
}
