package com.N.toolkit.xposed

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.UserManager
import de.robv.android.xposed.XposedBridge
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 只读配置快照，供 Hook 进程（如 system_server）零文件依赖读取主进程配置。
 */
class XposedConfigSnapshot(
    private val values: Map<String, String>,
    val iceboxPackages: Set<String> = emptySet()
) {
    fun isHookEnabled(hookId: String, defaultEnabled: Boolean = true): Boolean =
        getBoolean("hook.$hookId.enabled", defaultEnabled)

    fun getBoolean(key: String, defaultValue: Boolean): Boolean {
        val raw = values[key]?.trim()?.lowercase() ?: return defaultValue
        return when (raw) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> defaultValue
        }
    }

    fun getLong(key: String, defaultValue: Long, min: Long = Long.MIN_VALUE, max: Long = Long.MAX_VALUE): Long {
        val parsed = values[key]?.trim()?.toLongOrNull() ?: return defaultValue
        return parsed.coerceIn(min, max)
    }
}

/**
 * Hook 进程侧事件驱动配置缓存：
 * - 热路径（如 ActivityStarter.execute）仅通过 getCachedSnapshot() 读取 @Volatile 内存快照，零锁、零 IPC；
 * - 首次初始化与配置变更拉取全部运行在独立 workerHandler，严禁在系统全局锁内同步调用 ContentResolver.call()；
 * - 零后台轮询：解锁后拉取一次，后续仅由 App 侧 notifyChange() 驱动 ContentObserver 异步刷新。
 */
object XposedConfigReader {
    private val PROVIDER_URI: Uri = XposedConfigProvider.CONTENT_URI
    private const val LOG_PREFIX = "RootToolkit-Config:"
    private const val OBSERVER_DEBOUNCE_MS = 150L
    private val INIT_RETRY_DELAYS_MS = longArrayOf(3_000L, 10_000L, 30_000L)

    private const val STATE_UNINITIALIZED = 0
    private const val STATE_INIT_PENDING = 1
    private const val STATE_READY = 2

    private val initState = AtomicInteger(STATE_UNINITIALIZED)
    private val observerRegistered = AtomicBoolean(false)
    private val unlockReceiverRegistered = AtomicBoolean(false)

    @Volatile
    private var cachedSnapshot: XposedConfigSnapshot = XposedConfigSnapshot(emptyMap())

    @Volatile
    private var debouncedRefreshRunnable: Runnable? = null

    /** 纯内存只读快照：零锁、零 IPC，可供 system_server 任意热路径安全调用。 */
    fun getCachedSnapshot(): XposedConfigSnapshot = cachedSnapshot

    fun isInitialized(): Boolean = initState.get() == STATE_READY

    fun needsInitialization(): Boolean = initState.get() == STATE_UNINITIALIZED

    /**
     * 仅在未初始化时向 workerHandler 投递一次性异步初始化任务（原子去重，热路径零开销）。
     */
    fun ensureInitializedAsync(workerHandler: Handler) {
        if (!initState.compareAndSet(STATE_UNINITIALIZED, STATE_INIT_PENDING)) return
        try {
            if (!workerHandler.post { initOnWorker(workerHandler, attempt = 0) }) {
                initState.compareAndSet(STATE_INIT_PENDING, STATE_UNINITIALIZED)
            }
        } catch (_: Throwable) {
            initState.compareAndSet(STATE_INIT_PENDING, STATE_UNINITIALIZED)
        }
    }

    /** 仅允许在独立工作线程（非系统锁路径）主动拉取一次最新配置。 */
    fun refreshNowOnWorker(): Boolean {
        val ctx = XposedSystemContext.get() ?: return false
        if (!isUserUnlocked(ctx)) return false
        return refreshFromProvider(ctx).also { ok ->
            if (ok) initState.set(STATE_READY)
        }
    }

    private fun initOnWorker(workerHandler: Handler, attempt: Int) {
        try {
            val ctx = XposedSystemContext.get()
            if (ctx == null) {
                // system_server 极早期尚未就绪，允许后续再次触发初始化
                initState.compareAndSet(STATE_INIT_PENDING, STATE_UNINITIALIZED)
                return
            }

            if (!isUserUnlocked(ctx)) {
                // Direct Boot 锁屏前凭据加密存储不可用，等待系统解锁广播后一次性拉取
                registerUnlockReceiverOnce(ctx, workerHandler)
                return
            }

            // 先注册 ContentObserver，再拉取初始配置，避免初始化窗口内漏掉 App 写入
            registerObserverOnce(ctx, workerHandler)

            if (refreshFromProvider(ctx)) {
                initState.set(STATE_READY)
                return
            }

            if (attempt < INIT_RETRY_DELAYS_MS.size) {
                val delayMs = INIT_RETRY_DELAYS_MS[attempt]
                if (!workerHandler.postDelayed({ initOnWorker(workerHandler, attempt + 1) }, delayMs)) {
                    initState.set(STATE_READY)
                }
            } else {
                // 有限退避耗尽后停止重试（零后台轮询），后续 App 修改仍会通过 ContentObserver 触发刷新
                initState.set(STATE_READY)
            }
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 异步初始化异常 -> ${t.message}")
            initState.compareAndSet(STATE_INIT_PENDING, STATE_UNINITIALIZED)
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerUnlockReceiverOnce(ctx: Context, workerHandler: Handler) {
        if (!unlockReceiverRegistered.compareAndSet(false, true)) return
        val handled = AtomicBoolean(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_USER_UNLOCKED) return
                if (!handled.compareAndSet(false, true)) return
                unregisterQuietly(ctx, this)
                unlockReceiverRegistered.set(false)
                initOnWorker(workerHandler, attempt = 0)
            }
        }

        val token = Binder.clearCallingIdentity()
        try {
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(receiver, filter, null, workerHandler, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(receiver, filter, null, workerHandler)
            }
        } catch (t: Throwable) {
            unlockReceiverRegistered.set(false)
            initState.compareAndSet(STATE_INIT_PENDING, STATE_UNINITIALIZED)
            XposedBridge.log("$LOG_PREFIX 注册解锁监听失败 -> ${t.message}")
            return
        } finally {
            Binder.restoreCallingIdentity(token)
        }

        // 防 TOCTOU：若注册瞬间已完成解锁，立即退订并继续初始化
        if (isUserUnlocked(ctx) && handled.compareAndSet(false, true)) {
            unregisterQuietly(ctx, receiver)
            unlockReceiverRegistered.set(false)
            initOnWorker(workerHandler, attempt = 0)
        }
    }

    private fun unregisterQuietly(ctx: Context, receiver: BroadcastReceiver) {
        val token = Binder.clearCallingIdentity()
        try {
            ctx.unregisterReceiver(receiver)
        } catch (_: Throwable) {
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun registerObserverOnce(ctx: Context, workerHandler: Handler) {
        if (!observerRegistered.compareAndSet(false, true)) return
        val token = Binder.clearCallingIdentity()
        try {
            val observer = object : ContentObserver(workerHandler) {
                override fun onChange(selfChange: Boolean) {
                    scheduleDebouncedRefresh(workerHandler)
                }

                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    scheduleDebouncedRefresh(workerHandler)
                }
            }
            ctx.contentResolver.registerContentObserver(PROVIDER_URI, true, observer)
        } catch (t: Throwable) {
            observerRegistered.set(false)
            XposedBridge.log("$LOG_PREFIX 注册配置观察者失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun scheduleDebouncedRefresh(workerHandler: Handler) {
        try {
            val task = debouncedRefreshRunnable ?: Runnable {
                try {
                    refreshNowOnWorker()
                } catch (t: Throwable) {
                    XposedBridge.log("$LOG_PREFIX 观察者刷新异常 -> ${t.message}")
                }
            }.also { debouncedRefreshRunnable = it }
            workerHandler.removeCallbacks(task)
            workerHandler.postDelayed(task, OBSERVER_DEBOUNCE_MS)
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 调度异步刷新失败 -> ${t.message}")
        }
    }

    private fun isUserUnlocked(ctx: Context): Boolean {
        val token = Binder.clearCallingIdentity()
        return try {
            val um = ctx.getSystemService(Context.USER_SERVICE) as? UserManager
            um?.isUserUnlocked ?: true
        } catch (_: Throwable) {
            true
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun refreshFromProvider(ctx: Context): Boolean {
        val token = Binder.clearCallingIdentity()
        return try {
            val res = ctx.contentResolver?.call(
                PROVIDER_URI,
                XposedConfigProvider.METHOD_GET_CONFIG,
                null,
                null
            ) ?: return false
            val map = LinkedHashMap<String, String>()
            val entries = res.getBundle(XposedConfigProvider.EXTRA_ENTRIES)
            if (entries != null) {
                for (key in entries.keySet()) {
                    entries.getString(key)?.let { map[key] = it }
                }
            }
            val pkgs = res.getStringArrayList(XposedConfigProvider.EXTRA_ICEBOX_PACKAGES)
                ?.filter { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()
            cachedSnapshot = XposedConfigSnapshot(map, pkgs)
            true
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 异步读取配置失败 -> ${t.message}")
            false
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }
}
