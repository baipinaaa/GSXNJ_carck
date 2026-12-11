package com.deva.vpgcrack.hooks;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;
import com.deva.vpgcrack.UserAssembler;
import com.deva.vpgcrack.UserInfoAssembler;

import io.github.libxposed.api.XposedInterface;

/**
 * 用户态"生命周期"Hook：管住会**把已注入状态改回去**的那几个方法。
 *
 * <p>{@link StateHooks} 解决的是"首次读取时是 VIP"，
 * 但 {@code UserMgr} 有几条路径会在运行期把状态重新写回非 VIP，单靠 getter 兜底不够：
 *
 * <ol>
 *   <li>{@code logout()} —— {@code loginState=0}、{@code user=new Builder().build()}、
 *       {@code ConfigMgr.setUserIsLoging(0)}、{@code saveUserData()} 落盘。
 *       之后 {@code isLogin()} 为 false，{@code getVipExpiredTime()} 返回 0，
 *       首页立刻显示"未登录/非会员"，实例启动闸门也会拦人。</li>
 *   <li>{@code processMaterial(String)} —— 服务端回包解析入口。它做两件危险的事：
 *       (a) 用 {@code RSAUtils.decryptByPublicKey(..., getKMATERIA())} 解密，
 *           而 {@code KMATERIA} 在 native 回填前恒为空 → 必抛异常；
 *       (b) 解析成功后按服务端材料调 {@code ConfigMgr.setGlobal(getPreferencesKey(...), enable)}
 *           把 {@code enable} **持久化**进 SP，并把一整份 {@code Material[]} 下发 native。
 *       这两件事都会覆盖我们注入的"永久有效"，而且 (b) 是**写盘**的，
 *       重启后仍生效——这是"改完第一次能用、重启就回去"的根因。</li>
 *   <li>{@code loginOnline / updateUserOnline} —— 用服务端 {@code UserInfoBean} 重建 {@code User}，
 *       {@code isVip} 字段被写成 false，{@code getVipExpiredTime()} 走字段直读立刻归 0。</li>
 *   <li>{@code getUser()} —— {@code logout} 之后仍返回对象，但 {@code token} 为空；
 *       极端情况下（构造未完成）返回 null，所有 {@code getUser().isVip()} 调用点直接 NPE。</li>
 * </ol>
 *
 * <p>策略：**能拦就拦（不写盘），不能拦就 proceed 后重新锻造**。
 * 这样既不破坏宿主自己的状态机（不出现半初始化对象），也不让服务端数据覆盖本地注入。
 */
public final class UserStateHooks {

    private UserStateHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        installUserMgr(xp, cl);
        installUserInfo(xp, cl);
        installStartGates(xp, cl);
    }

    // ---------------- UserMgr ----------------

    private static void installUserMgr(XposedInterface xp, ClassLoader cl) {
        Class<?> cMgr = Refl.cls(cl, Target.C_USER_MGR);
        if (cMgr == null) {
            Logs.w("UserStateHooks: 缺 " + Target.C_USER_MGR);
            return;
        }
        final Field fUser = Refl.field(cMgr, Target.F_UM_USER);
        // logout() 里除了清 loginState，还会把 SP 里的 VPGG_USER_ISLOGIN 写成 false，
        // 这个标记被 native / 启动页当"本地已登录"的旁证。forge 时一并复位。
        final Class<?> cCfg = Refl.cls(cl, Target.C_CONFIG_MGR);
        final Method setLoging = cCfg == null
                ? null : Refl.method(cCfg, "setUserIsLoging", boolean.class);

        // 1) getUser() 非空兜底 + VIP 位复写。
        //    logout 之后 user 是空 Builder（非 null），但版本差异下也可能是 null，
        //    这里统一保证"拿到就是一个 VIP User"。
        Method getUser = Refl.method(cMgr, Target.M_UM_GET_USER);
        if (getUser != null) {
            try {
                xp.hook(getUser)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("usermgr_getUser")
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            if (r == null) {
                                r = UserAssembler.buildVipUser(cl);
                                if (r != null) {
                                    Refl.setObj(fUser, chain.getThisObject(), r);
                                    Logs.i("UserStateHooks: getUser() 为 null，已补 VIP User");
                                }
                            } else {
                                UserAssembler.forceUserVip(cl, r);
                            }
                            return r;
                        });
                Logs.i("UserStateHooks: 已挂 usermgr_getUser");
            } catch (Throwable t) {
                Logs.e("UserStateHooks: hook getUser 失败", t);
            }
        }

        // 2) isLogin() 恒真。它是实例启动闸门（Android12 + SDK>=30 必须登录）
        //    与 hasUsableToken / getVipExpiredTime 的总开关。
        Method isLogin = Refl.method(cMgr, Target.M_UM_IS_LOGIN);
        if (isLogin != null) {
            try {
                xp.hook(isLogin)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("usermgr_isLogin")
                        .intercept(chain -> Boolean.TRUE);
                Logs.i("UserStateHooks: 已挂 usermgr_isLogin");
            } catch (Throwable t) {
                Logs.e("UserStateHooks: hook isLogin 失败", t);
            }
        }

        // 3) logout()：让它正常执行（宿主自己的清理与 EventBus(101) 通知要发），
        //    返回后再注入一次 VIP 状态，表现为"退出登录瞬间又自动登录"。
        Method logout = Refl.method(cMgr, Target.M_UM_LOGOUT);
        if (logout != null) {
            try {
                xp.hook(logout)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("usermgr_logout")
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            UserAssembler.forgeUserMgr(cl, chain.getThisObject());
                            if (setLoging != null) {
                                try {
                                    setLoging.invoke(null, true);
                                } catch (Throwable ignored) {
                                }
                            }
                            Logs.i("UserStateHooks: logout 后已重新注入 VIP 状态");
                            return r;
                        });
                Logs.i("UserStateHooks: 已挂 usermgr_logout");
            } catch (Throwable t) {
                Logs.e("UserStateHooks: hook logout 失败", t);
            }
        }

        // 4) processMaterial(String)：**整体跳过**。
        //    它是唯一会给 vipMaterial 赋值、也是唯一会往 SP 写 enable 的地方；
        //    vipMaterial 已由 UserAssembler 造好，跳过不会让任何字段落空，
        //    但能同时消灭"KMATERIA 空 → 异常""服务端材料覆盖本地""enable 被持久化清零"三个问题。
        Method process = Refl.method(cMgr, Target.M_UM_PROCESS_MATERIAL, String.class);
        if (process != null) {
            try {
                xp.hook(process)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("usermgr_processMaterial")
                        .intercept(chain -> {
                            Logs.i("UserStateHooks: 跳过 processMaterial（禁止覆盖本地权益/写盘）");
                            return null;
                        });
                Logs.i("UserStateHooks: 已挂 usermgr_processMaterial");
            } catch (Throwable t) {
                Logs.e("UserStateHooks: hook processMaterial 失败", t);
            }
        } else {
            Logs.w("UserStateHooks: 缺 processMaterial(String)");
        }

        // 5) loginOnline / updateUserOnline：服务端回包重建 User，proceed 后重新锻造。
        //    methodAny 按名找，避免 UserInfoBean 的完整包名写错导致永远找不到。
        installReforge(xp, cl, cMgr, Target.M_UM_LOGIN_ONLINE);
        installReforge(xp, cl, cMgr, Target.M_UM_UPDATE_USER_ONLINE);

        // 6) getVipExpiredTime()：UI 到期日与"会员是否过期"判断的唯一来源。
        //    logout 后 isLogin() 虽已恒真，但 user.isVip 字段可能被覆盖，这里直接给常量，
        //    与 Material.expired_time 保持同一基准（2100-01-01）。
        Method vipExp = Refl.method(cMgr, Target.M_UM_GET_VIP_EXPIRED_TIME);
        if (vipExp != null) {
            try {
                xp.hook(vipExp)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("usermgr_getVipExpiredTime")
                        .intercept(chain -> Target.FOREVER_SECONDS);
                Logs.i("UserStateHooks: 已挂 usermgr_getVipExpiredTime");
            } catch (Throwable t) {
                Logs.e("UserStateHooks: hook getVipExpiredTime 失败", t);
            }
        }

        Logs.i("UserStateHooks: UserMgr 生命周期已接管");
    }

    /** 服务端回包类方法：原样执行，返回后把 UserMgr 重新锻造成 VIP。 */
    private static void installReforge(XposedInterface xp, ClassLoader cl, Class<?> cMgr, String name) {
        Method m = Refl.methodAny(cMgr, name);
        if (m == null) {
            Logs.w("UserStateHooks: 缺 " + name);
            return;
        }
        try {
            xp.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("usermgr_" + name)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        UserAssembler.forgeUserMgr(cl, chain.getThisObject());
                        return r;
                    });
            Logs.i("UserStateHooks: 已挂 usermgr_" + name);
        } catch (Throwable t) {
            Logs.e("UserStateHooks: hook " + name + " 失败", t);
        }
    }

    // ---------------- UserInfo（实例进程） ----------------

    private static void installUserInfo(XposedInterface xp, ClassLoader cl) {
        Class<?> cInfo = Refl.cls(cl, Target.C_USER_INFO);
        if (cInfo == null) return;

        // UserInfo 的注销入口：5.3.2 里是 onUserLogout()（无参），
        // 主进程 UserStatusEvent(101) 经 Binder 传进来时调用，会把 loginState 与 7 份材料清掉。
        Method logout = Refl.method(cInfo, Target.M_UI_ON_USER_LOGOUT);
        if (logout == null) {
            Logs.w("UserStateHooks: 缺 UserInfo.onUserLogout()");
            return;
        }
        try {
            xp.hook(logout)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("userinfo_onUserLogout")
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        UserInfoAssembler.forgeUserInfo(cl);
                        Logs.i("UserStateHooks: onUserLogout 后已重建 7 份材料");
                        return r;
                    });
            Logs.i("UserStateHooks: 已挂 userinfo_onUserLogout");
        } catch (Throwable t) {
            Logs.e("UserStateHooks: hook onUserLogout 失败", t);
        }
    }

    // ---------------- 首页启动闸门 ----------------

    /**
     * {@code HomePageMultiInstanceHolder.doStartInstance} 的三道闸：
     * <pre>
     *   if (isTestVersion() || RomVersionReqManager.isStartAllowed(romVersion))   // ① ROM 版本门
     *   if (romVersion >= 100000 &amp;&amp; SDK_INT >= 30 &amp;&amp; !UserMgr.isLogin())          // ② 登录门
     *   if (getUser().isVip() == 0 &amp;&amp; getRunningInstanceCount() &lt; 1)              // ③ 并发门
     * </pre>
     * ②③ 已由 {@code isLogin()}/{@code isVip()} 恒真解决；① 与"版本过低强制更新"绑定，
     * 断网后 {@code update.xml} 拿不到，本地记录的 {@code minRomVersion} 可能是旧值，
     * 仍会把用户挡在 Toast `2131887847`（ROM 版本过低）上。这里直接把 ① 放开。
     */
    private static void installStartGates(XposedInterface xp, ClassLoader cl) {
        Class<?> cRomReq = Refl.cls(cl, Target.C_ROM_VERSION_REQ_MANAGER);
        if (cRomReq != null) {
            Method allowed = Refl.method(cRomReq, Target.M_ROM_IS_START_ALLOWED, int.class);
            if (allowed != null) {
                try {
                    xp.hook(allowed)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .setId("rom_isStartAllowed")
                            .intercept(chain -> Boolean.TRUE);
                    Logs.i("UserStateHooks: ROM 版本门已放开");
                } catch (Throwable t) {
                    Logs.e("UserStateHooks: hook isStartAllowed 失败", t);
                }
            } else {
                Logs.w("UserStateHooks: 缺 RomVersionReqManager.isStartAllowed(I)");
            }
        }

        // 两个 Holder 的登录提示框：单实例/多实例各一份。
        for (String cn : new String[]{Target.C_HOLDER_SINGLE, Target.C_HOLDER_MULTI}) {
            Class<?> c = Refl.cls(cl, cn);
            if (c == null) {
                Logs.w("UserStateHooks: 缺 " + cn);
                continue;
            }
            Method pop = Refl.method(c, Target.M_HOLDER_POP_LOGIN_REQUIRED);
            if (pop == null) {
                Logs.w("UserStateHooks: 缺 " + cn + ".popLoginRequiredDialog()");
                continue;
            }
            try {
                xp.hook(pop)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("holder_popLogin_" + c.getSimpleName())
                        .intercept(chain -> null);
            } catch (Throwable t) {
                Logs.e("UserStateHooks: hook popLoginRequiredDialog 失败", t);
            }
        }
        Logs.i("UserStateHooks: 启动闸门已处理");
    }
}
