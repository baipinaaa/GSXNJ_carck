package com.deva.vpgcrack.hooks;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;

import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.Target;

import io.github.libxposed.api.XposedInterface;

/**
 * 断网层：把宿主与官方服务器、以及第三方统计 SDK 的连接全部掐掉。
 *
 * <p>为什么选 DNS 而不是逐个 Hook OkHttp：宿主的网络栈不统一——ROM 下载走 OkHttp，
 * 上报走 Retrofit（底层还是 OkHttp），分享走友盟自己的通道，还有 {@code HttpURLConnection}
 * 和 WebView。逐个拦截要覆盖十几处，漏一个就白做。而**所有**域名请求最终都要经过
 * {@link InetAddress} 解析，在这里拦一次就够，且异常类型是标准的
 * {@link UnknownHostException}，宿主本来就要处理"网络不可用"，不会因为异常类型陌生而崩溃。
 *
 * <p>三道网按你的要求分开：
 * <ol>
 *   <li>{@link #BLOCK_OFFICIAL} —— 阻断 gsxnj.cn / vphoneos.com / vphoneosapp.com 全域。
 *       这三个域承载登录、更新检查、ROM 下载、分享落地页，掐掉之后宿主与官方彻底失联。</li>
 *   <li>{@link #BLOCK_REPORT} —— 两个上报域单独列出。它们本来就是 gsxnj 的子域，
 *       被第 1 条覆盖；单独记一份是因为排查时要能一眼看出"这条是上报被拦"还是"普通业务被拦"，
 *       两者在日志里混在一起就没法判断宿主到底还在往外发什么。</li>
 *   <li>{@link #BLOCK_THIRD_PARTY} —— 第三方 SDK 的采集/上报端点。</li>
 * </ol>
 *
 * <p>为什么不直接 Hook {@code OkHttpClient}：宿主把 OkHttp 混淆进了
 * {@code com.vphonegaga.titan.d}，类名不稳定，版本一升就失效；DNS 层用的是
 * JDK 固定接口，不会变。
 */
public final class NetworkHooks {

    /**
     * DNS 拦截总开关。
     *
     * <p>已确认为非根因（关掉后虚拟机照样冻结），恢复开启。
     * <p>原诊断说明：虚拟机的 Android 12 实例启动到 zygote64 之后 system_server 起不来，
     * 而模块里唯一可能影响它的就是这层 DNS 拦截（VM 启动可能要向 CDN 取运行期资源）。
     * 先关掉它，把变量隔离掉——SDK 禁用在初始化处做，不依赖 DNS，
     * 所以关掉这一层照样不会上报。
     *
     * <p>确认根因后再决定是恢复、还是改成只拦指定域名并放行 CDN。
     */
    public static final boolean DNS_BLOCK_ENABLED = true;

    /**
     * 官方域名：整域阻断（含所有子域）。
     * <p>com.vphonegaga.titan 的业务全部挂在这三个域下，掐掉即"离线模式"。
     */
    private static final String[] BLOCK_OFFICIAL = {
            "gsxnj.cn",
            "vphoneos.com",
            "vphoneosapp.com",
    };

    /**
     * 两个上报域，单独标注。
     * <p>{@code report} 是行为埋点（{@code VPhoneGaGaNetworkReportConfig}），
     * {@code report-log} 是日志回传（{@code VPhoneGaGaNetworkUploadConfig}）。
     */
    private static final String[] BLOCK_REPORT = {
            "report.gsxnj.cn",
            "report-log.gsxnj.cn",
    };

    /**
     * 第三方 SDK 的采集/上报端点。
     * <p>只列"纯采集"的域，不列功能域：比如微信的 {@code open.weixin.qq.com}
     * 是分享登录用的，拦了会让分享直接报错；而 {@code *.umeng.com} 全是埋点，拦了没副作用。
     */
    private static final String[] BLOCK_THIRD_PARTY = {
            // 友盟统计 / 崩溃 / 推送
            "umeng.com",
            "umengcloud.com",
            "umengcloud.net",
            "uyunad.com",
            "umeng.co",
            "umengx.com",
            "umengmessage.com",
            // Facebook SDK
            "facebook.com",
            "fbcdn.net",
            "facebook.net",
            // 常见归因/广告回调
            "appsflyer.com",
            "adjust.com",
            "branch.io",
    };

    private NetworkHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        if (DNS_BLOCK_ENABLED) {
            installInetAddress(xp);
        } else {
            Logs.i("NetworkHooks: DNS 拦截已关闭（诊断模式），SDK 仍不初始化");
        }
        installSdkInit(xp, cl);
        Logs.i("NetworkHooks: 断网层装载完成");
    }

    // ---------------- DNS 层 ----------------

    /**
     * Hook {@link InetAddress} 的三个解析入口。
     * <p>{@code getAllByName} 是主力（OkHttp 的 SYSTEM Dns 就走它），
     * {@code getByName} 是单地址版本，{@code getAllByName(host, reqAddr)} 带源地址绑定。
     * 三个都要拦，少一个就有绕过的口子。
     */
    private static void installInetAddress(XposedInterface xp) {
        hookResolve(xp, "getAllByName", String.class);
        hookResolve(xp, "getByName", String.class);
        hookResolve(xp, "getAllByName", String.class, InetAddress.class);
    }

    private static void hookResolve(XposedInterface xp, String name, Class<?>... params) {
        java.lang.reflect.Method m;
        try {
            m = InetAddress.class.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            // getAllByName(String, InetAddress) 在部分 Android 版本上没有这个重载。
            // 缺一个重载不影响拦截效果（主力是 getAllByName(String)），
            // 但也不该每次启动都报一条 ERROR，降成 INFO 说明一声即可。
            Logs.i("NetworkHooks: 本机没有 InetAddress." + name + "(" + params.length + "参)，跳过");
            return;
        }
        try {
            xp.hook(m)
                    // 这里**必须**用 PASSTHROUGH，不能用 PROTECTIVE。
                    // PROTECTIVE 的语义是"hooker 抛的异常被吞掉，然后当作没有 hook 继续执行"，
                    // 那样我们主动抛的 UnknownHostException 会被框架吃掉，DNS 照常解析，
                    // 日志还照样打印"已拦截"——变成假拦截。PASSTHROUGH 才把异常送到调用方。
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .setId("net_dns_" + name)
                    .intercept(chain -> {
                        String host = null;
                        String why = null;
                        try {
                            Object a0 = chain.getArg(0);
                            if (a0 instanceof String) host = (String) a0;
                            why = reasonToBlock(host);
                        } catch (Throwable t) {
                            // 判断逻辑本身出错：退化成"不拦"，把控制权还给宿主。
                            // 绝不能让埋点的 bug 变成宿主的崩溃。
                            Logs.e("NetworkHooks: 域名判断异常，放行 " + host, t);
                            return chain.proceed();
                        }
                        if (why != null) {
                            // 用例：把域名当作"不存在"。宿主对 UnknownHostException 的处理
                            // 是现成的（无网提示、重试、降级），比抛 RuntimeException 安全。
                            Logs.i("NetworkHooks: 拦截 DNS " + host + " [" + why + "]");
                            throw new UnknownHostException(
                                    host + " blocked by vpgcrack(" + why + ")");
                        }
                        return chain.proceed();
                    });
            Logs.i("NetworkHooks: 已挂 InetAddress." + name + "(" + params.length + "参)");
        } catch (Throwable t) {
            Logs.e("NetworkHooks: hook InetAddress." + name + " 失败", t);
        }
    }

    /**
     * 判断某个主机名是否该被拦，返回命中原因（用于日志），不拦则返回 null。
     * <p>匹配规则是"等于该域"或"以 .该域 结尾"，避免把 {@code notgsxnj.cn}
     * 这种同名尾巴的域误伤，也避免 {@code gsxnj.cn.evil.com} 被放过。
     */
    private static String reasonToBlock(String host) {
        if (host == null || host.isEmpty()) return null;
        String h = host.toLowerCase(Locale.US);
        // 去掉可能带的尾部点（FQDN 写法 a.b.c.），否则 endsWith 判断会漏。
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);

        // 先判上报域：它属于官方域的子集，先判才能在日志里区分出"上报"这个原因。
        if (matches(h, BLOCK_REPORT)) return "report";
        if (matches(h, BLOCK_OFFICIAL)) return "official";
        if (matches(h, BLOCK_THIRD_PARTY)) return "sdk";
        return null;
    }

    private static boolean matches(String host, String[] domains) {
        for (String d : domains) {
            if (host.equals(d) || host.endsWith("." + d)) return true;
        }
        return false;
    }

    // ---------------- 第三方 SDK 初始化 ----------------

    /**
     * 在初始化处把埋点 SDK 掐死，比只拦域名更彻底：
     * 域名拦截只能阻止"发出去"，SDK 仍会在本地跑采集、存 SP、起后台服务、耗电。
     * 初始化直接返回，这些全部不发生。
     */
    private static void installSdkInit(XposedInterface xp, ClassLoader cl) {
        // 友盟总初始化。它是 UMHelper.init() 里唯一的总闸，掐掉后
        // analytics / socialize / crash / umzid 全都不会起来。
        blockVoid(xp, cl, Target.C_UM_CONFIG, "init", "sdk_umeng_init");

        // 宿主自己的友盟包装层，双保险：即便有人绕过 UMConfigure 直接调这里也拦住。
        blockVoid(xp, cl, Target.C_UM_HELPER, "preInit", "sdk_um_preinit");
        blockVoid(xp, cl, Target.C_UM_HELPER, "init", "sdk_um_init");

        // 广告模块的启动。它会经 VPhoneInstance.requestAdsData 去拉
        // web.gsxnj.cn/vphone-config/ads.xml，而这个域已经被断网层拦掉，
        // 调用方（VPhoneInstance.start）又没有 try/catch，拿不到配置就会拖住
        // 实例启动——表现就是进了虚拟机点什么都没反应。
        // 广告本来就要禁，直接把入口掐掉，连请求都不会发出。
        blockVoid(xp, cl, Target.C_ADS_MODULE, "startWork", "sdk_ads_start");
    }

    /** 把某个 void 方法整体跳过（不执行原方法，直接返回）。 */
    private static void blockVoid(XposedInterface xp, ClassLoader cl, String className,
                                  String methodName, String id) {
        Class<?> c = com.deva.vpgcrack.Refl.cls(cl, className);
        if (c == null) {
            Logs.w("NetworkHooks: 缺类 " + className + "，跳过 " + methodName);
            return;
        }
        for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(methodName)) continue;
            try {
                m.setAccessible(true);
                xp.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId(id)
                        .intercept(chain -> {
                            // 不 proceed：原方法一行都不执行。
                            Logs.i("NetworkHooks: 已阻止 " + className + "." + methodName + "()");
                            return null;
                        });
                Logs.i("NetworkHooks: 已挂 " + className + "." + methodName + " (阻止执行)");
                return;
            } catch (Throwable t) {
                Logs.e("NetworkHooks: hook " + className + "." + methodName + " 失败", t);
            }
        }
        Logs.w("NetworkHooks: 未找到 " + className + "." + methodName);
    }
}
