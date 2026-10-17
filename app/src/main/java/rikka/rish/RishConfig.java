package rikka.rish;

import android.annotation.SuppressLint;
import android.os.IBinder;
import android.util.Log;

public class RishConfig {

    private static final String TAG = "RISHConfig";

    static final int TRANSACTION_createHost = 0;
    static final int TRANSACTION_setWindowSize = 1;
    static final int TRANSACTION_getExitCode = 2;

    private static IBinder binder;
    private static String interfaceToken;
    private static int transactionCodeStart;
    private static String libraryPath;

    static IBinder getBinder() {
        return binder;
    }

    static String getInterfaceToken() {
        return interfaceToken;
    }

    static int getTransactionCode(int code) {
        return transactionCodeStart + code;
    }

    public static void setLibraryPath(String path) {
        libraryPath = path;
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private static void loadLibrary() {
        /*
         * 优先用系统属性里的库目录。
         *
         * 上游只认 setLibraryPath()，而那个值由 ShizukuShellLoader 从"我们递给它的 APK 路径"
         * 推导（走隐藏 API 反射取 ABI）。推导一旦失败，libraryPath 就是 null，
         * 这里会退化成 System.loadLibrary("rish") —— 报错是
         *   UnsatisfiedLinkError: dlopen failed: library "librish.so" not found
         * 注意它**不带路径**，这就是区分"推导失败"和"路径写错"的关键线索。
         * 终端用户看到的更惨：只有一行 "Aborted"。
         *
         * 所以我们支持由脚本显式指定（-Dshizuku.library.path=<APK目录>/lib/<abi>），
         * 不依赖反射能不能成功 —— 这是把不可控变成可控。
         */
        String path = libraryPath;
        if (path == null) {
            path = System.getProperty("shizuku.library.path");
        }
        if (path == null) {
            System.loadLibrary("rish");
        } else {
            System.load(path + "/librish.so");
        }
    }

    public static void init(String interfaceToken, int transactionCodeStart) {
        Log.d(TAG, "init (server) " + interfaceToken + " " + transactionCodeStart);
        RishConfig.interfaceToken = interfaceToken;
        RishConfig.transactionCodeStart = transactionCodeStart;
        loadLibrary();
    }

    public static void init(IBinder binder, String interfaceToken, int transactionCodeStart) {
        Log.d(TAG, "init (client) " + binder + " " + interfaceToken + " " + transactionCodeStart);
        RishConfig.binder = binder;
        RishConfig.interfaceToken = interfaceToken;
        RishConfig.transactionCodeStart = transactionCodeStart;
        loadLibrary();
    }
}
