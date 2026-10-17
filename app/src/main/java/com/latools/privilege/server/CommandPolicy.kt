package com.latools.privilege.server

/**
 * 命令拦截的**纯判定逻辑**。
 *
 * ## 为什么要从 [CommandGuard] 里抽出来
 *
 * `CommandGuard.check` 混了三件事：读 Binder 调用方、做判定、发通知并抛异常。
 * 其中只有判定是"策略"，而且它是最容易写错、最需要反复回归的部分
 * （漏判 = 攻击者得手；误判 = 正常功能被拦掉，用户会想办法关掉整个防护）。
 *
 * 抽成不依赖任何 Android 类的纯对象之后，判定就能用普通 JVM 单测覆盖
 * （见 `CommandPolicyTest`）—— 否则要验证它只能靠真机上装一个"敌对应用"，
 * 成本高到实际不会做，最后就变成"没人敢动这段代码"。
 *
 * 调用方（uid/签名豁免）仍留在 [CommandGuard] 里，因为那需要 Binder 与包管理。
 */
internal object CommandPolicy {

    /**
     * 在命令里找出被针对的受保护包。
     *
     * 判定分两层：
     *  1. **直接匹配**命令文本；
     *  2. **解码 base64 载荷后再匹配** —— 这是实测抓到的真实绕过手法：
     *     ```
     *     sh -c sh -c "$(echo 'KGFTIGZvcmNlLXN0b3AgY29tLm1hdG9vbHMuYXBw' | base64 -d …)"
     *     ```
     *     命令文本里没有 `force-stop`、也没有包名，任何按关键词的匹配都判它无害；
     *     但明文就摆在命令里，只是被编码了 —— 解回来再判一次，这条绕法就失效了。
     *
     * @return 命中的包名（原样返回受保护集合里的名字）；没有命中返回 null
     */
    fun findTarget(command: String, protectedPackages: Set<String>): String? {
        if (command.isEmpty() || protectedPackages.isEmpty()) return null

        matchDirect(command, protectedPackages)?.let { return it }

        val payloads = decodeBase64Payloads(command)
        for (payload in payloads) {
            matchDirect(payload, protectedPackages)?.let { return it }
        }
        // 载荷可能被切成几段分别编码（对手用多个 echo 拼一条命令），
        // 拼起来再判一次。
        if (payloads.size > 1) {
            matchDirect(payloads.joinToString(" "), protectedPackages)?.let { return it }
        }
        return null
    }

    private fun matchDirect(text: String, protectedPackages: Set<String>): String? {
        if (!isDestructive(text)) return null
        val lowered = text.lowercase()
        return protectedPackages.firstOrNull { containsPackage(lowered, it.lowercase()) }
    }

    /**
     * 抽出命令里的 base64 载荷并解码。
     *
     * 只在命令里出现**解码器或管道到 shell** 时才尝试解码，避免把普通的长参数
     * 也当 base64 解一遍（那会引入无谓的误判面）。解码后用可打印性过滤掉解错的垃圾。
     */
    fun decodeBase64Payloads(command: String): List<String> {
        val lowered = command.lowercase()
        val compact = lowered.replace(" ", "")
        val suspicious = "base64" in lowered ||
            "|sh" in compact ||
            "xxd" in lowered ||
            "openssl" in lowered ||
            "rev" in lowered
        if (!suspicious) return emptyList()

        return BASE64_TOKEN.findAll(command)
            .take(MAX_PAYLOADS)
            .mapNotNull { match ->
                runCatching {
                    val bytes = java.util.Base64.getMimeDecoder().decode(match.value)
                    if (bytes.isEmpty() || bytes.size > MAX_DECODED_BYTES) return@runCatching null
                    val text = String(bytes, Charsets.UTF_8)
                    text.takeIf { it.isNotEmpty() && it.all(::isPrintableOrSpace) }
                }.getOrNull()
            }
            .toList()
    }

    private fun isPrintableOrSpace(c: Char): Boolean =
        c.code in 0x20..0x7E || c == '\n' || c == '\r' || c == '\t'

    /**
     * 是否属于"破坏性"操作。
     *
     * 只收**指向应用管理的**动词。刻意不收裸的 "clear" / "delete"：
     * 它们在大量无害命令里以子串形式出现（`logcat -c` 的包装、各种 `--clear` 参数），
     * 而误拦的代价不只是"多拦一次"——一个本该正常的工具会因为莫名其妙的
     * 安全异常而失效，用户随后会去关掉防护。需要覆盖 `pm clear` 时用带上下文的
     * `"pm clear"` / `"cmd package clear"`，而不是裸词。
     */
    fun isDestructive(command: String): Boolean {
        // 空白归一化：`am  force  stop` 这种多空格的写法不该绕过多词动词
        // （`force stop`）。shell 会把它当同一个词序列执行，我们的匹配也必须一致。
        val lowered = command.lowercase().replace(WHITESPACE, " ")
        return DESTRUCTIVE_VERBS.any { lowered.contains(it) }
    }

    private val WHITESPACE = Regex("\\s+")

    /**
     * 命令里是否**以完整包名**出现 [packageName]。
     *
     * ## 为什么不能直接 `contains`
     *
     * 子串匹配会把"名字以受保护包名开头的另一个包"误当成目标：
     *
     * ```
     * am force-stop com.latools.app2      ← 受保护的其实是 com.latools.app
     * ```
     *
     * 这类误判方向是**误拦**（拒绝了一个合法操作），看起来"更安全"，
     * 但它同时也让人不敢加更多的受保护包 —— 最终削弱的是防护本身。
     * 所以这里要求两侧都是"包名字符之外的边界"。
     *
     * 同时必须保住这些真实写法（都要判为命中）：
     * ```
     * am force-stop com.latools.app
     * am force-stop 'com.latools.app'         引号
     * am force-stop "com.latools.app";
     * sh -c "am force-stop com.latools.app"
     * com.latools.app/com.latools.app.MainActivity   ← 组件形式 pkg/component
     * ```
     * 这些写法里包名两侧分别是：行尾、空格、引号、分号、斜杠 —— 都不是包名字符。
     */
    fun containsPackage(command: String, packageName: String): Boolean {
        if (packageName.isEmpty()) return false
        var index = command.indexOf(packageName)
        while (index >= 0) {
            val before = command.getOrNull(index - 1)
            val after = command.getOrNull(index + packageName.length)
            if (!isPackageChar(before) && !isPackageChar(after)) return true
            index = command.indexOf(packageName, index + 1)
        }
        return false
    }

    /**
     * 「篡改我们自己人的安全状态」类命令：权限、无障碍、后台策略、设备管理员。
     *
     * ## 为什么必须单独一条规则，而不能只靠 [findTarget]
     *
     * 典型的这类攻击**根本不出现我们的包名**。最典型的是关无障碍：
     *
     * ```
     * settings put secure enabled_accessibility_services com.other.svc   ← 我们的服务被"删掉"了
     * settings put secure accessibility_enabled 0
     * pm revoke com.latools.app android.permission.POST_NOTIFICATIONS    ← 撤权限
     * appops set com.latools.app RUN_ANY_IN_BACKGROUND ignore           ← 掐后台
     * cmd deviceidle whitelist -com.latools.app                         ← 踢出省电白名单
     * ```
     *
     * 前两条里我们的包名**一个字都没有**，按包名匹配的判定永远看不见它。
     * 所以这里改成按**动作**判：只要调用方不是自己人，就不许通过我们的特权通道
     * 去写这些安全状态 —— 至于它想改谁，那是它自己的事，与我们无关。
     */
    /**
     * 「篡改安全状态」类命令的判定。
     *
     * ## 为什么需要 [protectedPackages] 参数（真机故障修出来的）
     *
     * 原实现**完全按动作判、不看目标**，注释里写的是"至于它想改谁，那是它自己的事，
     * 与我们无关"。那个假设在"本模块只是自家通道"时成立，但**本模块同时也是
     * Shizuku 服务端** —— 所有持有 Shizuku 权限的应用都会经过这里，于是：
     *
     * ```
     * 某输入法/自动化工具：pm grant 自己的包 某权限      → 被判 tamper，拦掉
     * 某应用管理器：       appops set 自己的包 ...       → 被判 tamper，拦掉
     * ```
     *
     * 这就是用户报告的"把某些软件的 Shizuku 误判成使用特权接口给拦了"。
     *
     * 所以规则拆成两半：
     *  - **动词类**（pm grant / appops set / pm disable …）：只有在命令**点名了受保护包**
     *    时才算篡改 —— 不点名就与我们无关，放行（仍会进审计）；
     *  - **敏感设置键**（无障碍 / 通知读取 / 输入法 / VPN）：维持"出现就拦"，
     *    因为这类攻击正是靠**省略**我们的服务名来生效的，按包名匹配永远看不见它。
     *    代价是少数会写这些键的第三方工具仍会被拦 —— 用户可以在模块里对它们
     *    单独开「完全信任」（那条路径的 bug 已一并修复）。
     */
    fun isSecurityTamper(
        command: String,
        protectedPackages: Set<String> = emptySet(),
    ): Boolean {
        val lowered = command.lowercase().replace(WHITESPACE, " ")

        /*
         * 先判敏感设置键：这条不要求点名（省略式攻击），所以放在前面。
         * `settings put system xxx` 之类的正常写法不会命中这些键。
         */
        val isSettingsWrite = lowered.contains("settings put ") ||
            lowered.contains("settings delete ") ||
            lowered.contains("settings reset ")
        if (isSettingsWrite && SENSITIVE_SETTINGS_KEYS.any { lowered.contains(it) }) return true

        /*
         * 动词类：必须点名受保护包才算篡改。
         *
         * 这里用 [containsPackage]（带包名边界）而不是裸 `contains`，
         * 理由见该函数的说明：`com.latools.app2` 不该被当成 `com.latools.app`。
         */
        if (protectedPackages.none { containsPackage(lowered, it.lowercase()) }) return false
        return TAMPER_VERBS.any { lowered.contains(it) }
    }

    /** 改安全状态的动作。只要出现就拦（对非自己人而言，这些都只有恶意用途）。 */
    private val TAMPER_VERBS = listOf(
        // 权限
        "pm revoke", "pm grant", "pm clear", "pm set-permission-flags", "pm reset-permissions",
        // 启停 / 冻结
        "pm disable", "pm enable", "pm suspend", "pm unsuspend",
        // appops（后台、悬浮窗、定位等策略）
        "appops set", "appops reset", "cmd appops set", "cmd appops reset",
        // 省电白名单
        "deviceidle whitelist -", "deviceidle whitelist-",
        // 设备管理员 / 设备所有者
        "dpm set-device-owner", "dpm remove-active-admin", "set-active-admin",
    )

    /** 被篡改后影响最大的几个安全设置键（无障碍、通知读取、输入法、VPN 等）。 */
    private val SENSITIVE_SETTINGS_KEYS = listOf(
        "enabled_accessibility_services",
        "accessibility_enabled",
        "accessibility_button_targets",
        "enabled_notification_listeners",
        "enabled_input_methods",
        "default_input_method",
        "enabled_vr_listeners",
        "always_on_vpn_app",
        "touch_exploration_enabled",
    )

    private fun isPackageChar(c: Char?): Boolean =
        c != null && (c.isLetterOrDigit() || c == '_' || c == '.')

    // ---------------------------------------------------------------- 危险命令
    //
    // 「危险命令」与上面的「篡改」是两回事：
    //   · 篡改 = 有人在动**我们**的安全状态（针对我们）；
    //   · 危险 = 这条命令**本身**就能危害设备安全，与它针对谁无关。
    //
    // ⚠️ 判定范围必须限定在 **shell(uid 2000) 真能执行** 的动作上。
    //    本模块的常规后端就是 ADB shell —— "shell 能做"等价于"ADB 能做"。
    //    root 专属的东西（写分区、mkfs、remount rw、setenforce）在这里拦了也没用：
    //    系统本来就会拒绝，只会给合法的能力探测塞一个看不懂的异常。

    /**
     * 是否是 shell 能执行、且危害设备安全的命令。
     *
     * 只收四类，每类都对应一个**真实可执行的攻击面**：
     *   1. 设备所有者/管理员变更（正常应用绝无此需求）；
     *   2. 装包，含会话式安装（可绕过只看 `pm install` 的检测）；
     *   3. 把系统应用装回来 / 回退出厂版本；
     *   4. 关安装校验、关 ADB、指定模拟定位、劫持 VPN 等设置写入。
     *
     * 刻意**不**收：卸载/停用普通应用、`pm grant` 等 —— 那是应用管理器的正常工作，
     * 拦了就是上一轮那个"误拦第三方 Shizuku 应用"的故障。
     */
    fun isDangerousCommand(command: String): Boolean {
        val lowered = command.lowercase().replace(WHITESPACE, " ")

        /*
         * ───────────────────────────────────────────────────────────────────
         *  只收 **shell(uid 2000) 真能执行** 的危险动作。
         *
         *  踩过的坑：第一版收的是「写块设备 / mkfs / remount rw / rm /system /
         *  setenforce 0」—— 那些**全是 root 专属**，Shizuku 下必然 permission denied。
         *  拦它们没有收益，只会给合法的能力探测塞一个看不懂的 SecurityException。
         *
         *  下面这些才是 shell 真做得到的（ADB 都能做，shell 就能做）。
         * ───────────────────────────────────────────────────────────────────
         */

        // 1) 设备所有者 / 设备管理员变更 —— 正常应用绝不需要，无条件拦
        if (DEVICE_ADMIN_MARKERS.any { lowered.contains(it) }) return true

        // 2) 装包（含会话式安装：install-create/-write/-commit 能绕过简单检测）
        if (INSTALL_MARKERS.any { lowered.contains(it) }) return true

        // 3) 把已卸载的系统应用装回来 / 系统应用回退出厂版本
        if (lowered.contains("install-existing") || lowered.contains("uninstall-system-updates")) {
            return true
        }

        /*
         * 4) 改安全设置。
         *
         * 只在**写入**时判（`settings put/delete/reset`）—— 读取（`settings get`）
         * 是无害的，且排查工具经常读这些键。
         */
        if (isSettingsWrite(lowered) && DANGEROUS_SETTINGS_MARKERS.any { lowered.contains(it) }) {
            return true
        }

        return false
    }

    /** 写设置的动作（读不算）。 */
    private fun isSettingsWrite(lowered: String): Boolean =
        lowered.contains("settings put ") ||
            lowered.contains("settings delete ") ||
            lowered.contains("settings reset ")

    /**
     * 设备所有者 / 设备管理员变更。
     *
     * shell 真的可以做这些（`adb shell dpm set-device-owner` 就是标准激活方式），
     * 而正常应用没有任何理由替用户改设备管理者 —— 拦掉没有误伤面。
     */
    private val DEVICE_ADMIN_MARKERS = listOf(
        "dpm set-device-owner",
        "dpm remove-active-admin",
        "dpm force-remove-active-admin",
        "dpm set-active-admin",
        "dpm set-profile-owner",
    )

    /** 装包相关。会话式三件套单独列出，因为最简单的检测只看 `pm install`。 */
    private val INSTALL_MARKERS = listOf(
        "pm install",
        "cmd package install",
        "install-create",
        "install-write",
        "install-commit",
        "pm install-abandon",
    )

    /**
     * 写入即危险的安全设置项。
     *
     * 判据是「键名 + 关闭值」成对出现：把校验**打开**（=1）不是攻击，
     * 只有关掉它才是。这样连"把安全项改回正确值"的修复命令也能放行。
     */
    private val DANGEROUS_SETTINGS_MARKERS = listOf(
        // 关安装校验（装恶意包的前置步骤）
        "package_verifier_enable 0",
        "verifier_verify_adb_installs 0",
        // 关开发者选项 / ADB（让用户没法排查）
        "adb_enabled 0",
        "development_settings_enabled 0",
        // 指定模拟定位应用（伪造位置）
        "mock_location",
        // 劫持全部流量
        "always_on_vpn_app",
    )

    // ------------------------------------------------- 冻结系统应用（按设备名单）
    //
    // 系统应用被停用/冻结，后果不是"某个 App 用不了"，而是可能导致系统功能异常、
    // 甚至开机异常。所以这条规则保护的是**设备本身**，名单必须来自设备
    // （`FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP` 实时枚举），不能写死。

    /**
     * 命令是否在**冻结/停用系统应用**。
     *
     * @param systemPackages 设备上的系统应用包名（由 [CommandGuard] 实时枚举后传入）
     * @return 命中的系统应用包名；没有命中返回 null
     */
    fun findSystemAppTarget(command: String, systemPackages: Set<String>): String? {
        if (systemPackages.isEmpty()) return null
        if (!isDestructive(command)) return null
        val lowered = command.lowercase().replace(WHITESPACE, " ")
        return systemPackages.firstOrNull { containsPackage(lowered, it.lowercase()) }
    }

    /** base64 候选：够长才可能是载荷；太短的串解出来都是噪声。 */
    private val BASE64_TOKEN = Regex("[A-Za-z0-9+/]{16,}={0,2}")

    /** 最多解几个载荷 / 解出多大：防止对手用超长命令把我们拖死。 */
    private const val MAX_PAYLOADS = 8
    private const val MAX_DECODED_BYTES = 4096

    private val DESTRUCTIVE_VERBS = listOf(
        // 强停：`am force-stop` / `cmd activity force-stop` / `am kill`
        "force-stop",
        "force stop",
        "forcestop",
        "am kill",
        // 兜底：任何写法的 kill（kill -9、killall、pkill 都含这个子串）
        "kill",
        // 停用 / 挂起：`pm disable-user` / `pm suspend`
        "disable-user",
        "disable",
        "suspend",
        // 卸载 / 清数据：`pm uninstall` / `pm clear` / `cmd package clear`
        "uninstall",
        "pm clear",
        "cmd package clear",
        "clear-data",
    )
}
