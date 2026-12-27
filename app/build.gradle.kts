plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.noveltts"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.noveltts"
        minSdk = 26
        targetSdk = 35
        testInstrumentationRunner = "app.noveltts.rules.RulesProcessProbe"
        versionCode = 35
        versionName = "1.3.1-beta.16"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildFeatures {
        compose = true
    }

    buildTypes {
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // 与 release 共享 R8、资源收缩与原生库裁剪，仅保留可调试标志与 debug 签名，
        // 供真机实测期无缝覆盖升级并继续通过 adb run-as 采集原始 JSONL 诊断日志。
        create("beta") {
            initWith(getByName("release"))
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release", "debug")
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // netty（微软语音 SDK 传递依赖）在多个 jar 里各带一份索引/版本清单，
            // 不排除会导致 mergeDebugJavaResource 报重复文件而打包失败。
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
            excludes += "/META-INF/*.SF"
            excludes += "/META-INF/*.DSA"
            excludes += "/META-INF/*.RSA"
        }
        jniLibs {
            // 仅保留 TTS 合成所需原生库，排除应用未使用的离线语音识别（SR）与关键词唤醒（KWS）库（约 -15.3 MB）。
            excludes += listOf(
                "**/libMicrosoft.CognitiveServices.Speech.extension.embedded.sr.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.embedded.sr.runtime.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.kws.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.kws.ort.so",
            )
            // 可选：自行放入微软 Embedded Speech 原生库（不可提交）时，与 AAR 同名库冲突以本地为准。
            // 必须使用精确白名单而非 extension.*.so 通配符，避免通配 pickFirsts 将上方排除的 SR/KWS 库重新带入 APK。
            pickFirsts += listOf(
                "**/libMicrosoft.CognitiveServices.Speech.core.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.audio.sys.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.codec.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.embedded.tts.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.embedded.tts.runtime.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.lu.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.onnxruntime.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.silk_codec.so",
                "**/libMicrosoft.CognitiveServices.Speech.extension.telemetry.so",
                "**/libMicrosoft.CognitiveServices.Speech.java.bindings.so",
                "**/libc++_shared.so",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")

    implementation("com.microsoft.cognitiveservices.speech:client-sdk:1.37.0")
    implementation("org.yaml:snakeyaml:2.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    // Android 自带的 org.json 在 JVM 单测里是空桩，规则仓库测试需要真实实现。
    testImplementation("org.json:json:20240303")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
