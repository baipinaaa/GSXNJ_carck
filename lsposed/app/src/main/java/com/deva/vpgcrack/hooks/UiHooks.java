package com.deva.vpgcrack.hooks;

import java.lang.reflect.Method;

import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.MaterialForge;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;
import com.deva.vpgcrack.UserAssembler;

import io.github.libxposed.api.XposedInterface;

/**
 * UI 层的收尾 Hook。
 *
 * <p>{@link StateHooks} 已经把数据改对了，但界面仍有几处会"看着像没充钱"：
 * <ol>
 *   <li>个人中心读 {@code UserMgr.getVipMaterial()} 后直接
 *       {@code getExpired_time()}，虽然我们造了 vipMaterial，但那个 Material 的
 *       {@code expiredTimeText} 若为空，界面上到期日会显示空白。</li>
 *   <li>多开列表在 {@code isVip()} 为 false 分支里读 {@code getRunningInstanceCount()}，
 *       并弹"非会员只能开 N 个"提示；{@code isVip()} 恒真后这段不会进，但提示文案本身
 *       仍可能残留，所以把 {@code getRunningInstanceCount} 之外的计数器不动，
 *       只保证 {@code isVip} 分支永远走 VIP 侧。</li>
 *   <li>购买页 / 会员中心如果 {@code isVip} 为 true 会隐藏"立即开通"按钮，
 *       但 {@code MaterialBean.list} 为空时列表区域是空白的。这一项**暂未实现**：
 *       补占位列表需要先造 {@code MaterialBean$ListBean} 并保证 Gson 字段完整，
 *       风险大于收益（个人中心主要读 {@code getVipMaterial()}，已由本类兜住）。</li>
 * </ol>
 *
 * <p>本类的原则：**只补"数据为空导致的白屏/空白"，不改判定分支**——
 * 分支由 {@link StateHooks} 的正向赋値负责，这样出问题时能一眼区分是"判权没生效"
 * 还是"UI 数据没铺好"。
 */
public final class UiHooks {

    private UiHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        installVipMaterialGuard(xp, cl);
        installPersonalCenter(xp, cl);
    }

    /**
     * {@code UserMgr.getVipMaterial()} 是个人中心、HomePageFragmentPersonal、
     * 会员中心共用的取值口。这里在返回值上兜一层：
     * 若为 null 就现造一个，非 null 就地补齐 expired_time / expiredTimeText。
     * <p>这样调用方无论从哪里拿到它，都不会拿到一个字段残缺的对象。
     */
    private static void installVipMaterialGuard(XposedInterface xp, ClassLoader cl) {
        Class<?> cMgr = Refl.cls(cl, Target.C_USER_MGR);
        if (cMgr == null) return;
        Method getVipMaterial = Refl.method(cMgr, Target.M_UM_GET_VIP_MATERIAL);
        if (getVipMaterial == null) {
            Logs.w("UiHooks: 缺 UserMgr.getVipMaterial");
            return;
        }
        try {
            xp.hook(getVipMaterial)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("ui_getVipMaterial")
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        if (r == null) {
                            r = UserAssembler.buildVipMaterial(cl);
                        } else {
                            MaterialForge.forge(cl, r, true);
                            // 会员本体没有"用户开关"语义，enable 必须为 true。
                            MaterialForge.setEnable(cl, r, true);
                        }
                        return r;
                    });
            Logs.i("UiHooks: getVipMaterial 已加固");
        } catch (Throwable t) {
            Logs.e("hook getVipMaterial 失败", t);
        }
    }

    /**
     * 个人中心的 {@code isTestVipLogin()} 分支是作者给测试号留的后门。
     * 我们走的是"直接改字段"路线，不需要它；但它若返回 true 会额外触发一次
     * {@code updateUserOnline}，在无网络时会卡在 loading。这里强制 false，
     * 让流程走正常的"已是 VIP，无需更新"路径。
     */
    private static void installPersonalCenter(XposedInterface xp, ClassLoader cl) {
        Class<?> cMgr = Refl.cls(cl, Target.C_USER_MGR);
        if (cMgr == null) return;
        Method isTestVip = Refl.method(cMgr, Target.M_UM_IS_TEST_VIP_LOGIN);
        if (isTestVip != null) {
            try {
                xp.hook(isTestVip)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("ui_isTestVipLogin")
                        .intercept(chain -> Boolean.FALSE);
                Logs.i("UiHooks: isTestVipLogin 已归零");
            } catch (Throwable t) {
                Logs.e("hook isTestVipLogin 失败", t);
            }
        }
    }
}
