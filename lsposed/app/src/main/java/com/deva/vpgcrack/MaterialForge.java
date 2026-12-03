package com.deva.vpgcrack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 权益材料（MaterialBean$Material）的"恒真"锻造器。
 *
 * <p>为什么是"锻造"而不是"改 getter"：
 * <ul>
 *   <li>直接 Hook {@code isEnable/getStatus/getErrorCode} 三个 getter 也能过判权，
 *       但 {@code MaterialBean$Material} 同时是 Gson 反序列化目标、跨进程 Parcel 载荷、
 *       以及 UI 列表的数据源。把 getter 全部改恒真会让 UI 与数据永久不一致，
 *       排查困难（logcat 里 {@code errorCode} 恒 0，失去诊断价值）。</li>
 *   <li>本方案改为在**对象被创建之后**、**被消费之前**，把字段本身写成期望值。
 *       下游所有读取（getter / 直接 iget / Gson 序列化 / Parcel）看到的是同一份一致数据。</li>
 * </ul>
 *
 * <p>约束（来自 static 取证）：
 * 字段全部 private，无 public setter 的只有 {@code localDefaultEnable}；
 * 其余都有 setter。这里统一走反射赋值，避免依赖 setter 是否存在。
 */
public final class MaterialForge {

    private MaterialForge() {
    }

    /** 一次性缓存的反射句柄。线程不安全但幂等，重复计算无害。 */
    private static volatile boolean sReady;
    private static Class<?> sMaterial;
    private static Field fEnable, fError, fStatus, fExpired, fExpiredText, fLocalDefault;

    private static void ensure(ClassLoader cl) {
        if (sReady) return;
        synchronized (MaterialForge.class) {
            if (sReady) return;
            Class<?> c = Refl.cls(cl, Target.C_MATERIAL);
            if (c == null) {
                Logs.w("MaterialForge: 找不到 " + Target.C_MATERIAL);
                return;
            }
            sMaterial = c;
            fEnable = Refl.field(c, Target.F_M_ENABLE);
            fError = Refl.field(c, Target.F_M_ERROR_CODE);
            fStatus = Refl.field(c, Target.F_M_STATUS);
            fExpired = Refl.field(c, Target.F_M_EXPIRED_TIME);
            fExpiredText = Refl.field(c, Target.F_M_EXPIRED_TEXT);
            fLocalDefault = Refl.field(c, Target.F_M_LOCAL_DEFAULT_ENABLE);
            sReady = true;
            Logs.i("MaterialForge: 就绪 enable=" + (fEnable != null)
                    + " errorCode=" + (fError != null)
                    + " status=" + (fStatus != null)
                    + " expired_time=" + (fExpired != null));
        }
    }

    public static boolean isMaterial(ClassLoader cl, Object o) {
        ensure(cl);
        return sMaterial != null && sMaterial.isInstance(o);
    }

    /**
     * 把一份 Material 改写成"永久有效、无错误"。
     *
     * <p><b>刻意不动 {@code enable}</b>：取证结果是 {@code Material.enable} 承载的是**用户的本地开关状态**，
     * 不是"有没有权限"。{@code UserInfo} 构造器里每个 Material 的 enable 初值就是
     * {@code ConfigMgr.getVulkanEnabled(instanceId, androidVersion)} 之类的本地开关，
     * 而 {@code MaterialBean.getPreferencesKey(key, material)} 会把它持久化到
     * {@code _FEATURE_} 前缀的 SP 里。
     * <p>如果把 enable 也改成恒 true，用户想手动关掉 Vulkan 就关不掉了 —— 开关会被原地弹回。
     * "有没有权限"由 {@code status}（0=有效）和 {@code errorCode}（0=正常）承载，
     * 这两个才是服务端下发的判权结果。
     * <p>唯一的例外是"会员本体"材料（vipMaterial），它没有用户开关语义，
     * 需要显式 {@link #setEnable} 一次。
     *
     * @param o         Material 实例，允许 null（直接返回）
     * @param permanent 是否把 expired_time 抬到 2100-01-01
     */
    public static void forge(ClassLoader cl, Object o, boolean permanent) {
        if (o == null) return;
        ensure(cl);
        if (sMaterial == null || !sMaterial.isInstance(o)) return;

        // status 语义是反的：0 = 有效，非 0 = 失效（MaterialBean.ENABLESATTUS = 0）。
        Refl.setInt(fStatus, o, 0);
        // errorCode 0 = 正常；1/2/3 会让 checkEnableUserFeature 把 enable 清零。
        Refl.setInt(fError, o, 0);

        if (permanent) {
            Refl.setLong(fExpired, o, Target.FOREVER_SECONDS);
            setExpiredText(o, "永久有效");
        }
    }

    /** 显式设置本地开关位。只给"会员本体"这类没有用户开关语义的材料用。 */
    public static void setEnable(ClassLoader cl, Object o, boolean enable) {
        if (o == null) return;
        ensure(cl);
        if (sMaterial == null || !sMaterial.isInstance(o)) return;
        Refl.setBool(fEnable, o, enable);
        Refl.setBool(fLocalDefault, o, enable);
    }

    /** expired_time 只是秒级时间戳，但 UI 会直接显示 expiredTimeText，两处都要一致。 */
    private static void setExpiredText(Object material, CharSequence text) {
        if (fExpiredText == null) return;
        try {
            fExpiredText.set(material, text);
        } catch (Throwable ignored) {
        }
    }

    /** 读一份 Material 的当前状态，只用于日志。 */
    public static String describe(ClassLoader cl, Object o) {
        if (o == null) return "null";
        ensure(cl);
        if (sMaterial == null || !sMaterial.isInstance(o)) return String.valueOf(o);
        return "{enable=" + Refl.getBool(fEnable, o, false)
                + ", status=" + Refl.getInt(fStatus, o, -1)
                + ", errorCode=" + Refl.getInt(fError, o, -1)
                + ", expired=" + Refl.getLong(fExpired, o, -1) + "}";
    }
}
