import java.util.Base64

plugins {
    id("com.android.application")
}

// ============================================================
// 签名配置
// ------------------------------------------------------------
// 本地开发：没有注入环境变量时，自动回落到 debug 签名，直接 assembleDebug 就能装。
// CI 构建：由 GitHub Actions 从 Secrets 注入四个环境变量，
//          构建脚本把它们解析成 release signingConfig。
//
// 为什么用环境变量而不是 keystore.properties：
//   keystore.properties 是明文密码，一旦误提交就永久留在 git 历史里。
//   环境变量只活在 runner 的内存里，日志里也不会回显（Actions 会自动打码 Secrets）。
// ============================================================
val envKeystoreB64: String? = System.getenv("SIGNING_KEYSTORE_BASE64")
val envStorePassword: String? = System.getenv("SIGNING_STORE_PASSWORD")
val envKeyAlias: String? = System.getenv("SIGNING_KEY_ALIAS")
val envKeyPassword: String? = System.getenv("SIGNING_KEY_PASSWORD")

val hasSigningSecrets = !envKeystoreB64.isNullOrBlank()
        && !envStorePassword.isNullOrBlank()
        && !envKeyAlias.isNullOrBlank()
        && !envKeyPassword.isNullOrBlank()

android {
    namespace = "com.deva.vpgcrack"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.deva.vpgcrack"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures {
        buildConfig = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 由 Secrets 提供时，把 base64 的 keystore 落成临时文件再挂到 signingConfig 上。
    // 写完不删也没关系 —— runner 是一次性的，但显式删除更干净，见下面的 signRelease 任务。
    if (hasSigningSecrets) {
        val keystoreFile = layout.buildDirectory.file("signing/release.jks").get().asFile
        keystoreFile.parentFile.mkdirs()
        if (!keystoreFile.exists()) {
            keystoreFile.writeBytes(Base64.getDecoder().decode(envKeystoreB64))
        }

        signingConfigs {
            create("release") {
                storeFile = keystoreFile
                storePassword = envStorePassword
                keyAlias = envKeyAlias
                keyPassword = envKeyPassword
                // v1+v2 都开：minSdk 26 其实 v2 就够，但 v1 留着能兼容某些老的第三方安装器。
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        release {
            // 不开混淆：模块要靠类名/方法名字符串做反射，混淆后 Target.java 里的常量会失效。
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasSigningSecrets) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    packaging {
        resources {
            // META-INF/xposed/* 必须原样保留，不能被合并或剔除。
            pickFirsts += setOf(
                "META-INF/xposed/module.prop",
                "META-INF/xposed/java_init.list",
                "META-INF/xposed/scope.list"
            )
        }
    }

    // CI 里统一产物名，方便 artifact 上传和后续核对。
    applicationVariants.all {
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output.outputFileName = "VpgCrack-${defaultConfig.versionName}-${buildType.name}.apk"
        }
    }
}

dependencies {
    // libxposed API 只用于编译：运行时由 LSPosed 框架提供，绝不能打进 APK。
    compileOnly("io.github.libxposed:api:102.0.0")
    compileOnly("io.github.libxposed:annotation:1.0.0")
}

// 构建结束后把签名用的临时 keystore 删掉，避免 artifact 里夹带私钥。
tasks.register("wipeSigningMaterial") {
    doLast {
        val dir = layout.buildDirectory.dir("signing").get().asFile
        if (dir.exists()) dir.deleteRecursively()
    }
}

tasks.matching { it.name.startsWith("assemble") }.configureEach {
    finalizedBy("wipeSigningMaterial")
}
