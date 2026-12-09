@file:Suppress("UnstableApiUsage")

import com.google.protobuf.gradle.id
import java.util.Properties

plugins {
    alias(libs.plugins.agp.app)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.lsplugin.apksign)
    alias(libs.plugins.protobuf)
    id("kotlin-parcelize")
}

val androidCompileSdkVersion = rootProject.extra["androidCompileSdkVersion"] as Int
val androidCompileSdkVersionMinor = rootProject.extra["androidCompileSdkVersionMinor"] as Int
val androidCompileNdkVersion = rootProject.extra["androidCompileNdkVersion"] as String
val androidBuildToolsVersion = rootProject.extra["androidBuildToolsVersion"] as String
val androidMinSdkVersion = rootProject.extra["androidMinSdkVersion"] as Int
val androidTargetSdkVersion = rootProject.extra["androidTargetSdkVersion"] as Int
val androidSourceCompatibility = rootProject.extra["androidSourceCompatibility"] as JavaVersion
val androidTargetCompatibility = rootProject.extra["androidTargetCompatibility"] as JavaVersion
val managerVersionCode = rootProject.extra["managerVersionCode"] as Int
val managerVersionName = rootProject.extra["managerVersionName"] as String

val isPrBuild = project.findProperty("IS_PR_BUILD")?.toString()?.toBoolean() ?: false
val defaultManagerPackageName = if (isPrBuild) "com.woousu.wo.pr" else "com.woousu.wo"
val defaultManagerName = if (isPrBuild) "WoouSU PR" else "WoouSU"
val managerPackageName = project.findProperty("KSU_PACKAGE_NAME")?.toString() ?: defaultManagerPackageName
val managerName = project.findProperty("KSU_NAME")?.toString() ?: defaultManagerName

apksign {
    storeFileProperty = "KEYSTORE_FILE"
    storePasswordProperty = "KEYSTORE_PASSWORD"
    keyAliasProperty = "KEY_ALIAS"
    keyPasswordProperty = "KEY_PASSWORD"
}

protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        ofNonTest().forEach { task ->
            task.builtins {
                id("java") {
                    option("lite")
                }
                id("kotlin") {
                    option("lite")
                }
            }
        }
    }
}

val baseCFlags = listOf(
    "-Wall", "-Qunused-arguments", "-fvisibility=hidden", "-fvisibility-inlines-hidden",
    "-fno-exceptions", "-fno-stack-protector", "-fomit-frame-pointer",
    "-Wno-builtin-macro-redefined", "-Wno-unused-value", "-D__FILE__=__FILE_NAME__"
)
val baseCppFlags = baseCFlags + "-fno-rtti"

// 内嵌 LKM 的实际版本，仅在重新编译 LKM 时更新；不能跟随管理器 VERSION 变化。
val bundledLkmVersionCode = run {
    val file = rootProject.file("../LKM_VERSION")
    if (file.isFile) file.readText().trim().toIntOrNull() ?: 0 else 0
}

android {
    namespace = "me.weishu.kernelsu"

    buildTypes {
        debug {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DCMAKE_CXX_FLAGS_DEBUG=-Og", "-DCMAKE_C_FLAGS_DEBUG=-Og")
                }
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            externalNativeBuild {
                cmake {
                    arguments += "-DDEBUG_SYMBOLS_PATH=${layout.buildDirectory.get().asFile.absolutePath}/symbols"
                    arguments += "-DCMAKE_BUILD_TYPE=Release"

                    val releaseFlags = listOf(
                        "-flto", "-ffunction-sections", "-fdata-sections", "-Wl,--gc-sections",
                        "-fno-unwind-tables", "-fno-asynchronous-unwind-tables", "-Wl,--exclude-libs,ALL"
                    )
                    val configFlags = listOf("-Oz", "-DNDEBUG").joinToString(" ")

                    cppFlags += releaseFlags
                    cFlags += releaseFlags

                    arguments += listOf(
                        "-DCMAKE_CXX_FLAGS_RELEASE=$configFlags",
                        "-DCMAKE_C_FLAGS_RELEASE=$configFlags",
                        "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--icf=all -s -Wl,--hash-style=sysv -Wl,-z,norelro"
                    )
                }
            }
        }
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        resValues = true
        compose = true
        prefab = true
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
            excludes += "lib/*/libandroidx.graphics.path.so"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    androidResources {
        generateLocaleConfig = true
    }
    compileSdk {
        version =
            release(androidCompileSdkVersion) {
                minorApiLevel = androidCompileSdkVersionMinor
            }
    }
    buildToolsVersion = androidBuildToolsVersion
    ndkVersion = androidCompileNdkVersion

    defaultConfig {
        minSdk = androidMinSdkVersion
        targetSdk = androidTargetSdkVersion
        versionCode = managerVersionCode
        versionName = managerVersionName
        applicationId = managerPackageName

        buildConfigField("boolean", "IS_PR_BUILD", isPrBuild.toString())
        buildConfigField("int", "BUNDLED_LKM_VERSION_CODE", bundledLkmVersionCode.toString())
        resValue("string", "app_name", managerName)

        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
                cFlags += baseCFlags + "-std=c2x"
                cppFlags += baseCppFlags + "-std=c++2b"
            }
        }

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = androidSourceCompatibility
        targetCompatibility = androidTargetCompatibility
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) {
        it.packaging.resources.excludes.addAll(listOf("META-INF/**", "kotlin/**", "**.bin"))
    }
}

base {
    archivesName.set(
        "${managerName.replace(" ", "_")}_${managerVersionName}_${managerVersionCode}"
    )
}

// The version module scripts see (KSU_VER_CODE) is baked into the bundled
// userspace ksud, not into BuildConfig. Bumping VERSION without rebuilding
// libksud.so makes modules report a stale "manager" version again (e.g. 30001).
// The same applies to the prebuilt LKM blobs: they store the driver version,
// so flashing a newly patched image would still boot an old driver version.
// Fail the build instead of silently shipping mismatched binaries.
// CI builds the manager without these binaries (they are packed during
// repack), so the checks only run when the local files are present.
val bundledKsud by lazy { file("src/main/jniLibs/arm64-v8a/libksud.so") }
val bundledLkmVersionFile by lazy { rootProject.file("../LKM_VERSION") }
val bundledLkmFiles by lazy {
    rootProject.file("../userspace/ksud/bin/aarch64")
        .listFiles { f -> f.name.endsWith("_kernelsu.ko") }
        .orEmpty()
}

val checkBundledKsudVersion = tasks.register("checkBundledKsudVersion") {
    val expectedVersion = managerVersionCode.toString()
    inputs.file(rootProject.file("../VERSION"))
    if (bundledKsud.isFile) inputs.file(bundledKsud)
    if (bundledLkmVersionFile.isFile) inputs.file(bundledLkmVersionFile)
    doLast {
        if (bundledLkmFiles.isNotEmpty()) {
            val lkmVersion = bundledLkmVersionFile.takeIf { it.isFile }
                ?.readText()?.trim()?.toIntOrNull() ?: 0
            if (lkmVersion != managerVersionCode) {
                throw GradleException(
                    "内嵌 LKM 版本 ($lkmVersion) 与 VERSION ($expectedVersion) 不一致。" +
                        "请先运行 python3 scripts/patch_lkm_version.py，再重新编译 userspace/ksud " +
                        "并替换 manager/app/src/main/jniLibs/arm64-v8a/libksud.so。"
                )
            }
        }
        if (!bundledKsud.isFile) {
            logger.lifecycle("未提供 libksud.so，跳过内置 ksud 版本校验（CI 会在 repack 阶段打包）")
            return@doLast
        }
        val bytes = bundledKsud.readBytes()
        val needle = expectedVersion.toByteArray(Charsets.US_ASCII)
        var matched = false
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) continue@outer
            }
            matched = true
            break
        }
        if (!matched) {
            throw GradleException(
                "内置 ksud 版本与 VERSION ($expectedVersion) 不一致。" +
                    "请先重新编译 userspace/ksud 并替换 " +
                    "manager/app/src/main/jniLibs/arm64-v8a/libksud.so，避免模块读到 30001 等旧版本号。"
            )
        }
    }
}

// ksuinit 是 boot 镜像修补时写入 ramdisk 的静态初始化程序，libksud 通过
// rust_embed 内嵌它；缺失会导致修补时报 "Failed to load ksuinit"。
// 这里把它做成 Gradle 任务，干净克隆也能直接产出，不必手工编译再拷贝。
val androidSdkDir: File = run {
    val localProperties = rootProject.file("local.properties")
    val fromLocal = if (localProperties.isFile) {
        val props = Properties()
        localProperties.inputStream().use { props.load(it) }
        props.getProperty("sdk.dir")?.let { File(it) }
    } else {
        null
    }
    val fromEnv = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
    fromLocal
        ?: fromEnv?.let { File(it) }
        ?: error("找不到 Android SDK：请在 local.properties 配置 sdk.dir 或设置 ANDROID_HOME")
}

val ksuinitSourceDir = rootProject.file("../userspace/ksuinit")
val ksuinitOutput = rootProject.file("../userspace/ksud/bin/aarch64/ksuinit")
val ksuinitBuilt = rootProject.file("../target/aarch64-linux-android/release/ksuinit")

val buildKsuinit = tasks.register<Exec>("buildKsuinit") {
    group = "build"
    description = "编译 aarch64 版 ksuinit 并写入 userspace/ksud/bin/aarch64/"

    val hostTag = if (System.getProperty("os.name").startsWith("Mac")) {
        "darwin-x86_64"
    } else {
        "linux-x86_64"
    }
    val ndkBin = File(
        androidSdkDir,
        "ndk/$androidCompileNdkVersion/toolchains/llvm/prebuilt/$hostTag/bin"
    )
    val linker = File(ndkBin, "aarch64-linux-android$androidMinSdkVersion-clang")

    workingDir(ksuinitSourceDir)
    inputs.dir(ksuinitSourceDir.resolve("src"))
    inputs.file(ksuinitSourceDir.resolve("Cargo.toml"))
    rootProject.file("../Cargo.lock").takeIf { it.isFile }?.let { inputs.file(it) }
    outputs.file(ksuinitOutput)

    environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", linker.absolutePath)
    environment("CC_aarch64_linux_android", linker.absolutePath)
    environment("AR_aarch64_linux_android", File(ndkBin, "llvm-ar").absolutePath)
    environment("RUSTFLAGS", "-C target-feature=+crt-static")

    doFirst {
        if (!linker.isFile) {
            throw GradleException(
                "找不到 NDK 交叉编译器：${linker.absolutePath}。" +
                    "请确认已安装 NDK $androidCompileNdkVersion。"
            )
        }
    }

    commandLine("cargo", "build", "--release", "--target", "aarch64-linux-android")

    doLast {
        if (!ksuinitBuilt.isFile) {
            throw GradleException(
                "未找到 ksuinit 编译产物：${ksuinitBuilt.absolutePath}。" +
                    "请先运行 rustup target add aarch64-linux-android。"
            )
        }
        ksuinitOutput.parentFile.mkdirs()
        ksuinitBuilt.copyTo(ksuinitOutput, overwrite = true)
        ksuinitOutput.setExecutable(true, false)
        logger.lifecycle("ksuinit -> ${ksuinitOutput.absolutePath}")
    }
}

tasks.named("preBuild") {
    dependsOn(checkBundledKsudVersion)
    dependsOn(buildKsuinit)
}


dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigationevent.compose)

    implementation(libs.com.github.topjohnwu.libsu.core)
    implementation(libs.com.github.topjohnwu.libsu.service)
    implementation(libs.com.github.topjohnwu.libsu.io)

    implementation(libs.dev.rikka.rikkax.parcelablelist)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    implementation(libs.commonmark.ext.autolink)
    implementation(libs.commonmark.ext.task.list.items)

    implementation(libs.androidx.webkit)

    implementation(libs.lsposed.cxx)

    implementation(libs.hiddenapibypass)

    implementation(libs.miuix.ui)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.nav)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.blur)

    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)

    implementation(libs.material.kolor)

    implementation(libs.appiconloader)

    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.protobuf.kotlin.lite)

    testImplementation(libs.junit)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}
