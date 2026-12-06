package com.deva.vpgcrack.hooks;

import java.lang.reflect.Method;

import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;

import io.github.libxposed.api.XposedInterface;

/**
 * 功能位与设备能力的 Hook。
 *
 * <p>这一层解决的是"设置项看得见但点不进去 / 点了不生效"：
 * VPhoneGaGa 把 Vulkan、Magisk、安卓10、平板模式、Root 全部包在 {@code ConfigMgr}
 * 的静态 getter 后面，getter 内部再读全局 SP。判权失败时 getter 返回 false，
 * 于是设置页灰掉、虚拟机也不按该模式起。
 *
 * <p>做法是把 **getter 恒定返回 true**，而 setter 保留原实现（用户自己的开关选择仍然有效）。
 * 这里不碰 setter 的原因：{@code setVulkanEnabled} 等服务端回包后会被重写，
 * 若把它也改成"永远 true"，用户想手动关掉某些特性时就关不掉了。
 *
 * <p>并发实例数单独处理，见 {@link #installConcurrency}。
 */
public final class FeatureHooks {

    private FeatureHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        installConfigSwitches(xp, cl);
        installConcurrency(xp, cl);
        installRomCapability(xp, cl);
    }

    /**
     * 硬件能力门。
     * <p>{@code MyNativeActivity} 里 {@code mVulkanEnable} 的赋值是两段式：
     * <pre>
     *   mVulkanEnable = ConfigMgr.getVulkanEnabled(instanceId, mAndroidVersion) ? 1 : 0;
     *   if (!RomManager.isVulkanSupported(mAndroidVersion)) mVulkanEnable = 0;   // 二次清零
     * </pre>
     * 第二段会把上一步的成果抹掉。所以这里只放软件能力门，
     * Vulkan 这类硬件门留给真实探测——见下面 methods 数组的说明。
     */
    private static void installRomCapability(XposedInterface xp, ClassLoader cl) {
        Class<?> c = Refl.cls(cl, Target.C_ROM_MANAGER);
        if (c == null) {
            Logs.w("FeatureHooks: 缺 RomManager");
            return;
        }
        // 只放软件能力，不放硬件能力。
        //
        // isVulkanSupported 曾经也在这里，恒真会让 MyNativeActivity 把 mVulkanEnable 置 1，
        // 走 Vulkan 渲染。但宿主 GPU 未必支持 —— 实例目录下的 host_vulkan_probe 会写 0，
        // 此时强行开 Vulkan 的后果是首帧出来之后画面冻结、时钟停走、点哪都没反应，
        // 进程却还活着。这不是权限门，是硬件门，必须让它读真实探测结果。
        String[] methods = {"isMagiskSupported", "isHeartRateSensorSupported"};
        int n = 0;
        for (String name : methods) {
            Method m = Refl.method(c, name, int.class);
            if (m == null) {
                Logs.w("FeatureHooks: 缺 RomManager." + name + "(I)");
                continue;
            }
            try {
                xp.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("rom_" + name)
                        .intercept(chain -> Boolean.TRUE);
                n++;
            } catch (Throwable t) {
                Logs.e("hook RomManager." + name + " 失败", t);
            }
        }
        Logs.i("FeatureHooks: RomManager 能力门已放开 " + n + " 个");
    }

    // ---------------- ConfigMgr 功能开关 ----------------

    private static void installConfigSwitches(XposedInterface xp, ClassLoader cl) {
        Class<?> c = Refl.cls(cl, Target.C_CONFIG_MGR);
        if (c == null) {
            Logs.w("FeatureHooks: 缺 " + Target.C_CONFIG_MGR);
            return;
        }

        // 单 int 参数的布尔 getter，逐个挂；签名里带两个 int 的 Vulkan 单独处理。
        // 注意 getRootAllowAllApps 不在此列：它的语义是"允许所有 App 用 Root"，
        // 恒真会让 MyNativeActivity.getRequestVipFeatures 不置 bit 0x80（自定义 Root），
        // 反而关掉一个功能位。它的默认值由 UserInfo.initialize 那段已被跳过的分支负责写入。
        String[] simple = {
                "getAndroid10Enabled",
                "getMagiskEnabled",
                "getTabletModeEnabled",
                "getRootEnabled",
        };
        for (String name : simple) {
            Method m = Refl.method(c, name, int.class);
            if (m == null) {
                Logs.w("FeatureHooks: 缺 " + name + "(I)");
                continue;
            }
            hookTrue(xp, m, "cfg_" + name);
        }

        // getVulkanEnabled(int instanceId, int gpuType) —— 双 int 参数。
        // 这里**不能**恒真：它是用户在设置里的开关，setter 把选择写进 SP，
        // getter 被恒真劫持后用户关不掉，退出再进又显示"开启"。
        // 而 Vulkan 是否真的能用由 isVulkanSupported 决定（硬件门，已放回真实探测），
        // 所以让 getVulkanEnabled 读真实值不会影响任何 VIP 权益。
        Logs.i("FeatureHooks: getVulkanEnabled 保持原实现（用户开关，不劫持）");
        Logs.i("FeatureHooks: ConfigMgr 功能位已挂载");
    }

    private static void hookTrue(XposedInterface xp, Method m, String id) {
        try {
            xp.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId(id)
                    .intercept(chain -> Boolean.TRUE);
        } catch (Throwable t) {
            Logs.e("hook " + m.getName() + " 失败", t);
        }
    }

    // ---------------- 并发实例数 ----------------

    /**
     * 并发闸门在 {@code VPhoneManager.startInstance} 内部：
     * <pre>
     *   const/4 v8, 0x1                     // MaxRunningInstanceNoneVIP
     *   if-nez v11, :cond_12a              // v11 = UserMgr.getUser().isVip()
     *   if-le  v0, v8, :cond_12a           // v0 = mRunningInstanceNum.incrementAndGet()
     *   // → 非 VIP 且已在跑 1 个，直接 decrement 并返回失败
     * </pre>
     * 这里不改常量（常量是 {@code static final}，会被 inline 进字节码，改了没人读），
     * 而是指望 {@code UserMgr.getUser().isVip()} 恒真——它已被 {@code StateHooks} 接管，
     * 于是 {@code if-nez v11} 恒不跳转，闸门自然失效，不需要额外 Hook。
     *
     * <p>真正还需要补的是**首页侧**的二次限制：{@code HomePageSingleInstanceHolder}
     * 在启动前会调 {@code popVipRequiredDialog(msg)} 拦人。把拦人弹窗废掉即可。
     */
    private static void installConcurrency(XposedInterface xp, ClassLoader cl) {
        Class<?> cHolder = Refl.cls(cl, Target.C_HOLDER_SINGLE);
        if (cHolder == null) {
            Logs.w("FeatureHooks: 缺 HomePageSingleInstanceHolder");
            return;
        }
        Method pop = Refl.method(cHolder, Target.M_HOLDER_POP_VIP, String.class);
        if (pop != null) {
            try {
                xp.hook(pop)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("holder_popVipRequiredDialog")
                        .intercept(chain -> null);
                Logs.i("FeatureHooks: 并发拦截弹窗已废");
            } catch (Throwable t) {
                Logs.e("hook popVipRequiredDialog 失败", t);
            }
        } else {
            Logs.w("FeatureHooks: 缺 popVipRequiredDialog(String)");
        }
    }
}
