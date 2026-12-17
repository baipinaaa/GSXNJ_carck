package com.deva.vpgcrack;

import android.os.Build;

import com.deva.vpgcrack.hooks.AdUpdateHooks;
import com.deva.vpgcrack.hooks.DumpHooks;
import com.deva.vpgcrack.hooks.FeatureHooks;
import com.deva.vpgcrack.hooks.LocalManifestHooks;
import com.deva.vpgcrack.hooks.NetworkHooks;
import com.deva.vpgcrack.hooks.StateHooks;
import com.deva.vpgcrack.hooks.TouchDiagHooks;
import com.deva.vpgcrack.hooks.UiHooks;
import com.deva.vpgcrack.hooks.UserStateHooks;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 模块入口。
 *
 * <p>用 libxposed API 102（现代 API），入口类由 {@code META-INF/xposed/java_init.list} 声明，
 * 框架每加载一个作用域包就 new 一次本类，并回调 {@link #onPackageLoaded}。
 *
 * <p>为什么用 {@code onPackageLoaded} 而不是 {@code onPackageReady}：
 * 目标 App 的 {@code MyApp.attachBaseContext} 早期就会读 {@code UserMgr} 单例、
 * 初始化 {@code UserInfo}。等 {@code onPackageReady}（Application 实例化之后）才 Hook 就晚了，
 * 首次启动那一次判权已经跑完，会残留"第一次进是 VIP，重启后又不是"的诡异状态。
 * {@code onPackageLoaded} 在默认 ClassLoader 就绪、AppComponentFactory 实例化之前，
 * 是能给 {@code <clinit>} 和构造器排队的最后一个时点。
 *
 * <p>进程模型：{@code MyNativeActivity1..N} 各自运行在 {@code :instanceN}。
 * LSPosed 的作用域是应用级的，子进程同样会加载本模块，所以 {@link StateHooks} 里的
 * {@code UserInfo} 分支会在每个实例进程里各跑一遍——这是符合预期的，
 * 因为 {@code UserInfo} 本来就是每进程一个单例。
 */
public class VpgModule extends XposedModule {

    private static final String LOG_TAG = Logs.TAG;

    /** 只在目标包及其子进程里工作。 */
    private static final String TARGET_PKG = Target.PKG;

    /**
     * 最小模式：只装 VIP 破解（用户态与权益材料），其余各层全部不装。
     *
     * <p>用途是隔离变量。现在虚拟机在本机「能启动、能渲染、时钟在走，但触摸进不去」，
     * Android 7 和 Android 12 两个实例表现一致，说明跟具体 ROM 无关。
     * 要判定是不是我们某一层 hook 把输入或运行时搞坏，就把其余各层都关掉：
     * 只留 StateHooks。输入若恢复正常，再逐层往回加，一次定位一层。
     *
     * <p>关掉的代价：断网层失效（会联网上报）、ROM 清单不本地化、配置劫持失效、弹窗不拦。
     * VIP 与权益仍生效，所以照样能开 1200_64 实例。
     */
    private static final boolean MINIMAL_MODE = true;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        Logs.attach(this);
        Logs.i("模块已载入进程: " + param.getProcessName()
                + " (systemServer=" + param.isSystemServer() + ")");
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        Logs.attach(this);

        String pkg = param.getPackageName();
        if (!TARGET_PKG.equals(pkg)) {
            // 非目标包直接摘掉，不再收后续生命周期回调，省掉无谓开销。
            Logs.i("跳过非目标包: " + pkg);
            tryDetach();
            return;
        }

        // minSdk 26，API 29 以下没有 getDefaultClassLoader，用 ApplicationInfo 反查。
        ClassLoader cl;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cl = param.getDefaultClassLoader();
        } else {
            cl = VpgModule.class.getClassLoader();
        }
        if (cl == null) {
            Logs.w("拿不到 ClassLoader，放弃");
            return;
        }

        String proc = currentProcessName();
        // 只给宿主自己的进程装 Hook。
        // 关键：虚拟机的内部 Android 进程名形如 titan_1_64_443:system_server，
        // 它们虽然 UID 和包名与宿主相同（所以 LSPosed 会注入），但跑的是 VM 自己的
        // Android 框架。往这里装 InetAddress 的拦截会把 VM 内部系统的 DNS 解析全部
        // 掐死，system_server 起不来 → 实例启动卡死、点什么都没反应。
        // 读不到进程名时不能当成"非宿主"处理，否则主进程会连带失效，
        // 整个模块静默不生效。宁可放行，让后面的 Hook 自己容错。
        if (proc != null && !isHostProcess(proc)) {
            Logs.i("跳过虚拟机内部进程: " + proc);
            tryDetach();
            return;
        }
        Logs.i("装载目标包 pkg=" + pkg + " proc=" + proc + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + "/" + getFrameworkVersion());

        try {
            if (MINIMAL_MODE) {
                // 隔离模式：只要 VIP 破解，其余各层一律不装。
                // StateHooks 是权益的唯一来源，少了它连实例都开不起来。
                StateHooks.install(this, cl);
                // UserStateHooks 管住 logout/processMaterial 这类"会把状态改回去"的路径，
                // 属于同一层，最小模式也必须装，否则重启一次权益就又没了。
                UserStateHooks.install(this, cl);
                // 排障埋点：只读记录触摸链路各环节（不改变行为），定位输入断点。
                TouchDiagHooks.install(this, cl);
                Logs.i("最小模式：StateHooks + UserStateHooks（VIP 破解）+ TouchDiagHooks（排障），其余各层已跳过");
                return;
            }
            // 0) 取证埋点最先装：后面的 Hook 自己也要写日志，得先有落盘出口。
            //    只读不写，装失败也只是少日志，不影响下面的解锁逻辑。
            DumpHooks.install(this, cl);
            // 1) 断网层：拦官方域 + 上报域 + 第三方 SDK 采集端。
            //    放在 StateHooks 之前，因为 UserMgr 初始化时就会尝试联网，
            //    晚一步就会让首批上报先溜出去。
            NetworkHooks.install(this, cl);
            // 2) ROM 清单本地化：断网后宿主取不到 update.xml，改从本地文件生成。
            //    必须在 NetworkHooks 之后装——它兜的正是断网造成的清单缺失。
            LocalManifestHooks.install(this, cl);
            // 3) 用户态与权益材料：所有进程都要装。
            StateHooks.install(this, cl);
            // 3.1) 生命周期闸：logout / processMaterial / loginOnline 会把状态改回去，
            //      必须紧跟 StateHooks，否则首次注入有效、刷新一次就失效。
            UserStateHooks.install(this, cl);
            // 4) 功能开关：ConfigMgr 的静态 getter，加上并发拦截弹窗。
            FeatureHooks.install(this, cl);
            // 5) 广告与强制更新：只在主进程装一次即可（广告/更新都跑在主进程）。
            if (!isInstanceProcess(proc)) {
                AdUpdateHooks.install(this, cl);
                // 6) UI 收尾：只影响主进程的个人中心/会员中心。
                UiHooks.install(this, cl);
            }
            Logs.i("全部 Hook 装载完成");
        } catch (Throwable t) {
            Logs.e("装载 Hook 时异常（模块已降级为不生效，不影响宿主启动）", t);
        }
    }

    /**
     * 是否为宿主自己的进程。
     * <p>宿主进程只有两种形态：{@code com.vphonegaga.titan}（主进程）和
     * {@code com.vphonegaga.titan:xxx}（{@code :instance1}、{@code :push} 等子进程）。
     * <p>而虚拟机内部的 Android 进程名是 {@code titan_1_64_443:system_server} 这种
     * 以 {@code titan_} 开头的命名，跑的是 VM 自己的框架，不能装 Hook——
     * 装了会把 VM 内部系统的 DNS 掐死，导致实例启动卡死。
     */
    private static boolean isHostProcess(String name) {
        if (name == null) return false;
        return name.equals(TARGET_PKG) || name.startsWith(TARGET_PKG + ":");
    }

    /** 进程名形如 {@code com.vphonegaga.titan:instance3}。 */
    private static boolean isInstanceProcess(String name) {
        return name != null && name.contains(":instance");
    }

    /**
     * {@code detach()} 是 API 102 才有的方法。目标模块声明 minApiVersion=101，
     * 装在只支持 101 的框架上时直接调会 NoSuchMethodError。反射兜一层。
     */
    private void tryDetach() {
        try {
            java.lang.reflect.Method m =
                    XposedModule.class.getMethod("detach");
            m.invoke(this);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 读 /proc/self/cmdline 拿进程名。
     * {@code ModuleLoadedParam.getProcessName()} 在 API 102 才有，
     * 而 onPackageLoaded 的 param 不带进程名，这里自己读一次。
     */
    private static String currentProcessName() {
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/cmdline"));
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = r.read()) > 0) sb.append((char) c);
            String s = sb.toString().trim();
            return s.isEmpty() ? LOG_TAG : s;
        } catch (Throwable t) {
            return "unknown";
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
