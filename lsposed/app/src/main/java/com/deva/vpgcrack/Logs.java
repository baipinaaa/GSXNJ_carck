package com.deva.vpgcrack;

import android.util.Log;

import java.lang.reflect.Method;

/**
 * 统一日志出口。
 * <p>模块跑在目标进程内，日志走 {@code Log.i} 会混在宿主的海量日志里；
 * 这里同时把 {@link XposedInterface#log} 的出口接进来，方便在 LSPosed 管理器里直接看。
 * <p>不直接依赖 libxposed 的类型，用反射接一下，避免日志类被 API 版本绑死。
 */
public final class Logs {

    public static final String TAG = "VpgCrack";

    private static Object sXposed;
    private static Method sXposedLog;
    private static boolean sVerbose = true;

    private Logs() {
    }

    /** 由模块入口注入框架接口。 */
    public static void attach(Object xposedInterface) {
        sXposed = xposedInterface;
        if (xposedInterface != null) {
            try {
                sXposedLog = xposedInterface.getClass()
                        .getMethod("log", int.class, String.class, String.class);
                sXposedLog.setAccessible(true);
            } catch (Throwable ignored) {
                sXposedLog = null;
            }
        }
    }

    public static void setVerbose(boolean v) {
        sVerbose = v;
    }

    public static void i(String msg) {
        write(android.util.Log.INFO, msg, null);
    }

    public static void w(String msg) {
        write(android.util.Log.WARN, msg, null);
    }

    public static void e(String msg, Throwable t) {
        write(android.util.Log.ERROR, msg, t);
    }

    private static void write(int priority, String msg, Throwable t) {
        if (!sVerbose && priority < android.util.Log.WARN) return;
        try {
            if (t == null) {
                Log.println(priority, TAG, msg);
            } else {
                Log.println(priority, TAG, msg + "\n" + Log.getStackTraceString(t));
            }
        } catch (Throwable ignored) {
        }
        if (sXposedLog != null && sXposed != null) {
            try {
                sXposedLog.invoke(sXposed, priority, TAG, t == null ? msg : msg + " | " + t);
            } catch (Throwable ignored) {
            }
        }
        // 第三条出口：落到宿主私有目录。logcat 会被系统环形缓冲冲掉，
        // 用户导出的 titan.log 又是加密的，所以自己留一份明文最稳。
        LogFile.write(levelOf(priority), msg, t);
    }

    private static String levelOf(int priority) {
        switch (priority) {
            case android.util.Log.VERBOSE:
                return "V";
            case android.util.Log.DEBUG:
                return "D";
            case android.util.Log.INFO:
                return "I";
            case android.util.Log.WARN:
                return "W";
            case android.util.Log.ERROR:
                return "E";
            default:
                return "?";
        }
    }
}
