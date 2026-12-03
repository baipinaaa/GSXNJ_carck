package com.deva.vpgcrack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 实例进程（{@code :instanceN}）里的用户态装配。
 *
 * <p>{@code UserInfo} 是每个虚拟机实例进程的独立单例，字段：
 * <pre>
 *   int loginState;            // 0 = 未登录，非 0 = 已登录
 *   User user;
 *   Material rootMaterial / vulkanMaterial / magiskMaterial / android10Material
 *          / tabletModeMaterial / only64bitRomMaterial / customRootMaterial;
 * </pre>
 * 这 7 个 Material 是"功能位"的判权载体，{@code popRequireVIPDialog} 逐个校验
 * {@code isLogin() && isEnable() && getErrorCode()==0}。
 */
public final class UserInfoAssembler {

    private UserInfoAssembler() {
    }

    private static volatile Field[] sMatFields;
    private static volatile Field sLoginState;
    private static volatile Field sUser;

    private static void ensure(ClassLoader cl) {
        if (sMatFields != null) return;
        synchronized (UserInfoAssembler.class) {
            if (sMatFields != null) return;
            Class<?> c = Refl.cls(cl, Target.C_USER_INFO);
            if (c == null) {
                Logs.w("UserInfoAssembler: 找不到 UserInfo");
                return;
            }
            sLoginState = Refl.field(c, Target.F_UI_LOGIN_STATE);
            sUser = Refl.field(c, Target.F_UI_USER);
            Field[] fs = new Field[Target.UI_MATERIAL_FIELDS.length];
            for (int i = 0; i < fs.length; i++) {
                fs[i] = Refl.field(c, Target.UI_MATERIAL_FIELDS[i]);
            }
            sMatFields = fs;
        }
    }

    /**
     * 实例进程：把 UserInfo 变成"已登录 + 7 份永久有效 Material"。
     * 幂等，可在 {@code initialize()} 前后反复调用。
     */
    public static void forgeUserInfo(ClassLoader cl) {
        ensure(cl);
        Class<?> c = Refl.cls(cl, Target.C_USER_INFO);
        if (c == null || sMatFields == null) return;
        Object info = Refl.instance(c, Target.M_UI_GET_INSTANCE);
        if (info == null) return;

        // loginState != 0 是 isLogin() 的唯一依据。
        Refl.setInt(sLoginState, info, 1);

        // user 若为空则给一个 VIP 用户，供 UI 显示昵称/头像。
        Object user = Refl.getObj(sUser, info);
        if (user == null) {
            Object built = UserAssembler.buildVipUser(cl);
            if (built != null) Refl.setObj(sUser, info, built);
        } else {
            UserAssembler.forceUserVip(cl, user);
        }

        for (int i = 0; i < sMatFields.length; i++) {
            Field f = sMatFields[i];
            if (f == null) {
                Logs.w("forgeUserInfo: 缺字段 " + Target.UI_MATERIAL_FIELDS[i]);
                continue;
            }
            Object mat = Refl.getObj(f, info);
            if (mat == null) {
                // 正常情况下 UserInfo 构造器已经把 7 份都建好了，走到这里说明构造被裁剪或版本不同。
                // 新造的材料 enable 保持 false（= 用户没开这个功能），
                // 由用户在设置页自己打开；我们只保证 status/errorCode/expired 是"永久有效"。
                String key = keyOf(i);
                String name = nameOf(i);
                String type = "super_root".equals(key) ? "super_root" : "super_Features";
                mat = MaterialFactory.build(cl, i + 1, key, name, type);
                if (mat == null) continue;
                Refl.setObj(f, info, mat);
                Logs.i("forgeUserInfo: 补建缺失材料 " + key);
            } else {
                MaterialForge.forge(cl, mat, true);
            }
        }
        Logs.i("forgeUserInfo: loginState=1, 7 份材料已锻造");
    }

    /** 与 Target.UI_MATERIAL_FIELDS 的顺序一一对应（id 1..7）。 */
    private static String keyOf(int idx) {
        switch (idx) {
            case 0: return "super_root";
            case 1: return "vulkan";
            case 2: return "magisk";
            case 3: return "android10";
            case 4: return "tablet";
            case 5: return "64_bit_only";
            case 6: return "custom_root";
            default: return "unknown";
        }
    }

    private static String nameOf(int idx) {
        switch (idx) {
            case 0: return "超级Root";
            case 1: return "Vulkan";
            case 2: return "Magisk";
            case 3: return "安卓10";
            case 4: return "平板模式";
            case 5: return "仅64位";
            case 6: return "自定义Root";
            default: return "未知";
        }
    }

    /**
     * {@code initialize()} 的前半段在 {@code loginState==0} 时会主动把
     * vulkan/magisk/android10/tablet 全部关掉并 {@code setRootAllowAllApps(true)}。
     * 我们在 Hook 里先把它改成 1，这段分支就不会进。
     *
     * @return 是否成功改写了 loginState
     */
    public static boolean preSeedLoginState(ClassLoader cl, Object userInfo) {
        ensure(cl);
        if (userInfo == null) return false;
        int cur = Refl.getInt(sLoginState, userInfo, 0);
        if (cur == 0) {
            Refl.setInt(sLoginState, userInfo, 1);
            return true;
        }
        return false;
    }

    /** 供 Hook 使用：判断某个类是不是 UserInfo。 */
    public static boolean isUserInfo(ClassLoader cl, Object o) {
        Class<?> c = Refl.cls(cl, Target.C_USER_INFO);
        return c != null && c.isInstance(o);
    }
}
