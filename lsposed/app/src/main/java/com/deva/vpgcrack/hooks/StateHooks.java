package com.deva.vpgcrack.hooks;

import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.MaterialForge;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;
import com.deva.vpgcrack.UserAssembler;
import com.deva.vpgcrack.UserInfoAssembler;

import io.github.libxposed.api.XposedInterface;

/**
 * 用户态与权益材料的 Hook。
 *
 * <p>策略：**不做"getter 恒真"**，而是"构造/赋值时把真值写进字段，并在读取前兜底复写"。
 * 这样 UI、Gson、Parcel、跨进程 Binder 看到的是同一份一致数据，
 * 也避免 logcat 里 errorCode 恒 0 失去诊断能力。
 *
 * <p>Hook 点清单（每个都在 work/破解方案_理论.md 里标了行号依据）：
 * <ol>
 *   <li>{@code Material.<init>} 两个构造器 —— 任何来源（Gson/Builder/Parcel）的 Material 出厂即永久</li>
 *   <li>{@code Material.isEnable / getStatus / getErrorCode / getExpired_time} —— 读取兜底</li>
 *   <li>{@code Material.setEnable / setStatus / setErrorCode} —— 阻断降级（把 false 吞掉）</li>
 *   <li>{@code UserMgr.getInstance() 之后的构造} —— 主进程注入 VIP User + vipMaterial</li>
 *   <li>{@code User.isVip / setVip} —— 主进程 VIP 位兜底</li>
 *   <li>{@code UserInfo.initialize / isLogin / onUserLogin} —— 实例进程登录态 + 7 份材料</li>
 *   <li>{@code MyNativeActivity.checkEnableUserFeature} —— 它会把 enable 清零，直接不执行</li>
 * </ol>
 */
public final class StateHooks {

    private StateHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        installMaterialHooks(xp, cl);
        installUserMgrHooks(xp, cl);
        installUserHooks(xp, cl);
        installUserInfoHooks(xp, cl);
        installMnaHooks(xp, cl);
    }

    // ---------------- Material ----------------

    private static void installMaterialHooks(XposedInterface xp, ClassLoader cl) {
        Class<?> cMat = Refl.cls(cl, Target.C_MATERIAL);
        if (cMat == null) {
            Logs.w("StateHooks: 缺 " + Target.C_MATERIAL);
            return;
        }

        // 1) 构造器：出厂即锻造。两个构造器（无参 public / Builder 私有）都要挂。
        for (java.lang.reflect.Constructor<?> ctor : cMat.getDeclaredConstructors()) {
            try {
                xp.hook(ctor)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("material_ctor_" + ctor.getParameterCount())
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            Object self = chain.getThisObject();
                            MaterialForge.forge(cl, self, true);
                            return r;
                        });
            } catch (Throwable t) {
                Logs.e("hook Material.ctor 失败", t);
            }
        }

        // 2) 读取兜底：即使字段被别处改回非 0，读出来仍然是对的。
        //    isEnable 不在此列 —— 它是用户的本地开关，恒真会让设置页的开关锁死。
        hookInt(xp, cMat, "material_getStatus", Target.M_M_GET_STATUS, 0);
        hookInt(xp, cMat, "material_getErrorCode", Target.M_M_GET_ERROR_CODE, 0);
        hookLong(xp, cMat, "material_getExpired", Target.M_M_GET_EXPIRED_TIME, Target.FOREVER_SECONDS);

        // 3) 写入拦截：只拦 status / errorCode 这两个"判权结果"字段，
        //    **不拦 setEnable** —— enable 存的是用户本地开关，拦掉会让用户关不掉 Vulkan/Magisk。
        java.lang.reflect.Method setStatus = Refl.method(cMat, Target.M_M_SET_STATUS, int.class);
        if (setStatus != null) {
            try {
                xp.hook(setStatus)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("material_setStatus")
                        .intercept(chain -> chain.proceed(new Object[]{0}));
            } catch (Throwable t) {
                Logs.e("hook setStatus 失败", t);
            }
        }
        java.lang.reflect.Method setErr = Refl.method(cMat, Target.M_M_SET_ERROR_CODE, int.class);
        if (setErr != null) {
            try {
                xp.hook(setErr)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("material_setErrorCode")
                        .intercept(chain -> chain.proceed(new Object[]{0}));
            } catch (Throwable t) {
                Logs.e("hook setErrorCode 失败", t);
            }
        }
        java.lang.reflect.Method setExp = Refl.method(cMat, Target.M_M_SET_EXPIRED_TIME, long.class);
        if (setExp != null) {
            try {
                xp.hook(setExp)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("material_setExpired")
                        .intercept(chain -> chain.proceed(new Object[]{Target.FOREVER_SECONDS}));
            } catch (Throwable t) {
                Logs.e("hook setExpired_time 失败", t);
            }
        }
        Logs.i("StateHooks: Material 已挂载");
    }

    private static void hookInt(XposedInterface xp, Class<?> c, String id, String name, int ret) {
        java.lang.reflect.Method m = Refl.method(c, name);
        if (m == null) return;
        try {
            xp.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId(id)
                    .intercept(chain -> ret);
        } catch (Throwable t) {
            Logs.e("hook " + name + " 失败", t);
        }
    }

    private static void hookLong(XposedInterface xp, Class<?> c, String id, String name, long ret) {
        java.lang.reflect.Method m = Refl.method(c, name);
        if (m == null) return;
        try {
            xp.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId(id)
                    .intercept(chain -> ret);
        } catch (Throwable t) {
            Logs.e("hook " + name + " 失败", t);
        }
    }

    // ---------------- UserMgr / User ----------------

    private static void installUserMgrHooks(XposedInterface xp, ClassLoader cl) {
        Class<?> cMgr = Refl.cls(cl, Target.C_USER_MGR);
        if (cMgr == null) {
            Logs.w("StateHooks: 缺 " + Target.C_USER_MGR);
            return;
        }
        // getInstance() 每次调用都复检一次，成本可忽略，收益是把"启动早期就被读出 null"的窗口堵上。
        java.lang.reflect.Method getInstance = Refl.method(cMgr, Target.M_UM_GET_INSTANCE);
        if (getInstance != null) {
            try {
                xp.hook(getInstance)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("usermgr_getInstance")
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            if (r != null) UserAssembler.forgeUserMgr(cl, r);
                            return r;
                        });
            } catch (Throwable t) {
                Logs.e("hook UserMgr.getInstance 失败", t);
            }
        }

        // 两处刷新逻辑会拿 vipMaterial.getExpired_time()，vipMaterial 由 forgeUserMgr 保证非空。
        // 这里再兜一层：把 isUpdateUserNeeded 强制 false，避免无谓的联网与 NPE 路径。
        java.lang.reflect.Method needUpdate = Refl.method(cMgr, Target.M_UM_IS_UPDATE_USER_NEEDED);
        if (needUpdate != null) {
            try {
                xp.hook(needUpdate)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("usermgr_needUpdate")
                        .intercept(chain -> Boolean.FALSE);
            } catch (Throwable t) {
                Logs.e("hook isUpdateUserNeeded 失败", t);
            }
        }
        Logs.i("StateHooks: UserMgr 已挂载");
    }

    private static void installUserHooks(XposedInterface xp, ClassLoader cl) {
        Class<?> cUser = Refl.cls(cl, Target.C_USER);
        if (cUser == null) return;

        java.lang.reflect.Method isVip = Refl.method(cUser, Target.M_IS_VIP);
        if (isVip != null) {
            try {
                xp.hook(isVip)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("user_isVip")
                        .intercept(chain -> Boolean.TRUE);
            } catch (Throwable t) {
                Logs.e("hook User.isVip 失败", t);
            }
        }
        java.lang.reflect.Method setVip = Refl.method(cUser, Target.M_SET_VIP, boolean.class);
        if (setVip != null) {
            try {
                xp.hook(setVip)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("user_setVip")
                        .intercept(chain -> chain.proceed(new Object[]{Boolean.TRUE}));
            } catch (Throwable t) {
                Logs.e("hook User.setVip 失败", t);
            }
        }
        // 字段直读的 9 处（writeToParcel 等）无法 Hook，
        // 但 isVip 字段本身由 UserAssembler.forceUserVip 写成 true，已经覆盖。
        Logs.i("StateHooks: User 已挂载");
    }

    // ---------------- UserInfo ----------------

    private static void installUserInfoHooks(XposedInterface xp, ClassLoader cl) {
        Class<?> cInfo = Refl.cls(cl, Target.C_USER_INFO);
        if (cInfo == null) {
            Logs.w("StateHooks: 缺 " + Target.C_USER_INFO);
            return;
        }

        // initialize() 在 loginState==0 时会关掉 4 个功能开关。
        // 进入前先把 loginState 写成 1，让那段分支不成立；返回后再锻造一次材料。
        java.lang.reflect.Method init = Refl.method(cInfo, Target.M_UI_INITIALIZE);
        if (init != null) {
            try {
                xp.hook(init)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("userinfo_initialize")
                        .intercept(chain -> {
                            UserInfoAssembler.preSeedLoginState(cl, chain.getThisObject());
                            Object r = chain.proceed();
                            UserInfoAssembler.forgeUserInfo(cl);
                            return r;
                        });
            } catch (Throwable t) {
                Logs.e("hook UserInfo.initialize 失败", t);
            }
        }

        java.lang.reflect.Method isLogin = Refl.method(cInfo, Target.M_UI_IS_LOGIN);
        if (isLogin != null) {
            try {
                xp.hook(isLogin)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("userinfo_isLogin")
                        .intercept(chain -> Boolean.TRUE);
            } catch (Throwable t) {
                Logs.e("hook UserInfo.isLogin 失败", t);
            }
        }

        // 主进程 Binder 灌入 User 时立刻锻造 7 份材料。
        java.lang.reflect.Method onLogin = Refl.methodAny(cInfo, Target.M_UI_ON_USER_LOGIN);
        if (onLogin != null) {
            try {
                xp.hook(onLogin)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("userinfo_onUserLogin")
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            UserInfoAssembler.forgeUserInfo(cl);
                            return r;
                        });
            } catch (Throwable t) {
                Logs.e("hook UserInfo.onUserLogin 失败", t);
            }
        }
        Logs.i("StateHooks: UserInfo 已挂载");
    }

    // ---------------- MyNativeActivity ----------------

    private static void installMnaHooks(XposedInterface xp, ClassLoader cl) {
        Class<?> cMna = Refl.cls(cl, Target.C_MNA);
        if (cMna == null) return;

        // checkEnableUserFeature(Material)：errorCode ∈ {1,2,3} 时把 enable 清零。
        // 参数类型必须精确匹配 —— 用 methodAny 按名找会锚到无关重载。
        Class<?> cMat = Refl.cls(cl, Target.C_MATERIAL);
        if (cMat != null) {
            java.lang.reflect.Method check =
                    Refl.method(cMna, Target.M_MNA_CHECK_ENABLE_USER_FEATURE, cMat);
            if (check != null) {
                try {
                    xp.hook(check)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .setId("mna_checkEnableUserFeature")
                            .intercept(chain -> null);
                    Logs.i("StateHooks: checkEnableUserFeature 已废");
                } catch (Throwable t) {
                    Logs.e("hook checkEnableUserFeature 失败", t);
                }
            } else {
                Logs.w("StateHooks: 缺 checkEnableUserFeature(Material)");
            }
        }

        // popRequireVIPDialog()：即使前面全过了，这里不一致仍会弹购买框。直接不执行。
        java.lang.reflect.Method pop = Refl.method(cMna, Target.M_MNA_POP_VIP_DIALOG);
        if (pop != null) {
            try {
                xp.hook(pop)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("mna_popVipDialog")
                        .intercept(chain -> null);
            } catch (Throwable t) {
                Logs.e("hook popRequireVIPDialog 失败", t);
            }
        }
        // popRequireVIPDialogCustom(String, boolean)：同一个购买弹窗的"带自定义文案"版本，
        // setupInstance / 切换机型等路径走它，一并废掉。
        java.lang.reflect.Method popCustom =
                Refl.method(cMna, Target.M_MNA_POP_VIP_DIALOG_CUSTOM, String.class, boolean.class);
        if (popCustom != null) {
            try {
                xp.hook(popCustom)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("mna_popVipDialogCustom")
                        .intercept(chain -> null);
            } catch (Throwable t) {
                Logs.e("hook popRequireVIPDialogCustom 失败", t);
            }
        }
        Logs.i("StateHooks: MyNativeActivity 已挂载");
    }
}
