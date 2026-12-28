import com.android.build.api.artifact.SingleArtifact
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: keystore.properties in the project folder (see keystore.properties.example). Without it: the debug key.
val keystore = rootProject.file("keystore.properties").takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "io.github.mazengomaa.heatblend"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.mazengomaa.heatblend"
        minSdk = 29
        targetSdk = 35
        versionCode = 30
        versionName = "0.9.8-beta"
        ndk {
            abiFilters += "arm64-v8a"
            // The emulator tests on an x86_64 emulator with a simulated camera: ./gradlew connectedDebugAndroidTest -Pemu
            if (project.hasProperty("emu")) abiFilters += "x86_64"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = rootProject.file(keystore.getProperty("storeFile"))
            storePassword = keystore.getProperty("storePassword")
            keyAlias = keystore.getProperty("keyAlias")
            keyPassword = keystore.getProperty("keyPassword")
        }
    }

    // Release: what the phone should run for speed numbers and daily use. Not debuggable (ART runs
    // a debuggable app with fewer optimisations), shrunk and optimised by R8, names kept (proguard-rules.pro).
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }

    // SimCamera and FakeUsbHost serve the JVM tests and the emulator tests.
    sourceSets {
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest").java.srcDir("src/sharedTest/java")
    }

    buildFeatures { compose = true }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true // Robolectric (screenshot tests)
        unitTests.all {
            // Screenshots of the real screens: ./gradlew.bat testDebugUnitTest --tests "*ScreenshotTest" -Pscreens
            it.systemProperty("screens", project.hasProperty("screens"))
            // Only the phone rows whose name matches this regex: -PscreenRows="split|x2.0"
            it.systemProperty("screenRows", project.findProperty("screenRows") ?: "")
            // The whole app on a simulated camera: ./gradlew.bat testDebugUnitTest --tests "*A2bSimTest" -Psim
            it.systemProperty("sim", project.hasProperty("sim"))
            it.systemProperty("roborazzi.test.record", "true")
            it.maxHeapSize = "1536m"
            // JDK 21.0.12's C2 compiler crashes (jvm.dll+0x6afb20, EXCEPTION_ACCESS_VIOLATION) compiling this Robolectric
            // method during the screenshot set; it runs interpreted instead. Since then the same
            // crash hit android.app.QueuedWork::waitToFinish: excluded too.
            it.jvmArgs(
                "-XX:CompileCommand=quiet",
                "-XX:CompileCommand=exclude,org.robolectric.shadows.ShadowSharedPreferences\$ShadowSharedPreferencesEditorImpl::apply",
                "-XX:CompileCommand=exclude,android.app.QueuedWork::waitToFinish",
            )
            // ForbiddenWordsTest reads the sources and SmoothFixtureTest the native fixtures: a C++-only edit must rerun them.
            it.inputs.dir("src/main").withPropertyName("mainSources").withPathSensitivity(PathSensitivity.RELATIVE)
            it.inputs.dir(rootProject.file("native-tests/fixtures")).withPropertyName("nativeFixtures")
                .withPathSensitivity(PathSensitivity.RELATIVE)
            // The screenshot set (~800 Robolectric runs) in one JVM ends in a native crash now and then: fresh JVMs.
            if (project.hasProperty("screens")) it.setForkEvery(150)
        }
    }
}

// ManifestTest reads the merged manifests of both build types: libraries add to the app's own.
androidComponents {
    onVariants { variant ->
        val manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        tasks.withType<Test>().configureEach {
            inputs.file(manifest).withPropertyName("mergedManifest.${variant.name}").withPathSensitivity(PathSensitivity.NONE)
            jvmArgumentProviders.add { listOf("-DmergedManifest.${variant.name}=${manifest.get().asFile.path}") }
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
