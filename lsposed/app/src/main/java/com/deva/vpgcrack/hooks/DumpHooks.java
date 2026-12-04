package com.deva.vpgcrack.hooks;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.deva.vpgcrack.LogFile;
import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;

import io.github.libxposed.api.XposedInterface;

/**
 * ROM 下载链路的取证埋点 + 状态快照。
 *
 * <p>为什么需要这一层：宿主自己导出的 {@code titan.log} 是**加密的**
 * （文件头 {@code 0b bf ...}，非文本，直接读是乱码），而 logcat 只有环形缓冲，
 * 用户复现完再抓就已经被冲掉了。所以模块自己在关键节点写明文日志到
 * 宿主私有目录，出问题只要 {@code adb pull} 一个文件。
 *
 * <p>埋点只"读"不"改"：所有 Hook 最终都原样 {@code proceed()} 并返回宿主的结果，
 * 唯一的副作用是往自己的日志文件里追加一行。这样即使某个方法签名猜错，
 * 也只是少一条日志，不会改变宿主行为。
 *
 * <p>关键取证点（对应 {@code RomDownloadService$DownloadRomWorker} 的状态机）：
 * <ul>
 *   <li>{@code startDownload} —— 入口，记录 romVersion/is64bit/crc32/uncompressedSize</li>
 *   <li>{@code downloadViaOkHttp} —— 出网请求；401/403 就是在这里现形的</li>
 *   <li>{@code downloadViaDownloadManager} —— 回落路径，它卡住时进度恒为 0</li>
 *   <li>{@code verifyDownloadedFile} —— 本地校验；手工投放 ROM 时靠它放行</li>
 *   <li>{@code extractRomAsset} —— 解压；crc32 对不上会在这里失败</li>
 * </ul>
 */
public final class DumpHooks {

    private DumpHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        installContext(xp, cl);
        installRomChain(xp, cl);
    }

    // ---------------- Context ----------------

    /**
     * 抓宿主的 Context，把日志文件建起来。
     * <p>{@code MyApp.attachBaseContext} 是 Application 生命周期里最早能拿到
     * Context 的位置，比任何一次判权都早，所以在这里初始化 LogFile。
     */
    private static void installContext(XposedInterface xp, ClassLoader cl) {
        Class<?> c = Refl.cls(cl, Target.C_MY_APP);
        if (c == null) {
            Logs.w("DumpHooks: 缺 MyApp，日志落盘降级为仅 logcat");
            return;
        }
        Method m = Refl.method(c, Target.M_APP_ATTACH_BASE_CONTEXT, Context.class);
        if (m == null) {
            Logs.w("DumpHooks: 缺 MyApp.attachBaseContext(Context)");
            return;
        }
        try {
            xp.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("logfile_init")
                    .intercept(chain -> {
                        Object ctx = chain.getArg(0);
                        if (ctx instanceof Context) LogFile.init((Context) ctx);
                        return chain.proceed();
                    });
            Logs.i("DumpHooks: 日志落盘已挂到 MyApp.attachBaseContext");
        } catch (Throwable t) {
            Logs.e("DumpHooks: hook attachBaseContext 失败", t);
        }
    }

    // ---------------- ROM 下载链 ----------------

    private static void installRomChain(XposedInterface xp, ClassLoader cl) {
        Class<?> cWorker = Refl.cls(cl, Target.C_ROM_WORKER);
        Class<?> cService = Refl.cls(cl, Target.C_ROM_SERVICE);
        Class<?> cHelper = Refl.cls(cl, Target.C_ROM_HELPER);

        // ---- Worker 侧：状态机内部 ----
        if (cWorker != null) {
            // 入口：记录本次要下的到底是哪一档
            hookByName(xp, cWorker, "startDownload", "rom_start", chain -> {
                Logs.i("ROM startDownload: " + snapshotWorker(chain.getThis()));
                return chain.proceed();
            });

            // 出网：401/403 在这里现形。前后各打一次，好区分"请求没发出去"和"被拒"
            hookByName(xp, cWorker, "downloadViaOkHttp", "rom_okhttp", chain -> {
                Object self = chain.getThis();
                Logs.i("ROM downloadViaOkHttp 进入: " + snapshotWorker(self));
                try {
                    return chain.proceed();
                } finally {
                    Logs.i("ROM downloadViaOkHttp 结束: " + snapshotWorker(self));
                }
            });

            // 回落：DownloadManager 卡住时进度恒 0，靠这条区分"没网"还是"被拒"
            hookByName(xp, cWorker, "downloadViaDownloadManager", "rom_dm", chain -> {
                Object self = chain.getThis();
                Logs.i("ROM downloadViaDownloadManager 进入: " + snapshotWorker(self));
                try {
                    return chain.proceed();
                } finally {
                    Logs.i("ROM downloadViaDownloadManager 结束: " + snapshotWorker(self));
                }
            });

            // 本地校验：手工投放 ROM 时，成败就看这一条
            hookByName(xp, cWorker, "verifyDownloadedFile", "rom_verify", chain -> {
                Object r = chain.proceed();
                Logs.i("ROM verifyDownloadedFile(" + chain.getArg(0) + ") -> " + r
                        + " | " + snapshotWorker(chain.getThis()));
                return r;
            });

            // 解压：crc32 不匹配会在这里失败，且会把文件删掉
            hookByName(xp, cWorker, "extractRomAsset", "rom_extract", chain -> {
                Object r = chain.proceed();
                Logs.i("ROM extractRomAsset -> " + r
                        + " | " + snapshotWorker(chain.getThis()));
                return r;
            });

            hookByName(xp, cWorker, "notifyDownloadCompleted", "rom_done", chain -> {
                Logs.i("ROM notifyDownloadCompleted: " + snapshotWorker(chain.getThis()));
                return chain.proceed();
            });
        } else {
            Logs.w("DumpHooks: 缺 DownloadRomWorker");
        }

        // ---- Service 侧：入口参数 ----
        // 真实签名 downloadRom(IIZJJLRomDownloadHelper$DownloadRomCallback;)Z —— 6 个参数。
        if (cService != null) {
            boolean hooked = false;
            for (Method m : cService.getDeclaredMethods()) {
                if (!"downloadRom".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 6) continue;
                try {
                    m.setAccessible(true);
                    xp.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .setId("rom_service_download")
                            .intercept(chain -> {
                                Logs.i("ROM Service.downloadRom(instanceId=" + chain.getArg(0)
                                        + ", romVersion=" + chain.getArg(1)
                                        + ", is64bit=" + chain.getArg(2)
                                        + ", crc32=" + chain.getArg(3)
                                        + ", uncompressedSize=" + chain.getArg(4)
                                        + ", callback=" + chain.getArg(5) + ")");
                                Object r = chain.proceed();
                                Logs.i("ROM Service.downloadRom -> " + r);
                                return r;
                            });
                    Logs.i("DumpHooks: 已挂 Service.downloadRom(6参)");
                    hooked = true;
                    break;
                } catch (Throwable t) {
                    Logs.e("DumpHooks: hook Service.downloadRom 失败", t);
                }
            }
            if (!hooked) Logs.w("DumpHooks: 未找到 Service.downloadRom(6参)");
        }

        // ---- Helper 侧：更新检查 ----
        if (cHelper != null) {
            boolean hooked = false;
            for (Method m : cHelper.getDeclaredMethods()) {
                if (!"checkRomUpdates".equals(m.getName())) continue;
                if (m.getParameterTypes().length < 4) continue;
                try {
                    m.setAccessible(true);
                    xp.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .setId("rom_helper_check")
                            .intercept(chain -> {
                                Logs.i("ROM Helper.checkRomUpdates 进入");
                                Object r = chain.proceed();
                                Logs.i("ROM Helper.checkRomUpdates 返回");
                                return r;
                            });
                    Logs.i("DumpHooks: 已挂 Helper.checkRomUpdates");
                    hooked = true;
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (!hooked) Logs.w("DumpHooks: 未找到 Helper.checkRomUpdates");
        }
        Logs.i("DumpHooks: ROM 链路埋点装载完成");
    }

    // ---------------- 工具 ----------------

    /**
     * 把 Worker 里跟"为什么失败"直接相关的字段拼成一行。
     * <p>字段名全部来自 smali 取证，取不到就写 {@code ?}，绝不抛。
     */
    static String snapshotWorker(Object self) {
        if (self == null) return "worker=null";
        Class<?> c = self.getClass();
        return "romVersion=" + field(self, c, "romVersion")
                + " is64bit=" + field(self, c, "is64bit")
                + " status=" + field(self, c, "mStatus")
                + " err=" + field(self, c, "mDownloadFailedError")
                + " errMsg=" + field(self, c, "mDownloadErrMsg")
                + " filename=" + field(self, c, "filename")
                + " filemd5=" + field(self, c, "filemd5")
                + " downloadUrl=" + field(self, c, "downloadUrl")
                + " downloaded=" + field(self, c, "mFinishedBytes")
                + "/" + field(self, c, "mTotalBytes")
                + " file=" + field(self, c, "downloadFilePath");
    }

    static String field(Object target, Class<?> c, String name) {
        if (target == null) return "?";
        Field f = Refl.field(c, name);
        if (f == null) return "?";
        try {
            Object v = f.get(target);
            return v == null ? "null" : String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 按方法名挂一个"透明"的 Hook：body 自己决定什么时候 {@code proceed()}，
     * 返回值也由 body 决定，外层不再重复调用 —— 否则宿主的方法会被执行两次
     * （下载会发两遍请求、解压会跑两遍）。
     */
    private static void hookByName(XposedInterface xp, Class<?> c, String name,
                                   String id, Body body) {
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name)) continue;
            try {
                m.setAccessible(true);
                xp.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId(id)
                        .intercept(chain -> {
                            try {
                                return body.run(new View(chain));
                            } catch (Throwable t) {
                                // 埋点自身出错时，退化成"什么也没发生"，把控制权还给宿主。
                                Logs.e(id + " 埋点异常，退化为直接 proceed", t);
                                return chain.proceed();
                            }
                        });
                Logs.i("DumpHooks: 已挂 " + c.getSimpleName() + "." + name);
                return;
            } catch (Throwable t) {
                Logs.e("DumpHooks: hook " + name + " 失败", t);
            }
        }
        Logs.w("DumpHooks: 未找到 " + c.getSimpleName() + "." + name);
    }

    private interface Body {
        Object run(View chain) throws Throwable;
    }

    /** 把 libxposed 的 Chain 收窄成用得到的三个操作，调用点就不必写泛型。 */
    private static final class View {
        private final io.github.libxposed.api.XposedInterface.Chain c;

        View(io.github.libxposed.api.XposedInterface.Chain c) {
            this.c = c;
        }

        Object getThis() {
            return c.getThisObject();
        }

        Object getArg(int i) {
            return c.getArg(i);
        }

        Object proceed() throws Throwable {
            return c.proceed();
        }
    }
}
