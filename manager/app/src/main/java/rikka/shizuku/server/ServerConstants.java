package rikka.shizuku.server;

public class ServerConstants {

    public static final int MANAGER_APP_NOT_FOUND = 50;

    public static final String PERMISSION = "moe.shizuku.manager.permission.API_V23";
    public static final String MANAGER_APPLICATION_ID = "com.latools.privilege";
    public static final String REQUEST_PERMISSION_ACTION = MANAGER_APPLICATION_ID + ".intent.action.REQUEST_PERMISSION";

    /**
     * 工具箱的包名 —— 必须与 {@link #MANAGER_APPLICATION_ID} 一起受保护。
     *
     * 为什么写死在这里而不是让工具箱自己注册：
     * 受保护名单如果可以被写入，就等于把闸门交给调用方 —— 攻击者只要先把自己
     * 从名单里去掉，拦截就失效了。写死意味着**换工具箱包名要重新编译模块**，
     * 这个代价是我们有意接受的。
     *
     * ⚠️ 与服务端运行环境匹配：这个常量要在 `app_process` 起的 shell 进程里
     * 直接可用，所以只能放编译期常量，不能走 Context / PackageManager 查询。
     */
    public static final String TOOLBOX_APPLICATION_ID = "com.latools.app";

    /**
     * 拦截发生时的广播 action（服务端 → 模块应用进程）。
     *
     * 带上包名做前缀，避免与其它应用的 action 撞名 —— 这个广播会被模块内的
     * Receiver 接收，**不要**导出给第三方。
     */
    public static final String ACTION_BLOCKED =
            MANAGER_APPLICATION_ID + ".intent.action.PRIVILEGE_BLOCKED";

    /** 广播附加信息：被针对的受保护包名。 */
    public static final String EXTRA_BLOCKED_TARGET = "target";

    /** 广播附加信息：被拦截的完整命令行。 */
    public static final String EXTRA_BLOCKED_COMMAND = "command";

    /** 广播附加信息：调用方 uid（-1 表示取不到）。 */
    public static final String EXTRA_BLOCKED_UID = "uid";

    /** 广播附加信息：调用方包名（可能为空，见 CommandGuard 的归因说明）。 */
    public static final String EXTRA_BLOCKED_CALLER = "caller";

    /**
     * 模块的一个导出 ContentProvider authority 后缀（{@code DhizukuServerProvider}
     * 声明了三个别名，这是其中之一）。
     *
     * 用途：服务端进程（uid 2000）**没有 Context**，广播发不出去、Activity 也起不来，
     * 而"已阻止此威胁"浮层必须由应用进程来弹。走 provider 的 {@code call()} 有两个好处：
     *   · 模块进程没启动时，系统会为这次调用**冷启动**它 —— 这正是要的"唤起"；
     *   · 这是本仓库已经验证过的通道（{@code ShizukuService.sendBinderToUserApp}
     *     就是用同一套 API 把 binder 推给客户端的）。
     */
    public static final String PROVIDER_AUTHORITY_SUFFIX = ".server.provider";

    /** ContentProvider 方法名：服务端把一次拦截事件投递给模块应用进程。 */
    public static final String METHOD_BLOCKED_EVENT = "blockedEvent";

    public static final int BINDER_TRANSACTION_getApplications = 10001;
}
