import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // Firebase (AI Logic, App Check). Reads app/google-services.json.
    alias(libs.plugins.google.services)
}

// Values that must not go into the public repository live in local.properties (never committed):
//   natureask.appCheckDebugSecret=...  App Check debug token registered in the Firebase console
//                                      (App Check > Apps > Manage debug tokens). Optional.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun localProp(key: String): String = (localProps.getProperty(key) ?: "").trim()
fun quoted(v: String): String = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// 지금 AAB(bundle*) 를 만드는 중인가. Luna Talk 와 같은 방식으로 ABI 를 제한한다.
//  - AAB: splits 를 끄고 ndk.abiFilters 로 ABI 를 제한한다(Play 가 ABI 별로 나눠 준다).
//  - APK: splits.abi 로 ABI 별 APK 를 만든다(ONE store 등).
// ONNX Runtime .so 가 ABI 마다 24~40MB 라 x86(32비트)를 빼는 것만으로 40MB 가 준다.
val buildingBundle = gradle.startParameter.taskNames.any {
    it.contains("bundle", ignoreCase = true)
}
val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

// Build number shown at the bottom of the home and result screens.
val devBuild = 50

android {
    namespace = "aromisoft.android.product.speciesid"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "aromisoft.android.product.speciesid"
        minSdk = 29
        targetSdk = 36
        versionCode = 18
        versionName = "1.0.0-hackathon"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("int", "DEV_BUILD", "$devBuild")
        // Hybrid AI (Firebase AI Logic). Cloud model names are set only here.
        //  - verify: on-device Gemini Nano 4 first; phones without it fall back to this cloud model.
        //  - expert: cloud first; without internet it falls back to the on-device model.
        //  gemini-3.8-flash took 36-176 s on a real device; flash-lite answers in about 3 s.
        buildConfigField("String", "AI_VERIFY_CLOUD_MODEL", "\"gemini-3.5-flash-lite\"")
        buildConfigField("String", "AI_EXPERT_CLOUD_MODEL", "\"gemini-3.5-flash-lite\"")
        buildConfigField("String", "APPCHECK_DEBUG_SECRET", quoted(localProp("natureask.appCheckDebugSecret")))

        ndk {
            if (buildingBundle) {
                abiFilters += supportedAbis
            }
        }
    }

    splits {
        abi {
            isEnable = !buildingBundle
            reset()
            include(*supportedAbis.toTypedArray())
            isUniversalApk = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            // Debug builds (including the hackathon test APK) use the App Check debug provider.
            buildConfigField("boolean", "APPCHECK_DEBUG", "true")
        }
        release {
            // Release builds use Play Integrity.
            buildConfigField("boolean", "APPCHECK_DEBUG", "false")
            // R8 축소·최적화·난독화 (Luna Talk 와 같다).
            // ONNX Runtime 의 JNI 가 이름으로 찾는 클래스는 proguard-rules.pro 에서 keep 한다.
            // 디버그 빌드는 R8 이 돌지 않으므로 반드시 release 빌드로도 확인할 것.
            isMinifyEnabled = true
            isShrinkResources = true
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

    androidResources {
        // 모델(.onnx)과 팩 이진 파일은 압축하지 않는다. 압축하면 APK 크기는 거의 그대로인데
        // 처음 실행할 때 압축을 푸는 시간과 메모리가 더 든다.
        noCompress += listOf("onnx", "bin")
    }

    packaging {
        jniLibs {
            // ONNX Runtime .so 를 압축하지 않고 페이지 경계에 맞춰 담는다(16 KB 페이지 대응).
            useLegacyPackaging = false
        }
    }

    testOptions {
        unitTests {
            // JVM 테스트에서 android.* 스텁이 예외 대신 기본값을 돌려주게 한다(Log 등).
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    implementation(libs.recyclerview)
    implementation(libs.exifinterface)
    implementation(libs.onnxruntime.android)

    // Hybrid AI: Firebase AI Logic + on-device inference extension + App Check
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.ai)
    // generateContentStream returns a Reactive Streams Publisher (streamed Ask answers)
    implementation(libs.reactive.streams)
    // Remote Config: cloud model names and routing switches can change without an app update.
    implementation(libs.firebase.config)
    implementation(libs.firebase.ai.ondevice)
    implementation(libs.firebase.appcheck.playintegrity)
    // The debug provider is not used by release builds (APPCHECK_DEBUG=false); it is linked so one class can choose.
    implementation(libs.firebase.appcheck.debug)
    implementation(libs.guava)

    testImplementation(libs.junit)
    // android.jar 의 org.json 은 JVM 테스트에서 스텁이라 실제 구현을 넣는다.
    testImplementation(libs.org.json)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}
