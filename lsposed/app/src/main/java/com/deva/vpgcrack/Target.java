package com.deva.vpgcrack;

/**
 * 目标包的所有常量与反射用的名字集中在这里。
 * 所有类名/方法签名都来自对 com.vphonegaga.titan_arm64_5.3.2.apk 的静态取证
 * （见 work/破解方案_理论.md 与 work/付费体系逆向分析.md），不要在运行期"猜"。
 */
public final class Target {

    /** 目标包名。 */
    public static final String PKG = "com.vphonegaga.titan";

    // ---- 类名 ----
    public static final String C_MY_APP = "com.vphonegaga.titan.MyApp";
    public static final String C_USER = "com.vphonegaga.titan.user.User";
    public static final String C_USER_BUILDER = "com.vphonegaga.titan.user.User$Builder";
    public static final String C_USER_MGR = "com.vphonegaga.titan.user.UserMgr";
    public static final String C_USER_INFO = "com.vphonegaga.titan.user.UserInfo";
    public static final String C_MATERIAL = "com.vphonegaga.titan.personalcenter.beans.MaterialBean$Material";
    public static final String C_MNA = "com.vphonegaga.titan.MyNativeActivity";
    public static final String C_AD_HELPER = "com.vphonegaga.titan.ads.ADHelper";
    public static final String C_AD_CB = "com.vphonegaga.titan.ads.IADLoadCallback";
    public static final String C_UPDATE = "com.vphonegaga.titan.module.update.AppUpdateModule";
    public static final String C_CONFIG_MGR = "com.vphonegaga.titan.roles.ConfigMgr";

    // ---- User 字段 / 方法 ----
    public static final String F_USER_IS_VIP = "isVip";
    public static final String M_IS_VIP = "isVip";
    public static final String M_SET_VIP = "setVip";

    // ---- UserMgr 字段 / 方法 ----
    public static final String F_UM_LOGIN_STATE = "loginState";
    public static final String F_UM_USER = "user";
    public static final String F_UM_VIP_MATERIAL = "vipMaterial";
    public static final String M_UM_GET_INSTANCE = "getInstance";
    public static final String M_UM_GET_USER = "getUser";
    public static final String M_UM_IS_LOGIN = "isLogin";
    public static final String M_UM_LOGOUT = "logout";
    public static final String M_UM_PROCESS_MATERIAL = "processMaterial";
    public static final String M_UM_LOGIN_ONLINE = "loginOnline";
    public static final String M_UM_UPDATE_USER_ONLINE = "updateUserOnline";
    public static final String M_UM_GET_VIP_EXPIRED_TIME = "getVipExpiredTime";
    public static final String M_UM_GET_VIP_MATERIAL = "getVipMaterial";
    public static final String M_UM_IS_TEST_VIP_LOGIN = "isTestVipLogin";
    public static final String M_UM_IS_UPDATE_USER_NEEDED = "isUpdateUserNeeded";

    // ---- UserInfo 字段 / 方法 ----
    public static final String F_UI_LOGIN_STATE = "loginState";
    public static final String F_UI_USER = "user";
    public static final String M_UI_GET_INSTANCE = "getInstance";
    public static final String M_UI_INITIALIZE = "initialize";
    public static final String M_UI_IS_LOGIN = "isLogin";
    public static final String M_UI_ON_USER_LOGIN = "onUserLogin";
    /** 主进程 UserStatusEvent(101) 经 Binder 传进来时调用，会把 loginState 与 7 份材料清掉。 */
    public static final String M_UI_ON_USER_LOGOUT = "onUserLogout";

    /** UserInfo 里 7 个 Material 字段（id 1..7），顺序即 MaterialBean 的 id。 */
    public static final String[] UI_MATERIAL_FIELDS = {
            "rootMaterial",          // id 1  super_root   （本地权益，不需要服务端发料）
            "vulkanMaterial",        // id 2  vulkan
            "magiskMaterial",        // id 3  magisk
            "android10Material",     // id 4  android10
            "tabletModeMaterial",    // id 5  tablet
            "only64bitRomMaterial",  // id 6  64_bit_only
            "customRootMaterial",    // id 7  custom_root
    };

    // ---- Material 字段 / 方法 ----
    public static final String F_M_ENABLE = "enable";
    public static final String F_M_ERROR_CODE = "errorCode";
    public static final String F_M_STATUS = "status";
    public static final String F_M_EXPIRED_TIME = "expired_time";
    public static final String F_M_EXPIRED_TEXT = "expiredTimeText";
    public static final String F_M_LOCAL_DEFAULT_ENABLE = "localDefaultEnable";
    public static final String M_M_GET_ERROR_CODE = "getErrorCode";
    public static final String M_M_GET_STATUS = "getStatus";
    public static final String M_M_GET_EXPIRED_TIME = "getExpired_time";
    public static final String M_M_SET_STATUS = "setStatus";
    public static final String M_M_SET_ERROR_CODE = "setErrorCode";
    public static final String M_M_SET_EXPIRED_TIME = "setExpired_time";

    /** 契约里"永久"的判定基准：2100-01-01 00:00:00（秒）。 */
    public static final long FOREVER_SECONDS = 4102416000L;

    // ---- VPhoneManager ----
    // 并发闸门不单独 Hook：VPhoneManager.startInstance 里 `if-nez v11` 的 v11 就是
    // UserMgr.getUser().isVip()，靠 User.isVip() 恒真即可让该分支永不成立。

    // ---- HomePageSingleInstanceHolder ----
    public static final String C_HOLDER_SINGLE = "com.vphonegaga.titan.homepage.HomePageSingleInstanceHolder";
    public static final String C_HOLDER_MULTI = "com.vphonegaga.titan.homepage.HomePageMultiInstanceHolder";
    public static final String M_HOLDER_POP_VIP = "popVipRequiredDialog";
    public static final String M_HOLDER_POP_LOGIN_REQUIRED = "popLoginRequiredDialog";

    // ---- RomManager ----
    public static final String C_ROM_MANAGER = "com.vphonegaga.titan.module.RomManager";

    // ---- RomVersionReqManager ----
    // doStartInstance 的第一道闸：isStartAllowed(romVersion) 为 false 就只弹
    // "ROM 版本过低"Toast(2131887847) 并拒绝启动。断网后清单拿不到，本地旧值会误拦。
    public static final String C_ROM_VERSION_REQ_MANAGER = "com.vphonegaga.titan.module.RomVersionReqManager";
    public static final String M_ROM_IS_START_ALLOWED = "isStartAllowed";

    // ---- MyNativeActivity ----
    public static final String M_MNA_POP_VIP_DIALOG = "popRequireVIPDialog";
    public static final String M_MNA_POP_VIP_DIALOG_CUSTOM = "popRequireVIPDialogCustom";
    public static final String M_MNA_CHECK_ENABLE_USER_FEATURE = "checkEnableUserFeature";

    // ---- ADHelper ----
    public static final String M_AD_LOAD_START = "loadStartAd";
    public static final String M_AD_LOAD_SPLASH = "loadSplashAd";
    public static final String M_AD_LOAD_LAUNCHER = "loadLauncherAD";
    public static final String M_AD_ON_LOAD_RESULT = "onADLoadResult";

    // ---- AppUpdateModule ----
    public static final String M_UPD_ASYNC = "asyncCheckUpdate";
    public static final String M_UPD_SYNC = "syncCheckUpdate";

    // ---- MyApp ----
    /** Application 生命周期里最早拿到 Context 的位置，日志落盘靠它。 */
    public static final String M_APP_ATTACH_BASE_CONTEXT = "attachBaseContext";

    // ---- ROM 下载链（全部在 classes4.dex） ----
    public static final String C_ROM_SERVICE = "com.vphonegaga.titan.RomDownloadService";
    public static final String C_ROM_WORKER = "com.vphonegaga.titan.RomDownloadService$DownloadRomWorker";
    public static final String C_ROM_HELPER = "com.vphonegaga.titan.RomDownloadHelper";

    // ---- 断网层：第三方 SDK 初始化入口 ----
    /** 友盟总闸，analytics/socialize/crash/umzid 全从这一个 init 起。 */
    public static final String C_UM_CONFIG = "com.umeng.commonsdk.UMConfigure";
    /** 宿主自己的友盟包装层，init() 里调 UMConfigure.init。 */
    public static final String C_UM_HELPER = "com.vphonegaga.titan.personalcenter.UMHelper";
    /** 广告模块，startWork() 会去拉 vphone-config/ads.xml，拿不到会拖住实例启动。 */
    public static final String C_ADS_MODULE = "com.vphonegaga.titan.module.ads.AdsModule";

    // ---- ROM 清单本地化 ----
    /** 宿主的 XML 工具类，parseXml(String, listener) 的 String 就是清单地址。 */
    public static final String C_XML_UTIL = "com.common.utils.XmlUtil";
    public static final String C_XML_LISTENER = "com.common.utils.XmlUtil$ParseEventListener";

    private Target() {
    }
}
