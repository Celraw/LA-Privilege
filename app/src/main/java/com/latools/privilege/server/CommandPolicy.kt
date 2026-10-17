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
    //   · 危险 = 这条命令**本身**就能把设备搞坏，与它针对谁无关。
    //
    // 目标场景：某个应用借我们的特权通道去写分区、改系统目录、关 SELinux。
    // 这类操作一次就够把手机变砖，所以**不做目标判断，命中即拦**。

    /**
     * 是否是"能搞坏设备"的命令。
     *
     * 判定刻意保守（宁可少拦一类，也不要误伤常用命令）：
     * 只收**明确指向分区/系统目录/内核安全开关**的写法，
     * 不做"包含 rm 就危险"这种宽泛匹配 —— 那样连 `rm -f /data/local/tmp/x` 都会中招。
     */
    fun isDangerousCommand(command: String): Boolean {
        val lowered = command.lowercase().replace(WHITESPACE, " ")

        /*
         * 1) 写块设备。
         *
         * 关键区分：**写**才危险，**读**是大量正常命令的日常（`ls /dev/block/by-name`、
         * `cat /proc/partitions`）。所以要求出现明确的写形态：
         * `of=/dev/block/…`、`> /dev/block/…`、`>> /dev/block/…`。
         */
        if (WRITE_BLOCK_DEVICE_MARKERS.any { lowered.contains(it) }) return true

        // 2) 格式化 / 建文件系统：只有作用在块设备上才算（对镜像文件 mkfs 是常见操作）
        if (lowered.contains(MENTIONS_BLOCK_DEVICE) && FORMAT_VERBS.any { lowered.contains(it) }) return true

        // 3) 把系统分区重新挂成可写（之后就可能被任意改写）
        if (lowered.contains("mount ") && lowered.contains("remount") &&
            (lowered.contains(" rw") || lowered.contains(",rw")) &&
            SYSTEM_PARTITIONS.any { it in lowered }
        ) return true

        // 4) 删系统目录
        if (lowered.contains("rm ") && SYSTEM_PARTITIONS.any { it in lowered }) return true

        // 5) 关掉 SELinux（一关整个设备的强制访问控制就失效）
        if (lowered.contains("setenforce 0") || lowered.contains("setenforce permissive")) {
            return true
        }

        return false
    }

    private const val MENTIONS_BLOCK_DEVICE = "/dev/block/"

    /**
     * 写块设备的写法。
     *
     * 只认"目标"位置（`of=` / 重定向），不认裸的 `/dev/block/` ——
     * 否则 `ls /dev/block/by-name` 这种只读命令会被误拦。
     */
    private val WRITE_BLOCK_DEVICE_MARKERS = listOf(
        "of=/dev/block/",
        "of= /dev/block/",
        ">/dev/block/",
        "> /dev/block/",
    )

    /** 系统分区 / 刷机相关目录。注意都带前导 `/`，匹配时直接用。 */
    private val SYSTEM_PARTITIONS = listOf(
        "/system", "/system_root", "/vendor", "/product", "/system_ext",
        "/boot", "/init_boot", "/dtbo", "/vbmeta", "/persist", "/efs",
        "/modem", "/metadata", "/data/adb",
    )

    private val FORMAT_VERBS = listOf("mkfs", "mke2fs", "e2fsck -y")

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
