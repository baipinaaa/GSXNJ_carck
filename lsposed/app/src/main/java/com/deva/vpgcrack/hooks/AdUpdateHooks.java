package com.deva.vpgcrack.hooks;

import java.lang.reflect.Method;

import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;

import io.github.libxposed.api.XposedInterface;

/**
 * 广告与强制更新的 Hook。
 *
 * <p>广告：{@code ADHelper.loadStartAd / loadSplashAd / loadLauncherAD} 内部第一件事就是
 * {@code UserMgr.getUser().isVip()}，是 VIP 就 {@code onADLoadResult(false)} 直接返回
 * （见 {@code ADHelper$3.onLoad}）。{@code isVip()} 已被 StateHooks 恒真，
 * 所以广告自然不再加载——**这层不需要额外 Hook**。
 *
 * <p>本类只补一处：某些版本把"是否跳过广告"写成独立方法
 * （{@code ADHelper.isDisableAd()} / {@code updateAdRateIfNeed()}），
 * 这里按方法名做兜底，找不到就跳过，不做硬编码断言。
 *
 * <p>更新：{@code AppUpdateModule.asyncCheckUpdate / syncCheckUpdate} 一个联网成对儿，
 * 更新弹窗会强推安装包并打断使用。直接废弃两个入口。
 */
public final class AdUpdateHooks {

    private AdUpdateHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        installAd(xp, cl);
        installUpdate(xp, cl);
    }

    private static void installAd(XposedInterface xp, ClassLoader cl) {
        Class<?> c = Refl.cls(cl, Target.C_AD_HELPER);
        if (c == null) {
            Logs.w("AdUpdateHooks: 缺 ADHelper");
            return;
        }
        // 只废"加载"，不废"展示"：加载返回 false 后 App 自己就不会走展示分支，
        // 而展示方法还留着，避免个别页面对它做非空回调检查时崩。
        int n = 0;
        for (String name : new String[]{Target.M_AD_LOAD_START, Target.M_AD_LOAD_SPLASH, Target.M_AD_LOAD_LAUNCHER}) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) continue;
                // 只处理 (Activity, IADLoadCallback) 这一种签名。
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 2 || !Target.C_AD_CB.equals(p[1].getName())) continue;
                try {
                    m.setAccessible(true);
                    xp.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .setId("ad_" + name)
                            .intercept(chain -> {
                                // 直接告诉调用方"加载失败/无广告"，不联网、不拉 SDK。
                                callBackNoAd(chain.getArg(1));
                                return null;
                            });
                    n++;
                } catch (Throwable t) {
                    Logs.e("hook " + name + " 失败", t);
                }
            }
        }
        Logs.i("AdUpdateHooks: 广告加载入口已废 " + n + " 个");
    }

    /** 回调 {@code onADLoadResult(false)}，语义是"没有可用广告"。 */
    private static void callBackNoAd(Object callback) {
        if (callback == null) return;
        try {
            Method m = null;
            for (Method cand : callback.getClass().getMethods()) {
                if (cand.getName().equals(Target.M_AD_ON_LOAD_RESULT)
                        && cand.getParameterTypes().length == 1
                        && cand.getParameterTypes()[0] == boolean.class) {
                    m = cand;
                    break;
                }
            }
            if (m != null) m.invoke(callback, false);
        } catch (Throwable ignored) {
        }
    }

    private static void installUpdate(XposedInterface xp, ClassLoader cl) {
        Class<?> c = Refl.cls(cl, Target.C_UPDATE);
        if (c == null) {
            Logs.w("AdUpdateHooks: 缺 AppUpdateModule");
            return;
        }
        int n = 0;
        for (String name : new String[]{Target.M_UPD_ASYNC, Target.M_UPD_SYNC}) {
            Method m = Refl.methodAny(c, name);
            if (m == null) {
                Logs.w("AdUpdateHooks: 缺 " + name);
                continue;
            }
            // 返回值可能是 void / boolean / 站点对象，统一返回"空"值。
            Class<?> ret = m.getReturnType();
            Object retVal = ret == boolean.class ? Boolean.FALSE
                    : (ret == int.class ? 0
                    : (ret == long.class ? 0L : null));
            try {
                xp.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("upd_" + name)
                        .intercept(chain -> retVal);
                n++;
            } catch (Throwable t) {
                Logs.e("hook " + name + " 失败", t);
            }
        }
        Logs.i("AdUpdateHooks: 更新检查入口已废 " + n + " 个");
    }
}
