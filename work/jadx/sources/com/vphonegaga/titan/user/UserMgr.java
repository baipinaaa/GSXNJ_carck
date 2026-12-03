package com.vphonegaga.titan.user;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;
import com.common.utils.RSAUtils;
import com.common.utils.StringUtil;
import com.google.gson.Gson;
import com.vphonegaga.titan.LogManager;
import com.vphonegaga.titan.LoginUtils;
import com.vphonegaga.titan.MyApp;
import com.vphonegaga.titan.R;
import com.vphonegaga.titan.VPhoneGaGaLibHelper;
import com.vphonegaga.titan.VPhoneManager;
import com.vphonegaga.titan.event.UserMaterialEvent;
import com.vphonegaga.titan.event.UserStatusEvent;
import com.vphonegaga.titan.module.RomVersionReqManager;
import com.vphonegaga.titan.personalcenter.MissionStatus;
import com.vphonegaga.titan.personalcenter.beans.MaterialBean;
import com.vphonegaga.titan.personalcenter.beans.UserCoinBean;
import com.vphonegaga.titan.personalcenter.beans.UserInfoBean;
import com.vphonegaga.titan.personalcenter.mvp.presenter.PersonalCenterPresenter;
import com.vphonegaga.titan.roles.ConfigMgr;
import defpackage.h4;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Timer;
import java.util.TimerTask;
import org.greenrobot.eventbus.EventBus;

/* JADX INFO: loaded from: classes4.dex */
public class UserMgr {
    private static final String TAG = "Titan.UserMgr";
    public static final int android10MaterialId = 4;
    public static final int customRootMaterialId = 7;
    private static final int mDefaultUpdateUserInterval = 43200;
    private static final int mMinUpdateUserInterval = 600;
    private static final int mUrgentUpdateUserInterval = 64800;
    public static final int magiskMaterialId = 3;
    public static final int only64bitRomMaterialId = 6;
    public static final int rootMaterialId = 1;
    static UserMgr sInstance = null;
    public static final int tabletModeMaterialId = 5;
    public static final int vulkanMaterialId = 2;
    private final Context mContext;
    private MaterialBean myPrivilegesMaterialBean;
    private MaterialBean.Material vipMaterial;
    private VPhoneGaGaLibHelper mLibHelper = new VPhoneGaGaLibHelper();
    private int loginState = 0;
    private boolean mTestVipLogin = false;
    private User user = new User.Builder().build();
    private String KMATERIA = "";
    private Timer mUpdateUserTimer = null;
    private TimerTask mUpdateUserTimerTask = null;
    private long mLastUpdateUserTimestamp = 0;

    private UserMgr() {
        LogManager.i(TAG, "UserMgr: init");
        this.mContext = MyApp.getContext();
        this.mLibHelper.SetNativeInfoCommon(MyApp.sInstanceId, 13, this);
    }

    private void cancelUpdateUserTimer() {
        MyApp.runOnUiThread(new Runnable() { // from class: com.vphonegaga.titan.user.UserMgr.2
            @Override // java.lang.Runnable
            public void run() {
                if (UserMgr.this.mUpdateUserTimerTask != null) {
                    UserMgr.this.mUpdateUserTimerTask.cancel();
                    UserMgr.this.mUpdateUserTimerTask = null;
                }
                if (UserMgr.this.mUpdateUserTimer != null) {
                    UserMgr.this.mUpdateUserTimer.cancel();
                    UserMgr.this.mUpdateUserTimer = null;
                    LogManager.i(UserMgr.TAG, "cancelUpdateUserTimer: done");
                }
            }
        });
    }

    private String enCodePhone(String str) {
        if (str == null || str.length() != 11) {
            return str;
        }
        return str.substring(0, 3) + "****" + str.substring(7);
    }

    public static UserMgr getInstance() {
        UserMgr userMgr;
        UserMgr userMgr2 = sInstance;
        if (userMgr2 != null) {
            return userMgr2;
        }
        if (MyApp.sInstanceId > 0) {
            h4.a("UserMgr cannot run in the instance process!");
            return null;
        }
        synchronized (UserMgr.class) {
            try {
                userMgr = sInstance;
                if (userMgr == null) {
                    userMgr = new UserMgr();
                    sInstance = userMgr;
                }
            } catch (Throwable th) {
                throw th;
            }
        }
        return userMgr;
    }

    private void processTimeLeftMateria(MaterialBean.Material material) {
        String key = material.getKey();
        key.getClass();
        if (key.equals("gold_member")) {
            this.user.setVip(false);
            processVipSonFeature(false);
            this.vipMaterial = null;
        }
    }

    private boolean repostIfNotMainThread(Runnable runnable) {
        if (Looper.getMainLooper() == Looper.myLooper()) {
            return false;
        }
        LogManager.e(TAG, "UserMgr state must be mutated on main thread! repost, thread=" + Thread.currentThread().getName() + "\n" + Log.getStackTraceString(new Throwable()));
        MyApp.runOnUiThread(runnable);
        return true;
    }

    private void resetUpdateUserTimer(final int i) {
        MyApp.runOnUiThread(new Runnable() { // from class: com.vphonegaga.titan.user.UserMgr.1
            @Override // java.lang.Runnable
            public void run() {
                if (UserMgr.this.mUpdateUserTimer == null) {
                    UserMgr.this.mUpdateUserTimer = new Timer();
                }
                if (UserMgr.this.mUpdateUserTimerTask != null) {
                    UserMgr.this.mUpdateUserTimerTask.cancel();
                    UserMgr.this.mUpdateUserTimerTask = null;
                }
                UserMgr.this.mUpdateUserTimerTask = new TimerTask(this) { // from class: com.vphonegaga.titan.user.UserMgr.1.1
                    @Override // java.util.TimerTask, java.lang.Runnable
                    public void run() {
                        PersonalCenterPresenter.getInstance().updateUser();
                    }
                };
                LogManager.i(UserMgr.TAG, "resetUpdateUserTimer: delay_seconds=" + i);
                UserMgr.this.mUpdateUserTimer.schedule(UserMgr.this.mUpdateUserTimerTask, ((long) i) * 1000);
            }
        });
    }

    private void saveUserData() {
        ConfigMgr.setUserData(new Gson().toJson(this.user));
    }

    public Boolean checkLogin(Context context) {
        if (isLogin()) {
            return Boolean.TRUE;
        }
        if (context instanceof Activity) {
            LoginUtils.showLoginDialog((Activity) context);
        }
        return Boolean.FALSE;
    }

    public boolean checkTokenExpire() {
        if (!isLogin() || System.currentTimeMillis() < this.user.getTokenExpireTime()) {
            return false;
        }
        lambda$logout$4();
        return true;
    }

    public String getKMATERIA() {
        return this.KMATERIA;
    }

    public MaterialBean getMyPrivilegesMaterialBean() {
        return this.myPrivilegesMaterialBean;
    }

    public int getRootMaterialId() {
        return 1;
    }

    public User getUser() {
        return this.user;
    }

    public long getVipExpiredTime() {
        MaterialBean.Material material;
        if (isLogin() && this.user.isVip && (material = this.vipMaterial) != null) {
            return material.getExpired_time();
        }
        return 0L;
    }

    public MaterialBean.Material getVipMaterial() {
        return this.vipMaterial;
    }

    public boolean hasUsableToken() {
        return isLogin() && !TextUtils.isEmpty(this.user.getToken());
    }

    public boolean isLocalMaterial(String str) {
        str.getClass();
        return str.equals(MaterialBean.SUPERROOT);
    }

    public boolean isLogin() {
        return this.loginState != 0;
    }

    public boolean isLoginOffline() {
        int i = this.loginState;
        return (i & 1) != 0 && (i & 2) == 0;
    }

    public boolean isLoginOnline() {
        return (this.loginState & 2) == 2;
    }

    public boolean isTestVipLogin() {
        return this.mTestVipLogin;
    }

    public boolean isUpdateUserNeeded() {
        if (!isLogin()) {
            return false;
        }
        if (isLoginOffline()) {
            return true;
        }
        if (isLoginOnline()) {
            long j = this.mLastUpdateUserTimestamp;
            if (j != 0 && System.currentTimeMillis() >= j + 64800000) {
                return true;
            }
        }
        return false;
    }

    /* JADX INFO: renamed from: loginOffline, reason: merged with bridge method [inline-methods] */
    public void lambda$loginOffline$0() {
        String userData;
        if (repostIfNotMainThread(new Runnable() { // from class: ug1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$loginOffline$0();
            }
        }) || !ConfigMgr.getUserIsLogin() || (userData = ConfigMgr.getUserData()) == null || userData.isEmpty()) {
            return;
        }
        LogManager.i(TAG, "loginOffline");
        try {
            User user = (User) new Gson().fromJson(userData, User.class);
            if (user == null) {
                LogManager.e(TAG, "loginOffline: invalid user data from json!");
                return;
            }
            this.loginState |= 1;
            this.user = user;
            LogManager.i(TAG, "loginOffline: uid=" + this.user.uid + ", uuid=" + this.user.uuid + ", isVip=" + this.user.isVip);
            PersonalCenterPresenter.getInstance().updateUser();
        } catch (Exception e) {
            LogManager.e(TAG, "loginOffline: exception=" + e.getLocalizedMessage());
        }
    }

    /* JADX WARN: Code duplicated, block: B:14:0x004f  */
    /* JADX INFO: renamed from: loginOnline, reason: merged with bridge method [inline-methods] */
    public void lambda$loginOnline$3(final UserInfoBean userInfoBean, final String str) {
        int i;
        if (repostIfNotMainThread(new Runnable() { // from class: xg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$loginOnline$3(userInfoBean, str);
            }
        })) {
            return;
        }
        LogManager.i(TAG, "loginOnline");
        lambda$updateUserInfo$5(userInfoBean);
        lambda$processMaterial$7(str);
        ConfigMgr.setUserIsLoging(true);
        this.loginState |= 2;
        this.mLastUpdateUserTimestamp = System.currentTimeMillis();
        if (this.user.isVip) {
            long expired_time = this.vipMaterial.getExpired_time() - (this.mLastUpdateUserTimestamp / 1000);
            if (expired_time <= 0 || expired_time >= 43200) {
                i = mDefaultUpdateUserInterval;
            } else {
                i = (int) expired_time;
                if (i < 600) {
                    i = 600;
                }
            }
        } else {
            i = mDefaultUpdateUserInterval;
        }
        resetUpdateUserTimer(i);
        EventBus.getDefault().post(new UserStatusEvent(100));
        VPhoneManager.getInstance().broadcastUserLogin(this.user);
    }

    public void loginTestVip() {
        User.Builder builder = new User.Builder();
        builder.uid("10000");
        builder.nickname("test_vip");
        builder.avatar("https://static.gsxnj.cn/images/img/vphonegaga_blog/uploads/2020/03/1583132117855_2429.jpg?x-oss-process=image%2Fquality,q_50%2Fresize,m_fill,w_150,h_150");
        builder.phone("13012345678");
        builder.isVip(true);
        User userBuild = builder.build();
        userBuild.uuid = "0123456789abcdef";
        this.loginState |= 2;
        this.mTestVipLogin = true;
        this.user = userBuild;
    }

    /* JADX INFO: renamed from: logout, reason: merged with bridge method [inline-methods] */
    public void lambda$logout$4() {
        if (repostIfNotMainThread(new Runnable() { // from class: qg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$logout$4();
            }
        })) {
            return;
        }
        LogManager.i(TAG, "logout");
        if (isLogin()) {
            this.loginState = 0;
            this.mTestVipLogin = false;
            this.user = new User.Builder().build();
            this.myPrivilegesMaterialBean = null;
            ConfigMgr.setUserIsLoging(false);
            saveUserData();
            this.mLastUpdateUserTimestamp = 0L;
            cancelUpdateUserTimer();
            EventBus.getDefault().post(new UserStatusEvent(101));
            MissionStatus.getInstance().missionAppClear();
            LoginUtils.onLogout();
            VPhoneManager.getInstance().broadcastUserLogout();
        }
    }

    /* JADX INFO: renamed from: materialCalculatingTime, reason: merged with bridge method [inline-methods] */
    public void lambda$materialCalculatingTime$8(final long j) {
        MaterialBean materialBean;
        if (repostIfNotMainThread(new Runnable() { // from class: tg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$materialCalculatingTime$8(j);
            }
        }) || (materialBean = this.myPrivilegesMaterialBean) == null) {
            return;
        }
        for (MaterialBean.Material material : materialBean.getList()) {
            if (material.getStatus() == 0 && !isLocalMaterial(material.getKey()) && material.getExpired_time() <= j / 1000) {
                material.setStatus(1);
                material.setEnable(false);
                this.mLibHelper.SetNativeInfoCommon(MyApp.sInstanceId, 12, new MaterialBean.Material[]{material});
                EventBus.getDefault().post(new UserMaterialEvent(0, material));
                processTimeLeftMateria(material);
            }
        }
    }

    /* JADX WARN: Code duplicated, block: B:70:0x01f2  */
    /* JADX WARN: Code duplicated, block: B:85:? A[RETURN, SYNTHETIC] */
    /* JADX WARN: Failed to restore switch over string. Please report as a decompilation issue */
    /* JADX INFO: renamed from: processMaterial, reason: merged with bridge method [inline-methods] */
    public void lambda$processMaterial$7(final String str) {
        boolean z;
        long time;
        if (repostIfNotMainThread(new Runnable() { // from class: rg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$processMaterial$7(str);
            }
        })) {
            return;
        }
        try {
            if (!TextUtils.isEmpty(str)) {
                MaterialBean materialBean = (MaterialBean) new Gson().fromJson(new String(RSAUtils.getInstance().decryptByPublicKey(Base64.decode(str, 2), this.KMATERIA)), MaterialBean.class);
                if (materialBean == null || materialBean.getList() == null) {
                    LogManager.e(TAG, "processMaterial: invalid material data!");
                } else {
                    MaterialBean materialBeanBuild = new MaterialBean.Builder().return_time(materialBean.getReturn_time()).list(new ArrayList()).build();
                    z = false;
                    for (MaterialBean.Material material : materialBean.getList()) {
                        try {
                            String key = material.getKey();
                            switch (key.hashCode()) {
                                case -2131183213:
                                    if (key.equals("speed_up")) {
                                        material.setIconResourcesId(R.drawable.icon_history_speed);
                                    }
                                    break;
                                case -1718206682:
                                    if (key.equals(MaterialBean.SUPERROOT)) {
                                        material.setIconResourcesId(R.drawable.icon_history_root);
                                    }
                                    break;
                                case 1249469840:
                                    if (key.equals("multi_open")) {
                                        material.setIconResourcesId(R.drawable.icon_history_multi);
                                    }
                                    break;
                                case 1440930649:
                                    if (key.equals("gold_member")) {
                                        if (material.getStatus() == 0) {
                                            LogManager.i(TAG, "processMaterial: gold_member=true");
                                            this.user.setVip(true);
                                            this.vipMaterial = material;
                                            processVipSonFeature(true);
                                            saveUserData();
                                        } else {
                                            LogManager.i(TAG, "processMaterial: gold_member=false");
                                            if (this.user.isVip()) {
                                                this.user.setVip(false);
                                                this.vipMaterial = null;
                                                this.user.setEnableAccAdvanceFeatures(false);
                                                saveUserData();
                                            }
                                        }
                                        EventBus.getDefault().post(new UserStatusEvent(108));
                                        z = true;
                                    }
                                    break;
                            }
                            material.setEnable(material.getStatus() != 0 ? false : ((Boolean) ConfigMgr.getGlobal(MaterialBean.getPreferencesKey(this.user.uid, material), Boolean.TRUE)).booleanValue());
                            try {
                                time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").parse("2100-01-01 00:00:00").getTime() / 1000;
                            } catch (ParseException e) {
                                e.printStackTrace();
                                time = -1;
                            }
                            if (material.getExpired_time() >= time) {
                                material.setExpiredTimeText(MyApp.getContext().getResources().getString(R.string.forever));
                            } else {
                                material.setExpiredTimeText(StringUtil.timeStamp2String(Long.valueOf(material.getExpired_time() * 1000), "yyyy-MM-dd"));
                            }
                            materialBeanBuild.getList().add(material);
                        } catch (Exception e2) {
                            e = e2;
                            LogManager.e(TAG, "processMaterial: exception=" + e.getLocalizedMessage());
                            e.printStackTrace();
                        }
                    }
                    materialBeanBuild.setNum(materialBeanBuild.getList().size());
                    setMyPrivilegesMaterialBean(materialBeanBuild);
                    ArrayList arrayList = new ArrayList(materialBeanBuild.getList());
                    Iterator it = arrayList.iterator();
                    while (it.hasNext()) {
                        if (isLocalMaterial(((MaterialBean.Material) it.next()).getKey())) {
                            it.remove();
                        }
                    }
                    this.mLibHelper.SetNativeInfoCommon(MyApp.sInstanceId, 12, (MaterialBean.Material[]) arrayList.toArray(new MaterialBean.Material[arrayList.size()]));
                    EventBus.getDefault().post(new UserMaterialEvent(1));
                }
                if (z) {
                }
                this.user.setVip(false);
                this.vipMaterial = null;
                this.user.setEnableAccAdvanceFeatures(false);
                saveUserData();
            }
            LogManager.e(TAG, "processMaterial: material string empty!");
            z = false;
        } catch (Exception e3) {
            e = e3;
            z = false;
        }
        if (z) {
            this.user.setVip(false);
            this.vipMaterial = null;
            this.user.setEnableAccAdvanceFeatures(false);
            saveUserData();
        }
    }

    public void processVipSonFeature(boolean z) {
        MaterialBean.Material material = this.vipMaterial;
        if (material == null || material.getSuper_member_features_list() == null || this.vipMaterial.getSuper_member_features_list().isEmpty()) {
            return;
        }
        Iterator<MaterialBean.SonMaterial> it = this.vipMaterial.getSuper_member_features_list().iterator();
        while (it.hasNext()) {
            if (it.next().getKey().equals("speed_up")) {
                this.user.setEnableAccAdvanceFeatures(z);
            }
        }
    }

    public void setMyPrivilegesMaterialBean(MaterialBean materialBean) {
        this.myPrivilegesMaterialBean = materialBean;
    }

    /* JADX INFO: renamed from: updateUserCoin, reason: merged with bridge method [inline-methods] */
    public void lambda$updateUserCoin$6(final UserCoinBean userCoinBean) {
        if (repostIfNotMainThread(new Runnable() { // from class: pg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$updateUserCoin$6(userCoinBean);
            }
        })) {
            return;
        }
        if (userCoinBean != null) {
            this.user.setCoinNum(userCoinBean.getGoldIntegral());
        }
        saveUserData();
    }

    /* JADX INFO: renamed from: updateUserInfo, reason: merged with bridge method [inline-methods] */
    public void lambda$updateUserInfo$5(final UserInfoBean userInfoBean) {
        if (repostIfNotMainThread(new Runnable() { // from class: wg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$updateUserInfo$5(userInfoBean);
            }
        })) {
            return;
        }
        User.Builder builder = new User.Builder();
        builder.phone(userInfoBean.getPhone()).encryptPhone(enCodePhone(userInfoBean.getPhone())).nickname(userInfoBean.getNickname()).avatar(userInfoBean.getAvatar()).token(userInfoBean.getToken()).token2(userInfoBean.getToken2()).uid(userInfoBean.getUid()).tokenExpireTime(userInfoBean.getTokenExpireTime().longValue() * 1000).registerDate(userInfoBean.getRegisterDate().longValue() * 1000).subscription(userInfoBean.getSubscription()).nextDeductDate(userInfoBean.getNextDeductDate()).bindEmailAccount(userInfoBean.getBindEmailAccount()).bindGoogleAccount(userInfoBean.getBindGoogleAccount()).email(userInfoBean.getemail()).LoginType(userInfoBean.getLogin_type());
        this.user = builder.build();
        LogManager.i(TAG, "updateUserInfo: uid=" + this.user.uid + ", uuid=" + this.user.uuid + ", isVip=" + this.user.isVip);
        saveUserData();
        RomVersionReqManager.update(userInfoBean.getRuntimeConfig());
    }

    /* JADX INFO: renamed from: updateUserOffline, reason: merged with bridge method [inline-methods] */
    public void lambda$updateUserOffline$1() {
        if (repostIfNotMainThread(new Runnable() { // from class: vg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$updateUserOffline$1();
            }
        })) {
            return;
        }
        LogManager.i(TAG, "updateUserOffline: loginState=" + this.loginState);
        if (this.loginState == 0) {
            return;
        }
        this.loginState = 1;
        EventBus.getDefault().post(new UserStatusEvent(118));
    }

    /* JADX WARN: Code duplicated, block: B:14:0x004c  */
    /* JADX INFO: renamed from: updateUserOnline, reason: merged with bridge method [inline-methods] */
    public void lambda$updateUserOnline$2(final UserInfoBean userInfoBean, final String str) {
        int i;
        if (repostIfNotMainThread(new Runnable() { // from class: sg1
            @Override // java.lang.Runnable
            public final void run() {
                this.a.lambda$updateUserOnline$2(userInfoBean, str);
            }
        })) {
            return;
        }
        LogManager.i(TAG, "updateUserOnline");
        lambda$updateUserInfo$5(userInfoBean);
        lambda$processMaterial$7(str);
        this.loginState |= 2;
        this.mLastUpdateUserTimestamp = System.currentTimeMillis();
        if (this.user.isVip) {
            long expired_time = this.vipMaterial.getExpired_time() - (this.mLastUpdateUserTimestamp / 1000);
            if (expired_time <= 0 || expired_time >= 43200) {
                i = mDefaultUpdateUserInterval;
            } else {
                i = (int) expired_time;
                if (i < 600) {
                    i = 600;
                }
            }
        } else {
            i = mDefaultUpdateUserInterval;
        }
        resetUpdateUserTimer(i);
        EventBus.getDefault().post(new UserStatusEvent(107));
        VPhoneManager.getInstance().broadcastUserLogin(this.user);
    }
}
