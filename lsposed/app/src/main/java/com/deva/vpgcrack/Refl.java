package com.deva.vpgcrack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 反射工具。全部走"找到就缓存，找不到就返回 null"的保守策略：
 * LSPosed 模块跑在目标进程里，任何一次反射失败都不允许把目标 App 带崩。
 */
public final class Refl {

    private Refl() {
    }

    /** 按名取类，用给定 ClassLoader；失败返回 null。 */
    public static Class<?> cls(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取本类或父类的字段（含 private）。 */
    public static Field field(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 取本类或父类的方法（含 private），按简单名匹配，不校验参数。 */
    public static Method method(Class<?> c, String name, Class<?>... params) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 按简单名找任意重载（用于参数类型不确定时）。 */
    public static Method methodAny(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (m.getName().equals(name)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    public static boolean getBool(Field f, Object target, boolean fallback) {
        if (f == null || target == null) return fallback;
        try {
            return f.getBoolean(target);
        } catch (Throwable t) {
            return fallback;
        }
    }

    public static int getInt(Field f, Object target, int fallback) {
        if (f == null || target == null) return fallback;
        try {
            return f.getInt(target);
        } catch (Throwable t) {
            return fallback;
        }
    }

    public static long getLong(Field f, Object target, long fallback) {
        if (f == null || target == null) return fallback;
        try {
            return f.getLong(target);
        } catch (Throwable t) {
            return fallback;
        }
    }

    public static Object getObj(Field f, Object target) {
        if (f == null || target == null) return null;
        try {
            return f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void setBool(Field f, Object target, boolean v) {
        if (f == null || target == null) return;
        try {
            f.setBoolean(target, v);
        } catch (Throwable ignored) {
        }
    }

    public static void setInt(Field f, Object target, int v) {
        if (f == null || target == null) return;
        try {
            f.setInt(target, v);
        } catch (Throwable ignored) {
        }
    }

    public static void setLong(Field f, Object target, long v) {
        if (f == null || target == null) return;
        try {
            f.setLong(target, v);
        } catch (Throwable ignored) {
        }
    }

    public static void setObj(Field f, Object target, Object v) {
        if (f == null || target == null) return;
        try {
            f.set(target, v);
        } catch (Throwable ignored) {
        }
    }

    /** 调静态单例 getInstance()，失败返回 null。 */
    public static Object instance(Class<?> c, String getter) {
        if (c == null) return null;
        try {
            Method m = method(c, getter);
            if (m == null) return null;
            return m.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }
}
