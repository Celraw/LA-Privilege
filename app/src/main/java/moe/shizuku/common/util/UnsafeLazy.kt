package moe.shizuku.common.util

/**
 * `rikka.core.ktx.unsafeLazy` 的本地替代。
 *
 * 原来为了这一个扩展函数引入了 `dev.rikka.rikkax.core:core-ktx`，而它会把
 * `androidx.fragment` 整条依赖链（fragment / activity / loader / savedstate）
 * 拖进 APK —— 为了一个 `lazy(NONE)` 不值得。
 *
 * 语义与原来一致：非线程安全的懒初始化。
 */
fun <T> unsafeLazy(initializer: () -> T): Lazy<T> =
    lazy(LazyThreadSafetyMode.NONE, initializer)
