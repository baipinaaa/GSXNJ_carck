# VPhoneGaGa 解锁模块（LSPosed / libxposed API 102）

针对 `com.vphonegaga.titan` 5.3.2（versionCode 7187，arm64-v8a）的运行时补丁模块。
**不修改 APK、不重签名、不重打包** —— 全部逻辑在目标进程内以 Hook 形式注入。

## 为什么走 LSPosed 而不是改包

改包路线（dex 补丁 + 重签名）已经验证过可行，但有三个硬伤：

1. 重签名会改变签名摘要，任何以 `PackageManager.getPackageInfo(GET_SIGNATURES)` 为依据的逻辑都会失配。已确认 titan 自身类零引用 `signatures`，但这是"当前版本恰好没有"，升级即可能变。
2. 需要重打 `classes4.dex` 再回填 zip 并 `zipalign` + `apksigner`，一步错就安装失败，且没法增量调试。
3. 一旦想回滚，只能重装原包 —— 而重装会清数据目录，虚拟机镜像全丢。

LSPosed 路线把改动限制在"进程内存里的字段值"，随时关掉模块即恢复原状，虚拟机和存档不受影响。

## 目录结构

```
lsposed/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
└── app/
    ├── build.gradle.kts
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/deva/vpgcrack/
        │   ├── VpgModule.java          ← 入口，onPackageLoaded 里分发
        │   ├── Target.java             ← 全部类名/方法名/字段名常量
        │   ├── Refl.java               ← 反射工具，失败一律返回 null
        │   ├── Logs.java               ← 双通道日志（logcat + LSPosed 日志页）
        │   ├── MaterialForge.java      ← 把 Material 字段改成"永久有效"
        │   ├── MaterialFactory.java    ← 用 App 自己的 Builder 造 Material
        │   ├── UserAssembler.java      ← 主进程 UserMgr / User 装配
        │   ├── UserInfoAssembler.java  ← 实例进程 UserInfo 装配
        │   └── hooks/
        │       ├── StateHooks.java      ← 用户态 + 材料 + 判权闸门
        │       ├── UserStateHooks.java  ← 生命周期：logout/processMaterial/登录闸门
        │       ├── FeatureHooks.java   ← ConfigMgr 开关 + 并发 + RomManager 能力门
        │       ├── AdUpdateHooks.java  ← 启动广告 + 强制更新
        │       └── UiHooks.java        ← 个人中心/会员中心的空数据兜底
        └── resources/META-INF/xposed/
            ├── java_init.list          ← 声明入口类
            ├── module.prop             ← 模块元信息
            └── scope.list              ← 默认作用域
```

## 编译

```bash
cd lsposed
./gradlew :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

要求 JDK 17、Android SDK 36、AGP 9.2.1（与 `E:\a\api-master` 对齐）。
`io.github.libxposed:api:102.0.0` 是 `compileOnly`，**不会打进 APK** —— 运行期由 LSPosed 提供。
如果本机没有该依赖，把 `E:\a\api-master` 作为 composite build 或先 `./gradlew publishToMavenLocal` 到本地仓库。

## 安装与启用

```bash
adb install -r app-release.apk
# LSPosed 管理器 → 模块 → 勾选"VPhoneGaGa 解锁" → 作用域勾选 VPhoneGaGa → 强制停止 App → 重新打开
```

首次启用后**必须**把 VPhoneGaGa 从最近任务里划掉（`adb shell am force-stop com.vphonegaga.titan`），
否则主进程里已经跑过的 `UserMgr` 单例不会被重新装配。

## 判权闭环与对应 Hook

目标 App 的判权完全在 Java 层，服务端只做一件事：用 RSA 把 `MaterialBean` 权益表加密下发。
取证结论是 `KMATERIA` 恒为空字符串（`UserMgr.smali:121`、`UserInfo.smali:103` 都赋 `""`，
全包无 setter），所以 RSA 解密必抛异常，`processMaterial` 必走 catch，
`vipMaterial` 永远为 null。这带来一个必崩点：

`loginOnline:2532` 与 `updateUserOnline:6219` 在 `isVip == true` 分支里
**无判空**直接 `vipMaterial.getExpired_time()`，两段都不在 try 里。
所以"只把 isVip 改成 true"会立刻 NPE —— 本模块在装配 VIP 的同时**一并造出 vipMaterial**，从根上消掉它。

但 `processMaterial` 还有一个更隐蔽的问题：解析成功时它会
`ConfigMgr.setGlobal(getPreferencesKey(uid, material), enable)` **把 enable 持久化进 SP**，
并把一份完整 `Material[]` 下发 native。断网/无料时它会走兜底分支把 `isVip` 写 0。
两条路都会覆盖注入状态，且写盘的那条**重启后仍生效** —— 这是"第一次能用、重启就回去"的根因。
`UserStateHooks` 因此**整体跳过 `processMaterial`**（`vipMaterial` 已由我们自己造好，跳过不亏）。
同理 `logout()` 后重新锻造、`loginOnline/updateUserOnline` 返回后重新锻造。

| 闸门 | 位置 | 本模块的处理 |
|---|---|---|
| VIP 位 | `User.isVip()` / `User.isVip` 字段 | 字段直写 true + getter 恒真 + `setVip` 拦截 |
| 登录态（主进程） | `UserMgr.loginState` bit0/bit1 | 直接写 `3`，`getInstance()` 每次返回都复检 |
| 登录态（方法级） | `UserMgr.isLogin()` / `getUser()` | `isLogin()` 恒真；`getUser()` 为 null 时补一个 VIP User |
| 注销 | `UserMgr.logout()` | 正常执行后重新锻造，并把 `VPGG_USER_ISLOGIN` 复位为 true |
| 服务端材料回包 | `UserMgr.processMaterial(String)` | **整体不执行** —— 防 RSA 异常、防覆盖、防 `enable` 写盘 |
| 在线登录/刷新 | `UserMgr.loginOnline` / `updateUserOnline` | 执行后重新锻造（服务端 bean 会把 `isVip` 写回 false） |
| 到期日 | `UserMgr.getVipExpiredTime()` | 恒返 `4102416000`（2100-01-01） |
| 登录态（实例进程注销） | `UserInfo.onUserLogout()` | 执行后重建 7 份材料 |
| 登录态（实例进程） | `UserInfo.loginState` | `initialize()` 进入前 pre-seed 为 1，跳过"未登录就关功能"分支 |
| `vipMaterial` 空指针 | `UserMgr.vipMaterial` | 用 App 自己的 `Material$Builder` 造一份永久会员材料注入 |
| 功能位材料 | `UserInfo` 的 7 个 `Material` 字段 | 只改 status/errorCode/expired，**不动 enable**（见下） |
| 材料读取 | `Material.getStatus/getErrorCode/getExpired_time` | 读取兜底，防止别处把字段改回非 0 |
| 材料判权结果 | `Material.setStatus/setErrorCode/setExpired_time` | 写入拦截，非 0 一律改写为 0 |
| 到期降级 | `MyNativeActivity.checkEnableUserFeature(Material)` | 整个方法不执行 |
| 购买弹窗 | `MyNativeActivity.popRequireVIPDialog()` / `popRequireVIPDialogCustom(String,boolean)` | 整个方法不执行 |
| 并发上限 | `VPhoneManager.startInstance` 内 `if-nez v11`（v11 = isVip） | 靠 `isVip()` 恒真让该分支恒不成立，不改 `static final` 常量（已被 inline，改了没人读） |
| 并发提示弹窗 | `HomePageSingleInstanceHolder.popVipRequiredDialog(String)` | 整个方法不执行 |
| 功能开关 | `ConfigMgr.getVulkanEnabled(II)` / `getMagiskEnabled` / `getAndroid10Enabled` / `getTabletModeEnabled` / `getRootEnabled` | getter 恒真；setter 保留原实现，用户的手动开关仍然有效 |
| 硬件能力门 | `RomManager.isMagiskSupported/isHeartRateSensorSupported` | 恒真。`isVulkanSupported` **不劫持**：它是真硬件门，宿主 GPU 不支持时强开会导致首帧后画面冻结、触摸无响应 |
| ROM 版本门 | `RomVersionReqManager.isStartAllowed(int)` | 恒真（断网后 `update.xml` 拿不到，本地旧值会误拦并弹 Toast `2131887847`） |
| 登录提示框 | `HomePageSingle/MultiInstanceHolder.popLoginRequiredDialog()` | 整个方法不执行 |
| 启动广告 | `ADHelper.loadStartAd/loadSplashAd/loadLauncherAD` | 不联网，直接回调 `onADLoadResult(false)` |
| 强制更新 | `AppUpdateModule.asyncCheckUpdate/syncCheckUpdate` | 直接返回 false（语义即"无更新"） |

### 关键分辨：`enable` 是本地开关，不是权限位

这是最容易搞错的一处，也是很多同类模块"设置页开关点不动"的根因。

`Material.enable` 的初值来自 `ConfigMgr.getVulkanEnabled(instanceId, androidVersion)`、
`getMagiskEnabled(instanceId)` 等等 —— 也就是说它存的是**用户自己的功能开关状态**，
`MaterialBean.getPreferencesKey(key, material)` 会把它持久化到 `_FEATURE_` 前缀的 SP。

真正的"有没有权限"由另外两个字段承载：`status`（`0` = 有效，非 0 = 失效）和
`errorCode`（`0` = 正常，`1/2/3` 会让 `checkEnableUserFeature` 把 enable 清零）。

所以本模块**只改 status / errorCode / expired_time，绝不碰 enable，也不拦 setEnable**。
结果是：设置页的 Vulkan 开关仍然能正常开关，只是不管开还是关，
虚拟机都不会因为"你不是会员"而拒绝它。唯一例外是会员本体材料（`vipMaterial`），
它没有用户开关语义，那一份显式调 `MaterialForge.setEnable(true)`。

### 刻意没做的事

**不改 `getRootAllowAllApps`**。它的语义是"允许所有 App 用 Root"，
而 `MyNativeActivity.getRequestVipFeatures()` 里 bit `0x80`（自定义 Root 功能位）的置位条件是
`mRootEnable > 0 && mRootAllowAllApps == 0`。把它恒真会**关掉**一个功能位。
它的默认值由 `UserInfo.initialize()` 里那段"未登录"分支负责写 1，而那段分支已被我们跳过，
所以保持原样即可。

**不改 `Material.enable`**。理由见上一节 —— 它是用户本地开关，不是权限位。

**不合并 `isTestVersion` 后门路线**。作者留了测试号后门：
`MyApp.isTestVersion()` = `!VPhoneGaGa.isPublishVersion()`，而 native 侧
`Java_..._isPublishVersion` @`0x6f4cb8` 只有 8 字节 `mov w0,#1; ret`（恒返 1），
所以 `isTestVersion()` 恒 false。改成恒 true 会走 `loginTestVip()`（硬编码 uid=10000）。
但它的波及面是 21 处分支（进度监控、引擎关闭兜底、多开检查），比 `isVip` 的 27 处更分散，
且其中若干分支会改变 native 侧行为。本模块走"直接改字段"路线，不碰这个后门。

## 最小模式（`MINIMAL_MODE`）

`VpgModule.MINIMAL_MODE = true` 时只装 `StateHooks` + `UserStateHooks`，其余六层全部跳过。
这是为了隔离"实例能启动、能渲染，但触摸进不去"用的变量控制手段，**不是最终形态**：

- 保留：VIP 位、7 份材料、`processMaterial` 拦截、启动闸门 —— 权益与多开照常生效。
- 关闭：断网层（会联网上报）、ROM 清单本地化（离线时可能取不到清单）、
  `ConfigMgr` 功能位、广告/更新、UI 兜底。

定位完成后改回 `false` 即为完整体。日志里会出现 `最小模式：StateHooks + UserStateHooks（VIP 破解），其余各层已跳过`。

## 进程模型注意事项

`MyNativeActivity1..N` 各自运行在 `:instanceN`，`UserInfo` 是**每进程一个独立单例**，
由主进程通过 Binder `onUserLogin(User)` 灌入。所以：

- `StateHooks` 在每个进程都装一遍（LSPosed 作用域是应用级，子进程同样加载模块）；
- `AdUpdateHooks` / `UiHooks` 只在主进程装（广告、更新、个人中心都跑在主进程）；
- 主进程改完 `UserMgr` 后，已启动的实例进程不会自动同步，需要重启该实例。

## 排查

```bash
# 全部日志都在这个 tag 下
adb logcat -s VpgCrack:V Titan.UserMgr:V Titan.UserInfo:V Titan.VPhoneManager:V
```

启动时应该看到：

```
VpgCrack: 模块已载入进程: com.vphonegaga.titan (systemServer=false)
VpgCrack: 装载目标包 pkg=com.vphonegaga.titan proc=com.vphonegaga.titan api=102
VpgCrack: MaterialForge: 就绪 enable=true errorCode=true status=true expired_time=true
VpgCrack: StateHooks: Material 已挂载
VpgCrack: StateHooks: UserMgr 已挂载
VpgCrack: StateHooks: User 已挂载
VpgCrack: StateHooks: UserInfo 已挂载
VpgCrack: StateHooks: MyNativeActivity 已挂载
VpgCrack: UserStateHooks: UserMgr 生命周期已接管
VpgCrack: UserStateHooks: 已挂 usermgr_processMaterial
VpgCrack: UserStateHooks: ROM 版本门已放开
VpgCrack: UserStateHooks: 启动闸门已处理
VpgCrack: FeatureHooks: ConfigMgr 功能位已挂载
VpgCrack: FeatureHooks: RomManager 能力门已放开 3 个
VpgCrack: FeatureHooks: 并发拦截弹窗已废
VpgCrack: AdUpdateHooks: 广告加载入口已废 3 个
VpgCrack: AdUpdateHooks: 更新检查入口已废 2 个
VpgCrack: UiHooks: getVipMaterial 已加固
VpgCrack: 全部 Hook 装载完成
```

出现 `缺 XXX` 就是版本对不上（类被混淆改名或字段调整），对应功能不会生效但不影响 App 运行 ——
所有 Hook 都是 `ExceptionMode.PROTECTIVE`，模块自己出错时框架会静默跳过该 Hook 继续执行原方法。
