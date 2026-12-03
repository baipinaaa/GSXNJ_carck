package com.deva.vpgcrack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 用户态（User / UserMgr / UserInfo）的装配器。
 *
 * <p>目标 App 有两份用户态，且**不共享内存**：
 * <ul>
 *   <li>主进程：{@code UserMgr}（单例，持有 {@code User user} + {@code loginState} + {@code vipMaterial}）。</li>
 *   <li>每个虚拟机实例进程 {@code :instanceN}：{@code UserInfo}（单例，持有 {@code loginState} +
 *       7 个 Material 字段），由主进程通过 Binder {@code onUserLogin(User)} 灌进来。</li>
 * </ul>
 * 所以"解锁"必须**两边都装**，只装一边会出现"首页显示 VIP、进虚拟机功能又锁上"。
 *
 * <p>另外一个必踩的坑：{@code UserMgr.loginOnline / updateUserOnline} 在 {@code isVip==true}
 * 分支里无条件读 {@code vipMaterial.getExpired_time()}，而 {@code vipMaterial} 只在
 * {@code processMaterial} 里赋值 —— 该方法的 RSA 解密因 {@code KMATERIA} 恒空必抛异常，
 * 所以 vipMaterial 永远是 null。若只把 isVip 改成 true，这两处立刻 NPE。
 * 本类在装 VIP 的同时**一并造出 vipMaterial**，从根上消除这个 NPE。
 */
public final class UserAssembler {

    private static final int ST_OK = 0;

    private UserAssembler() {
    }

    // ---------- UserMgr ----------

    /**
     * 重入闸门。
     * <p>{@code UserMgr.getInstance()} 本身被 Hook 了（每次返回都复检一遍用户态），
     * 而本方法在拿实例时如果还走 {@code getInstance()}，就会 getInstance → forge → getInstance
     * 无限递归直到 StackOverflow。所以：
     * <ul>
     *   <li>Hook 回调里直接把 {@code chain.proceed()} 的返回值交给 {@link #forgeUserMgr(ClassLoader, Object)}；</li>
     *   <li>{@link #forgeUserMgr(ClassLoader)} 这个"自己取实例"的重载用 ThreadLocal 挡重入。</li>
     * </ul>
     */
    private static final ThreadLocal<Boolean> IN_FORGE = new ThreadLocal<>();

    /** 主进程：自己取 UserMgr 实例再装配。带重入保护。 */
    public static void forgeUserMgr(ClassLoader cl) {
        if (Boolean.TRUE.equals(IN_FORGE.get())) return;
        Class<?> cMgr = Refl.cls(cl, Target.C_USER_MGR);
        if (cMgr == null) return;
        IN_FORGE.set(Boolean.TRUE);
        try {
            Object mgr = Refl.instance(cMgr, Target.M_UM_GET_INSTANCE);
            if (mgr != null) forgeUserMgr(cl, mgr);
        } finally {
            IN_FORGE.remove();
        }
    }

    /**
     * 主进程：把 UserMgr 变成"已登录 + VIP + 有 vipMaterial"。可重复调用（幂等）。
     *
     * @param mgr 已经取到的 UserMgr 实例，非 null
     */
    public static void forgeUserMgr(ClassLoader cl, Object mgr) {
        if (mgr == null) return;
        Class<?> cMgr = Refl.cls(cl, Target.C_USER_MGR);
        if (cMgr == null || !cMgr.isInstance(mgr)) return;

        Field fLoginState = Refl.field(cMgr, Target.F_UM_LOGIN_STATE);
        Field fUser = Refl.field(cMgr, Target.F_UM_USER);
        Field fVipMat = Refl.field(cMgr, Target.F_UM_VIP_MATERIAL);

        // loginState: bit0 = 有本地存档, bit1 = 在线。两个位都置，走"在线"分支。
        int state = Refl.getInt(fLoginState, mgr, 0);
        Refl.setInt(fLoginState, mgr, state | 0x1 | 0x2);

        Object user = Refl.getObj(fUser, mgr);
        if (user == null || !isUserClass(cl, user)) {
            user = buildVipUser(cl);
            if (user == null) {
                Logs.w("forgeUserMgr: 造不出 User，跳过");
                return;
            }
            Refl.setObj(fUser, mgr, user);
            Logs.i("forgeUserMgr: 已注入新的 VIP User");
        }
        forceUserVip(cl, user);

        // 关键：造 vipMaterial，消掉 loginOnline/updateUserOnline 的 NPE。
        Object vipMat = Refl.getObj(fVipMat, mgr);
        if (vipMat == null) {
            vipMat = buildVipMaterial(cl);
            if (vipMat != null) {
                Refl.setObj(fVipMat, mgr, vipMat);
                Logs.i("forgeUserMgr: 已注入 vipMaterial " + MaterialForge.describe(cl, vipMat));
            }
        } else {
            MaterialForge.forge(cl, vipMat, true);
            // 会员本体没有"用户开关"语义，enable 必须显式为 true。
            MaterialForge.setEnable(cl, vipMat, true);
        }
    }

    private static boolean isUserClass(ClassLoader cl, Object o) {
        Class<?> cUser = Refl.cls(cl, Target.C_USER);
        return cUser != null && cUser.isInstance(o);
    }

    /** 用 User$Builder 造一个 VIP 用户，字段与 loginTestVip 对齐，避免 UI 空字段崩。 */
    public static Object buildVipUser(ClassLoader cl) {
        Class<?> cBuilder = Refl.cls(cl, Target.C_USER_BUILDER);
        if (cBuilder == null) return null;
        try {
            Object b = cBuilder.getDeclaredConstructor().newInstance();
            b = call(b, "uid", "10000");
            b = call(b, "nickname", "vpg_unlock");
            b = call(b, "phone", "13000000000");
            b = call(b, "token", "0123456789abcdef0123456789abcdef");
            b = call(b, "token2", "0123456789abcdef0123456789abcdef");
            b = call(b, "isVip", Boolean.TRUE);
            Method build = Refl.method(cBuilder, "build");
            if (build == null) return null;
            return build.invoke(b);
        } catch (Throwable t) {
            Logs.e("buildVipUser 失败", t);
            return null;
        }
    }

    /**
     * Builder 的 setter 全是链式（返回 Builder 自身）。
     * 按"名字 + 实参类型可赋值"找重载，找不到就原样返回 —— 缺字段不致命，
     * User 的字段大多是 String/boolean，UI 层对这些字段做了判空。
     */
    private static Object call(Object builder, String name, Object value) {
        if (builder == null) return null;
        for (Method cand : builder.getClass().getDeclaredMethods()) {
            if (!cand.getName().equals(name)) continue;
            Class<?>[] p = cand.getParameterTypes();
            if (p.length != 1 || !isAssignable(p[0], value)) continue;
            try {
                cand.setAccessible(true);
                Object r = cand.invoke(builder, value);
                return r != null ? r : builder;
            } catch (Throwable ignored) {
                return builder;
            }
        }
        return builder;
    }

    private static boolean isAssignable(Class<?> param, Object value) {
        if (value == null) return !param.isPrimitive();
        if (param.isPrimitive()) {
            if (param == boolean.class) return value instanceof Boolean;
            if (param == int.class) return value instanceof Integer;
            if (param == long.class) return value instanceof Long || value instanceof Integer;
            return false;
        }
        return param.isInstance(value);
    }

    /** 无论 User 从哪来，强制把 isVip 字段本身写成 true（getter 直读它）。 */
    public static void forceUserVip(ClassLoader cl, Object user) {
        if (user == null) return;
        Class<?> cUser = Refl.cls(cl, Target.C_USER);
        if (cUser == null || !cUser.isInstance(user)) return;
        Field f = Refl.field(cUser, Target.F_USER_IS_VIP);
        if (f == null) {
            // 字段名与 getter 同名不同域时兜底：直接调 setVip(true)
            try {
                Method setVip = Refl.method(cUser, Target.M_SET_VIP, boolean.class);
                if (setVip != null) setVip.invoke(user, true);
            } catch (Throwable ignored) {
            }
            return;
        }
        Refl.setBool(f, user, true);
    }

    /** 造一个 key=gold_member 的永久 VIP 材料。 */
    public static Object buildVipMaterial(ClassLoader cl) {
        Object m = MaterialFactory.build(cl, 0, "gold_member", "会员", "super_Features");
        // 会员本体没有"用户开关"语义，enable 必须显式为 true。
        MaterialForge.setEnable(cl, m, true);
        return m;
    }
}
