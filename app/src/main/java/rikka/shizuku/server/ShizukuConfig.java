package rikka.shizuku.server;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 服务端授权配置（持久化到 `/data/user_de/0/com.android.shell/shizuku.json`）。
 *
 * ## 为什么不用 Gson
 *
 * 这里的数据结构只有 "一个 int + 一个对象数组"，而 Gson 会给 APK 贡献上百 KB
 * 的 dex。改用 Android 平台自带的 `org.json`（零依赖）后体积更小，
 * 且 **JSON 字段名与之前完全一致**（version / uid / flags / packages），
 * 旧版本写下的配置文件仍然能被正确读出。
 */
public class ShizukuConfig {

    public static final int LATEST_VERSION = 2;

    /** JSON 字段名集中在这里，避免读写两端写歪。 */
    private static final String KEY_VERSION = "version";
    private static final String KEY_PACKAGES = "packages";
    private static final String KEY_UID = "uid";
    private static final String KEY_FLAGS = "flags";

    public int version = LATEST_VERSION;

    public List<PackageEntry> packages = new ArrayList<>();

    public static class PackageEntry extends ConfigPackageEntry {

        public final int uid;

        public int flags;

        public List<String> packages;

        public PackageEntry(int uid, int flags) {
            this.uid = uid;
            this.flags = flags;
            this.packages = new ArrayList<>();
        }

        @Override
        public boolean isAllowed() {
            return (flags & ConfigManager.FLAG_ALLOWED) != 0;
        }

        @Override
        public boolean isDenied() {
            return (flags & ConfigManager.FLAG_DENIED) != 0;
        }
    }

    public ShizukuConfig() {
    }

    public ShizukuConfig(@NonNull List<PackageEntry> packages) {
        this.version = LATEST_VERSION;
        this.packages = packages;
    }

    /** 序列化。字段名必须保持稳定 —— 它是落盘格式。 */
    public JSONObject toJson() throws JSONException {
        JSONObject root = new JSONObject();
        root.put(KEY_VERSION, version);
        JSONArray entries = new JSONArray();
        for (PackageEntry entry : packages) {
            JSONObject item = new JSONObject();
            item.put(KEY_UID, entry.uid);
            item.put(KEY_FLAGS, entry.flags);
            JSONArray names = new JSONArray();
            if (entry.packages != null) {
                for (String name : entry.packages) {
                    names.put(name);
                }
            }
            item.put(KEY_PACKAGES, names);
            entries.put(item);
        }
        root.put(KEY_PACKAGES, entries);
        return root;
    }

    /**
     * 反序列化。对残缺/老格式尽量宽容（缺字段用默认值），
     * 因为配置文件可能是旧版本写的、也可能被外部改坏 ——
     * 那种情况下"丢一两条授权"远好过"整个服务端起不来"。
     */
    public static ShizukuConfig fromJson(JSONObject root) {
        ShizukuConfig config = new ShizukuConfig();
        config.version = root.optInt(KEY_VERSION, LATEST_VERSION);
        config.packages = new ArrayList<>();

        JSONArray entries = root.optJSONArray(KEY_PACKAGES);
        if (entries == null) {
            return config;
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject item = entries.optJSONObject(i);
            if (item == null) {
                continue;
            }
            PackageEntry entry = new PackageEntry(
                    item.optInt(KEY_UID, -1), item.optInt(KEY_FLAGS, 0));
            JSONArray names = item.optJSONArray(KEY_PACKAGES);
            if (names != null) {
                for (int j = 0; j < names.length(); j++) {
                    String name = names.optString(j, null);
                    if (name != null && !name.isEmpty()) {
                        entry.packages.add(name);
                    }
                }
            }
            config.packages.add(entry);
        }
        return config;
    }
}
