package com.deva.vpgcrack.hooks;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Environment;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

import com.deva.vpgcrack.LogFile;
import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;

import io.github.libxposed.api.XposedInterface;

/**
 * 让 ROM 清单改从本地文件生成，从而完全不需要联网。
 *
 * <p>为什么需要这一层：断网层拦住 {@code web.gsxnj.cn} 之后，宿主拿不到
 * {@code update/update.xml}，`DownloadRomWorker` 就会置
 * {@code STATUS_DOWNLOAD_XML_FAILED}，界面提示"请检查网络连接"。
 * 而清单是必须的——客户端要从里面读 {@code filename}、{@code filemd5}、
 * {@code uncompressedSize} 才能拼出落地路径、才能校验本地文件。
 *
 * <p>解法不是放行域名（那会破坏断网），而是把清单的来源换掉：
 * 扫描 {@code files/Download/} 里已经存在的 ROM，就地算出 md5 / crc32 / 大小，
 * 拼成和服务端格式一致的 XML，直接喂给宿主的解析器。
 * 原方法一行不改，`startDownload` 的流程、状态机、回调全部照旧，
 * 只是"清单从网上下"变成"清单从本地算"。
 *
 * <p>Hook 点是 {@code XmlUtil.parseXml(String url, ParseEventListener)}：
 * 它的第一个参数就是清单地址，判断命中后改调
 * {@code parseXml(InputStream, ParseEventListener)}，复用它自己的解析逻辑，
 * 不重复实现 XML 解析。
 */
public final class LocalManifestHooks {

    /** 从文件名里抠出档位：androidfs_1200_64.7z / VPhoneGaGa_5.2.7_7152_androidfs_1200_64.7z */
    private static final Pattern ROM_NAME = Pattern.compile(
            "androidfs_(\\d+)_(32|64)\\.7z$", Pattern.CASE_INSENSITIVE);

    /** 算过的文件记下来，避免每次取清单都重算几百 MB 的摘要。 */
    private static final Map<String, Digest> CACHE = new HashMap<>();

    /** 空配置：广告/实验配置拿不到时用它顶上，让解析器正常走完但零条目。 */
    private static final String EMPTY_CONFIG =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<root>\n</root>\n";

    private LocalManifestHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        Class<?> xmlUtil = Refl.cls(cl, Target.C_XML_UTIL);
        Class<?> listener = Refl.cls(cl, Target.C_XML_LISTENER);
        if (xmlUtil == null || listener == null) {
            Logs.w("LocalManifestHooks: 缺 XmlUtil 或 ParseEventListener，跳过");
            return;
        }

        Method parseUrl = find(xmlUtil, String.class, listener);
        Method parseStream = find(xmlUtil, InputStream.class, listener);
        if (parseUrl == null || parseStream == null) {
            Logs.w("LocalManifestHooks: 未找到 parseXml 的两个重载，跳过");
            return;
        }
        try {
            parseUrl.setAccessible(true);
            parseStream.setAccessible(true);
        } catch (Throwable ignored) {
        }

        final Method streamMethod = parseStream;
        try {
            xp.hook(parseUrl)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("local_manifest")
                    .intercept(chain -> {
                        Object a0 = chain.getArg(0);
                        Object a1 = chain.getArg(1);
                        String url = a0 instanceof String ? (String) a0 : null;
                        String xml = null;
                        String why = null;
                        if (url != null && url.contains("update.xml")) {
                            why = "清单";
                            try {
                                xml = buildManifest();
                            } catch (Throwable t) {
                                Logs.e("LocalManifestHooks: 生成本地清单失败", t);
                            }
                        } else if (url != null && url.contains("vphone-config/")) {
                            // 广告/实验配置：断网后拿不到，给个空壳。
                            // AdsModule.startWork 已在 NetworkHooks 里掐掉，
                            // 这里兜的是 StartActivity 等其它调用点。
                            why = "配置";
                            xml = EMPTY_CONFIG;
                        }
                        if (xml != null) {
                            try {
                                Logs.i("LocalManifestHooks: 用本地" + why + "替代 " + url);
                                streamMethod.invoke(null,
                                        new ByteArrayInputStream(xml.getBytes("UTF-8")), a1);
                                return null;
                            } catch (Throwable t) {
                                // 本地这条路过不去时退回原逻辑。原请求会被断网层拦住，
                                // 但那是宿主本来就要处理的"没网"，比抛异常安全。
                                Logs.e("LocalManifestHooks: 注入本地" + why + "失败，放行原请求", t);
                            }
                        } else if (url != null && url.contains("update.xml")) {
                            Logs.i("LocalManifestHooks: 本地没有可用 ROM，放行原请求");
                        }
                        return chain.proceed();
                    });
            Logs.i("LocalManifestHooks: 已挂 XmlUtil.parseXml(String, listener)");
        } catch (Throwable t) {
            Logs.e("LocalManifestHooks: hook parseXml 失败", t);
        }
    }

    private static Method find(Class<?> c, Class<?> p0, Class<?> p1) {
        for (Method m : c.getDeclaredMethods()) {
            if (!"parseXml".equals(m.getName())) continue;
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length == 2 && ps[0] == p0 && ps[1] == p1) return m;
        }
        return null;
    }

    // ---------------- 清单构造 ----------------

    /**
     * 扫描落地目录里已有的 ROM，拼成服务端同格式的 XML。
     * <p>返回 null 表示本地一个都没有，此时不该拦原请求。
     */
    private static String buildManifest() {
        Context ctx = LogFile.context();
        if (ctx == null) return null;

        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null || !dir.isDirectory()) return null;

        String versionName = "0";
        long versionCode = 0;
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            versionName = pi.versionName;
            versionCode = pi.versionCode;
        } catch (Throwable ignored) {
        }

        File[] files = dir.listFiles();
        if (files == null) return null;

        StringBuilder sb = new StringBuilder(512);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<root>\n");
        int n = 0;
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            Matcher m = ROM_NAME.matcher(name);
            if (!m.find()) continue;

            Digest d = digestOf(f);
            if (d == null) continue;

            String ver = m.group(1);
            boolean is64 = "64".equals(m.group(2));
            // url 里带 & 的必须转义成 &amp;，否则 XML 解析会在实体处断掉。
            String dlUrl = "https://user.gsxnj.cn/api/rom/download.php?rom=" + ver
                    + (is64 ? "_64" : "_32") + "&amp;md5=" + d.md5;

            sb.append("<item type=\"rom\">\n<rom version_name=\"").append(xmlEscape(versionName))
                    .append("\" version_code=\"").append(versionCode)
                    .append("\" version=\"").append(ver)
                    .append("\" is64bit=\"").append(is64 ? 1 : 0)
                    .append("\" crc32=\"").append(d.crc32)
                    .append("\" uncompressedSize=\"").append(d.size)
                    .append("\" filename=\"").append(xmlEscape(name))
                    .append("\" filemd5=\"").append(d.md5)
                    .append("\" url=\"").append(dlUrl)
                    .append("\" jmpUrl=\"\" />\n</item>\n");
            n++;
        }
        if (n == 0) return null;
        sb.append("</root>\n");
        Logs.i("LocalManifestHooks: 本地清单含 " + n + " 条 ROM");
        return sb.toString();
    }

    private static String xmlEscape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** 一次遍历同时算 md5 和 crc32，避免把几百 MB 读两遍。 */
    private static Digest digestOf(File f) {
        String key = f.getAbsolutePath() + ":" + f.length() + ":" + f.lastModified();
        synchronized (CACHE) {
            Digest hit = CACHE.get(key);
            if (hit != null) return hit;
        }
        FileInputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            CRC32 crc = new CRC32();
            in = new FileInputStream(f);
            byte[] buf = new byte[64 * 1024];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                crc.update(buf, 0, n);
                total += n;
            }
            Digest d = new Digest();
            d.md5 = toHex(md.digest());
            d.crc32 = Long.toHexString(crc.getValue() & 0xFFFFFFFFL);
            d.size = total;
            if (d.size != f.length()) {
                Logs.w("LocalManifestHooks: " + f.getName() + " 读取 " + d.size
                        + " 与 length " + f.length() + " 不一致，跳过");
                return null;
            }
            synchronized (CACHE) {
                CACHE.put(key, d);
            }
            Logs.i("LocalManifestHooks: " + f.getName() + " md5=" + d.md5
                    + " crc32=" + d.crc32 + " size=" + d.size);
            return d;
        } catch (Throwable t) {
            Logs.e("LocalManifestHooks: 计算摘要失败 " + f.getName(), t);
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format(Locale.US, "%02x", x));
        }
        return sb.toString();
    }

    private static final class Digest {
        String md5;
        String crc32;
        long size;
    }
}
