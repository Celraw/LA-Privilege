package moe.shizuku.manager.shell;

import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;

import rikka.rish.Rish;
import rikka.rish.RishConfig;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuApiConstants;

/**
 * rish 的**客户端侧**入口 —— 由 `rikka.shizuku.shell.ShizukuShellLoader` 在终端进程里
 * 按类名从本 APK 加载并调用（`Shell.main`），与上游 Shizuku 完全一致。
 *
 * 别被"客户端"骗了：真正的命令是在**服务端**（uid 2000）由
 * `rikka.rish.RishService` 执行的，这里只是把终端的 PTY fd 接过去。
 * 所以 Termux 跑在什么 uid 上都不影响它能拿到 shell 身份。
 *
 * ⚠️ 这个类**必须保持类名与包名不变**，且在 release（R8）构建里不被裁剪/改名：
 * 它是被终端进程的 `BaseDexClassLoader` 按字符串加载的，改了就只剩
 * "Class not found"，而报错点在终端里、不在本应用里，极难排查。
 * 见 proguard-rules.pro 的 keep 规则。
 */
public class Shell extends Rish {

    @Override
    public void requestPermission(Runnable onGrantedRunnable) {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            onGrantedRunnable.run();
        } else if (Shizuku.shouldShowRequestPermissionRationale()) {
            System.err.println("Permission denied");
            System.err.flush();
            System.exit(1);
        } else {
            Shizuku.addRequestPermissionResultListener(new Shizuku.OnRequestPermissionResultListener() {
                @Override
                public void onRequestPermissionResult(int requestCode, int grantResult) {
                    Shizuku.removeRequestPermissionResultListener(this);

                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        onGrantedRunnable.run();
                    } else {
                        System.err.println("Permission denied");
                        System.err.flush();
                        System.exit(1);
                    }
                }
            });
            Shizuku.requestPermission(0);
        }
    }

    public static void main(String[] args, String packageName, IBinder binder, Handler handler) {
        RishConfig.init(binder, ShizukuApiConstants.BINDER_DESCRIPTOR, 30000);
        Shizuku.onBinderReceived(binder, packageName);
        Shizuku.addBinderReceivedListenerSticky(() -> {
            int version = Shizuku.getVersion();
            if (version < 12) {
                System.err.println("Rish requires server 12 (running " + version + ")");
                System.err.flush();
                System.exit(1);
            }
            new Shell().start(args);
        });
    }
}
