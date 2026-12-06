package com.deva.vpgcrack;

import android.content.Context;
import android.os.Process;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 把日志落到目标 App 的私有目录。
 *
 * <p>为什么不用 {@code /sdcard}：Android 11 起分区存储，模块跑在宿主进程里，
 * 拿不到 {@code MANAGE_EXTERNAL_STORAGE}，写外部存储会被 SELinux 直接拒。
 * 而 {@code getExternalFilesDir()} / {@code getFilesDir()} 是宿主自己的目录，
 * 权限天然具备，用 adb 也能读（`adb shell run-as` 或直接 `adb pull`）。
 *
 * <p>落点优先级：
 * <ol>
 *   <li>{@code getExternalFilesDir(null)/vpgcrack/} —— 无需 root，文件管理器可见</li>
 *   <li>{@code getFilesDir()/vpgcrack/} —— 兜底</li>
 *   <li>{@code /data/local/tmp/} —— 最后兜底，仅调试用</li>
 * </ol>
 *
 * <p>多进程安全：目标 App 有主进程和 N 个 {@code :instanceN} 进程，
 * 每个进程各写各的文件（文件名带进程名），不做跨进程加锁——
 * 锁在 Binder 另一侧被持有时会把整个下载线程拖死，代价远大于收益。
 */
public final class LogFile {

    /** 子目录名，方便 adb 一把捞走。 */
    public static final String DIR_NAME = "vpgcrack";

    /** 单文件上限，超过就截断重来，避免日志把用户存储写满。 */
    private static final long MAX_BYTES = 2L * 1024 * 1024;

    private static final Object LOCK = new Object();
    private static final SimpleDateFormat TS =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    private static File sDir;
    private static File sFile;
    private static Context sCtx;
    private static boolean sReady;
    private static boolean sTried;

    private LogFile() {
    }

    /** 由 MyApp.attachBaseContext 的 Hook 调一次，拿到宿主 Context。 */
    public static void init(Context ctx) {
        if (ctx == null) return;
        synchronized (LOCK) {
            sCtx = ctx;
            if (sReady) return;
            sTried = true;
            File dir = null;
            try {
                File ext = ctx.getExternalFilesDir(null);
                if (ext != null) dir = new File(ext, DIR_NAME);
                if (dir == null || !ensureDir(dir)) {
                    dir = new File(ctx.getFilesDir(), DIR_NAME);
                    if (!ensureDir(dir)) dir = null;
                }
            } catch (Throwable ignored) {
                dir = null;
            }
            if (dir == null) {
                // 最后兜底：/data/local/tmp，adb 直接可读，但普通用户看不到。
                File fallback = new File("/data/local/tmp/" + DIR_NAME);
                if (ensureDir(fallback)) dir = fallback;
            }
            sDir = dir;
            if (dir != null) {
                sFile = new File(dir, "vpgcrack-" + safeProcName() + ".log");
                sReady = true;
                write("INFO", "===== LogFile 就绪 " + sFile.getAbsolutePath()
                        + " (pid=" + Process.myPid() + ") =====", null);
            }
        }
    }

    /** 目录可能还没建好（Hook 早于 attachBaseContext 时），这里返回 null 即可。 */
    public static File dir() {
        synchronized (LOCK) {
            return sDir;
        }
    }

    /** 宿主的 Context，供需要读文件系统的 Hook 使用。 */
    public static Context context() {
        synchronized (LOCK) {
            return sCtx;
        }
    }

    public static File currentFile() {
        synchronized (LOCK) {
            return sFile;
        }
    }

    /** 由 Logs 调用；没初始化时静默丢弃，绝不影响宿主。 */
    static void write(String level, String msg, Throwable t) {
        if (msg == null) return;
        synchronized (LOCK) {
            if (!sReady || sFile == null) return;
            StringBuilder sb = new StringBuilder(160);
            sb.append(TS.format(new Date()))
                    .append(' ').append(level)
                    .append(' ').append(Thread.currentThread().getName())
                    .append(" | ").append(msg);
            if (t != null) {
                sb.append('\n').append(android.util.Log.getStackTraceString(t));
            }
            sb.append('\n');
            FileWriter w = null;
            try {
                if (sFile.length() > MAX_BYTES) {
                    // 超限就轮转一份 .old，只保留一代。
                    File old = new File(sFile.getAbsolutePath() + ".old");
                    if (old.exists()) old.delete();
                    sFile.renameTo(old);
                }
                w = new FileWriter(sFile, true);
                w.write(sb.toString());
            } catch (Throwable ignored) {
            } finally {
                if (w != null) {
                    try {
                        w.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    /**
     * 把一段任意文本整体追加进去，用于 dump 出来的对象快照。
     * 与 {@link #write} 共用文件，但不过时间戳前缀，方便按块阅读。
     */
    public static void appendBlock(String title, String body) {
        if (body == null) return;
        write("DUMP", title + "\n" + body, null);
    }

    private static boolean ensureDir(File dir) {
        try {
            if (!dir.exists() && !dir.mkdirs()) return false;
            return dir.isDirectory() && dir.canWrite();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 进程名里的冒号在部分文件系统上是非法字符，换成下划线。 */
    private static String safeProcName() {
        String name = procName();
        if (name == null || name.isEmpty()) name = "pid" + Process.myPid();
        return name.replace(':', '_').replace('/', '_');
    }

    private static String procName() {
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/cmdline"));
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = r.read()) > 0) sb.append((char) c);
            return sb.toString().trim();
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
