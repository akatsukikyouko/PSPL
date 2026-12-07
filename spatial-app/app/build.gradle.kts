import java.nio.file.Files
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val desktopRoot = rootProject.projectDir.parentFile
val avatarWebAssets by tasks.registering(Sync::class) {
    into(layout.buildDirectory.dir("generated/pspl-avatar/main"))
    from(desktopRoot.resolve("public")) {
        include("spatial-avatar.html", "spatial-avatar.mjs", "vrm-springs.mjs", "vrm-spring-clock.mjs", "vrm-spring-pose.mjs", "models.mjs", "tracking.mjs", "local/live2dcubismcore.min.js",
            "green-output.html", "green-output.mjs", "green-controls.mjs", "web-vrm-motion.mjs")
    }
    into("vendor") {
        from(desktopRoot.resolve("node_modules/pixi.js/dist/browser/pixi.min.js")) { rename { "pixi.js" } }
        from(desktopRoot.resolve("node_modules/pixi-live2d-display/dist/cubism4.min.js")) { rename { "cubism.js" } }
        from(desktopRoot.resolve("node_modules/three/build")) { include("three.module.js", "three.core.js") }
        from(desktopRoot.resolve("node_modules/three/examples/jsm/loaders/GLTFLoader.js")) { into("loaders") }
        from(desktopRoot.resolve("node_modules/three/examples/jsm/utils/BufferGeometryUtils.js")) { into("utils") }
        from(desktopRoot.resolve("node_modules/@pixiv/three-vrm/lib/three-vrm.module.min.js")) { rename { "three-vrm.js" } }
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
        versionCode = 1
        versionName = "1.0"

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
}

tasks.named("preBuild") { dependsOn(avatarWebAssets, avatarSampleAssets, bilibiliProjectAssets) }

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
