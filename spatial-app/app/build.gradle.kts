import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties
import javax.net.ssl.HttpsURLConnection

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val desktopRoot = projectDir.parentFile.parentFile
val avatarWebAssets by tasks.registering(Sync::class) {
    into(layout.buildDirectory.dir("generated/pspl-avatar/main"))
    from(desktopRoot.resolve("public")) {
        include("spatial-avatar.html", "spatial-avatar.mjs", "vrm-springs.mjs", "vrm-spring-clock.mjs", "vrm-spring-pose.mjs", "models.mjs", "tracking.mjs", "local/live2dcubismcore.min.js",
            "green-output.html", "green-output.mjs", "green-controls.mjs", "web-vrm-motion.mjs")
    }
}
val avatarSamplesDir = layout.buildDirectory.dir("generated/pspl-avatar/samples")
val avatarSampleAssets by tasks.registering(Sync::class) {
    into(avatarSamplesDir.map { it.dir("local") })
    val local = desktopRoot.resolve("public/local")
    from(local) {
        val sample = if (local.resolve("spatial-live2d-prepared.zip").isFile) "spatial-live2d-prepared.zip" else "spatial-avatar.zip"
        include(sample, "spatial-avatar.vrm", "live2d-overrides.json", "spatial-*-thumb.*")
    }
}
val releaseModelsDir = layout.buildDirectory.dir("generated/pspl-avatar/release-models")
val prepareReleaseLive2d by tasks.registering {
    val assetUrl = "https://himesakazone.cc/PSPL/models/dafeyu.zip"
    val assetHash = "4ecfdaf0d5cdd7447ebfb9050c8b2d65a30f7f8488a84d309d7de9023ac80321"
    val assetSize = 30_947_883
    val localModel = desktopRoot.resolve("public/local/dafeyu-nose-fixed.zip")
    val packedModel = releaseModelsDir.map { it.file("models/dafeyu.zip") }
    val offline = gradle.startParameter.isOffline
    inputs.property("modelSha256", assetHash)
    inputs.files(localModel)
    outputs.file(packedModel)
    doLast {
        fun matches(data: ByteArray) = data.size == assetSize &&
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)) == assetHash
        val output = packedModel.get().asFile
        if (output.isFile && output.length() == assetSize.toLong() && matches(output.readBytes())) return@doLast
        val bytes = if (localModel.isFile) {
            localModel.inputStream().use { it.readNBytes(assetSize + 1) }
        } else {
            check(!offline) { "大肥鱼资源尚未缓存。请先运行一次联网的 assembleRelease。" }
            val connection = URI(assetUrl).toURL().openConnection() as HttpsURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 45_000
            connection.instanceFollowRedirects = false
            try {
                check(connection.responseCode == 200) { "大肥鱼资源下载失败（HTTP ${connection.responseCode}）。" }
                connection.inputStream.use { it.readNBytes(assetSize + 1) }
            } finally {
                connection.disconnect()
            }
        }
        check(matches(bytes)) { "大肥鱼资源校验失败。请检查构建资源版本。" }
        Files.createDirectories(output.toPath().parent)
        val pending = Files.createTempFile(output.toPath().parent, "dafeyu-", ".zip")
        try {
            Files.write(pending, bytes)
            Files.move(pending, output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(pending)
        }
    }
}
val bilibiliAssetsDir = layout.buildDirectory.dir("generated/pspl-bilibili")
val bilibiliProjectAssets by tasks.registering {
    val projectEnv = desktopRoot.resolve(".env")
    inputs.files(projectEnv)
    outputs.dir(bilibiliAssetsDir)
    doLast {
        val output = bilibiliAssetsDir.get().file("bilibili-project.properties").asFile
        val project = Properties()
        if (projectEnv.isFile) projectEnv.reader(Charsets.UTF_8).use { project.load(it) }
        val settings = Properties()
        for (name in listOf("BILIBILI_APP_ID", "BILIBILI_ACCESS_KEY_ID", "BILIBILI_ACCESS_KEY_SECRET")) {
            val value = project.getProperty(name)?.trim()?.removeSurrounding("\"")?.removeSurrounding("'")
            if (!value.isNullOrBlank()) settings.setProperty(name, value)
        }
        if (settings.size == 3) {
            output.parentFile.mkdirs()
            output.outputStream().use { settings.store(it, null) }
        } else {
            Files.deleteIfExists(output.toPath())
        }
    }
}

android {
    namespace = "com.pspl.spatiallive"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pspl.spatiallive"
        minSdk = 35
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.add("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
    }
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        ndkBuild {
            path = file("src/main/jni/Android.mk")
        }
    }
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/pspl-avatar/main"))
    sourceSets.getByName("main").assets.srcDir(bilibiliAssetsDir)
    sourceSets.getByName("main").assets.srcDir(avatarSamplesDir)
    sourceSets.getByName("release").assets.srcDir(releaseModelsDir)
}

tasks.named("preBuild") { dependsOn(avatarWebAssets, avatarSampleAssets, bilibiliProjectAssets) }
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(prepareReleaseLive2d) }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.okhttp)
    implementation(libs.brotli.decoder)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.androidx.ui.tooling.preview)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
