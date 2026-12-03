package com.deva.vpgcrack;

import java.lang.reflect.Method;

/**
 * 用 {@code MaterialBean$Material$Builder} 造 Material。
 *
 * <p>目标是**复用 App 自己的 Builder**而不是反射 new Material：
 * Builder.build() 内部是私有构造器 + 一堆 setter，绕过它容易漏字段，
 * 且不同版本字段增减时 Builder 仍然稳定。
 *
 * <p>Builder 的 setter 都是链式返回 {@code Builder}，所以每一步都要重新取返回值。
 */
public final class MaterialFactory {

    private MaterialFactory() {
    }

    /**
     * @param id     Material.id（1..7），0 表示"会员本体"（gold_member）
     * @param key    Material.key，如 gold_member / vulkan / magisk
     * @param name   显示名
     * @param type   Material.type，如 super_Features / super_root
     */
    public static Object build(ClassLoader cl, int id, String key, String name, String type) {
        Class<?> cBuilder = Refl.cls(cl, Target.C_MATERIAL + "$Builder");
        if (cBuilder == null) {
            Logs.w("MaterialFactory: 找不到 Builder");
            return null;
        }
        try {
            Object b = cBuilder.getDeclaredConstructor().newInstance();
            b = call(b, "id", int.class, id);
            b = call(b, "key", String.class, key);
            b = call(b, "name", String.class, name);
            b = call(b, "type", String.class, type);
            b = call(b, "enable", boolean.class, "super_root".equals(type));
            b = call(b, "errorCode", int.class, 0);
            b = call(b, "status", int.class, 0);
            b = call(b, "localDefaultEnable", boolean.class, true);
            // 注意：Builder.expired_time 的参数类型是 int，而字段是 long。
            // FOREVER_SECONDS 超出 int 范围，走 Builder 会溢出成负数，
            // 所以这里只给 0，真正的永久值交给 MaterialForge.forge() 用 long 直接写字段。
            b = call(b, "expired_time", int.class, 0);
            b = call(b, "get_time", int.class, nowSeconds());
            b = call(b, "iconResourcesId", int.class, 0);
            Method build = Refl.method(cBuilder, "build");
            if (build == null) return null;
            Object m = build.invoke(b);
            MaterialForge.forge(cl, m, true);
            return m;
        } catch (Throwable t) {
            Logs.e("MaterialFactory.build(" + key + ") 失败", t);
            return null;
        }
    }

    /**
     * Builder 的 setter 返回 Builder 自身。用"名字 + 参数类型"精确匹配，
     * 避免 {@code expired_time(int)} 与 {@code setExpired_time(long)} 之类的重载混淆。
     */
    private static Object call(Object builder, String name, Class<?> paramType, Object arg) {
        if (builder == null) return null;
        try {
            Method m = Refl.method(builder.getClass(), name, paramType);
            if (m == null) {
                // 某些版本 setter 参数类型是包装类，退化为按名+可赋值匹配
                for (Method cand : builder.getClass().getDeclaredMethods()) {
                    if (!cand.getName().equals(name)) continue;
                    Class<?>[] p = cand.getParameterTypes();
                    if (p.length == 1 && isAssignable(p[0], arg)) {
                        m = cand;
                        break;
                    }
                }
            }
            if (m == null) return builder;
            m.setAccessible(true);
            Object r = m.invoke(builder, arg);
            return r != null ? r : builder;
        } catch (Throwable t) {
            return builder;
        }
    }

    private static boolean isAssignable(Class<?> param, Object value) {
        if (value == null) return !param.isPrimitive();
        if (param.isPrimitive()) {
            if (param == boolean.class) return value instanceof Boolean;
            if (param == int.class) return value instanceof Integer || value instanceof Short;
            if (param == long.class) return value instanceof Long || value instanceof Integer;
            return false;
        }
        return param.isInstance(value);
    }

    private static int nowSeconds() {
        return (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() / 1000L);
    }
}
