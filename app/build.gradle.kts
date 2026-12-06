import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // ⚠️ 不要加 `alias(libs.plugins.kotlin.android)`：
    // AGP 9.0 起**内置 Kotlin 支持**，再单独应用 org.jetbrains.kotlin.android
    // 会直接致命失败（2026-12-06 CI 实测）：
    //
    //   Failed to apply plugin 'org.jetbrains.kotlin.android'
    //   The 'org.jetbrains.kotlin.android' plugin is no longer required
    //   for Kotlin support since AGP 9.0.
    //   Solution: Remove the plugin from this project's build file.
    //
    // 参考 https://kotl.in/gradle/agp-built-in-kotlin
    // compose / serialization 这两个 Kotlin 编译器插件仍然需要，保留。
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    // Parcelize：Route 接口需要实现 Parcelable
    alias(libs.plugins.kotlin.parcelize)
}

/**
 * 签名材料从 local.properties 读，**不入库**。
 *
 * 缺料时 release 产物保持未签名 —— 这是刻意的：
 * 让「忘了配签名」在安装阶段直接暴露，而不是产出一个看着正常、
 * 装到别人机器上却因签名不同而无法覆盖安装的包。
 */
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.webinject.mcp"
    // ⚠️ compileSdk 必须是 37：miuix 0.9.4 的 AAR 元数据写着 minCompileSdk=37，
    // 低于它构建直接失败。与 Praxis 保持一致。
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.webinject.mcp"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.0.0-beta.4"

        // 模块描述：LSPosed 管理器读这两个 meta-data 显示名称与简介
        buildConfigField("String", "MODULE_NAME", "\"Reverse Anything\"")
        buildConfigField("String", "MODULE_DESC", "\"给所有 WebView 注入 eruda + 抓包 + MCP 服务\"")
        // 作者（关于页显示）。用户指定写 sxd。
        buildConfigField("String", "AUTHOR", "\"sxd\"")
    }

    signingConfigs {
        /**
         * 签名材料优先级：
         *
         * 1. **正式 release keystore** —— 从 local.properties 或环境变量读，
         *    用于正式发布。本地开发时配 `local.properties`，CI 上用 secrets。
         * 2. **CI 临时 keystore** —— 没有正式材料时（比如首次发布测试版），
         *    CI 用 keytool 生成一个临时的，保证 release 包**可安装**。
         *
         * 为什么不直接留空：
         * 留空产出的 release APK 是**未签名**的，Android 会拒绝安装。
         * 用户要的是"可安装的测试版"，所以缺正式材料时必须回落到临时密钥。
         */
        val realKeystore = localProps.getProperty("WEBIJECT_KEYSTORE")
            ?: System.getenv("RELEASE_KEYSTORE")

        if (realKeystore != null && file(realKeystore).exists()) {
            create("release") {
                storeFile = file(realKeystore)
                storePassword = System.getenv("RELEASE_STORE_PASS")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASS")
            }
        } else {
            // CI 临时 keystore：环境变量由 workflow 注入
            val ciKeystore = System.getenv("CI_KEYSTORE")
            if (ciKeystore != null && file(ciKeystore).exists()) {
                create("release") {
                    storeFile = file(ciKeystore)
                    storePassword = System.getenv("CI_STORE_PASS")
                    keyAlias = System.getenv("CI_KEY_ALIAS")
                    keyPassword = System.getenv("CI_KEY_PASS")
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // ⚠️ 必须用 findByName（可能为 null），不能用 getByName：
            // 没有签名材料时 release 这个 signingConfig **根本没被创建**，
            // getByName 会抛 `SigningConfig with name 'release' not found`
            // （2026-12-06 CI 实测）。
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        // JDK 21：AGP 9 要求 17+，miuix 0.9.4 自身用 21（Praxis 的 JDK_VERSION=21）。
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.kotlin_module",
            )
        }
    }

    // 单元测试跑 JVM 即可，不需要真机
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

/**
 * Kotlin 工具链 —— **顶层块，不在 android {} 里面**。
 *
 * AGP 9 内置 Kotlin 支持后，`kotlin {}` 扩展依然可用，但作用域变了：
 * 必须写在 `android {}` **之外**的顶层（参考 Praxis 的
 * praxis.android.application.gradle.kts：`kotlin { jvmToolchain(...) }`
 * 就在 android 块结束后）。
 *
 * 写成 android 块内部会导致 `Unresolved reference 'kotlin'`。
 */
kotlin {
    jvmToolchain(21)
}

dependencies {
    // ── Xposed API：compileOnly，运行时由 LSPosed 提供 ──
    // 打进 APK 会导致与宿主里的 API 类冲突（重复类）。
    //
    // ⚠️ 访问器是 `libs.libxposed.api`（对应 toml 的 `libxposed-api`），
    // 不是 `libs.xposed.api` —— 后者会 Unresolved reference（CI 实测）。
    compileOnly(libs.libxposed.api)

    // ── Xposed 服务端接口：必须 implementation ──
    // 它提供 XposedProvider（要在 Manifest 注册的 ContentProvider）与
    // XposedServiceHelper（我们主动调用的类）。框架不会替我们提供这两者。
    // 作用软件页的「作用域读写」完全依赖它。
    implementation(libs.libxposed.service)

    // ── AndroidX 基础 ──
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // ── Compose ──
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    // AnimatedVisibility / fadeIn / fadeOut / togetherWith 在 animation 包里，
    // foundation / material3 只传递 animation-core。直接使用必须显式声明。
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    // ── Miuix（KernelSU 风格 UI 基座）──
    implementation(libs.miuix.core)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.nav)
    // 渐变模糊（progressiveTextureBlur）。minSdk = 33，但项目 minSdk = 26。
    // 放行的方式是 Manifest 里的 tools:overrideLibrary（与 Praxis 一致），
    // 不是改依赖形态 —— 见 AndroidManifest.xml 顶部的说明。
    // 运行时低版本走 BlurExt.kt 的纯色蒙版降级，不会触到 shader 实现。
    implementation(libs.miuix.blur)
    implementation(libs.miuix.shader)
    // 浮层返回键链路：miuix 0.9.4 的 PopupEntry 内部走 NavigationBackHandler，
    // 从 LocalNavigationEventDispatcherOwner 取宿主且该 Local 无 fallback 值。
    // 必须显式声明并在 MainActivity provide，不能靠传递依赖。
    implementation(libs.androidx.navigationevent.compose)

    // ── 序列化 / 协程 ──
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation("junit:junit:4.13.2")
}