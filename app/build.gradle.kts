plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "de.fgna.pocketdev"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "de.fgna.pocketdev"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // An encrypted dependency list readable only by Google; F-Droid rejects APKs that contain it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        release {
            // The embedded commit would depend on how the source was checked out.
            vcsInfo.include = false
        }
    }

    buildFeatures {
        compose = true
        aidl = true
    }

    packaging {
        // Every Bouncy Castle archive carries the same license file.
        resources.excludes += "META-INF/LICENSE.md"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // CI keeps only the log, so a failure must explain itself there.
        unitTests.all { it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The tests of local models run the real engine on the development computer, if it can compile it.
val hostLlama = layout.buildDirectory.dir("host-llama")
val javaHome = File(System.getProperty("java.home"))
val hostCompilers = listOf("cmake", "make", "c++", "cc").all { tool -> System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, tool).canExecute() } }
val canBuildHostLlama = hostCompilers && System.getProperty("os.name") == "Linux" && System.getProperty("os.arch") == "amd64" && File(javaHome, "include/jni.h").isFile

val configureHostLlama by tasks.registering(Exec::class) {
    enabled = canBuildHostLlama
    inputs.file("src/main/cpp/CMakeLists.txt")
    outputs.file(hostLlama.map { it.file("Makefile") })
    commandLine(
        "cmake", "-S", file("src/main/cpp"), "-B", hostLlama.get().asFile, "-G", "Unix Makefiles",
        "-DCMAKE_CXX_FLAGS=-I$javaHome/include -I$javaHome/include/linux",
    )
}
val buildHostLlama by tasks.registering(Exec::class) {
    enabled = canBuildHostLlama
    dependsOn(configureHostLlama)
    inputs.dir("src/main/cpp")
    outputs.file(hostLlama.map { it.file("libpocketdev-llama.so") })
    commandLine("cmake", "--build", hostLlama.get().asFile, "--parallel", Runtime.getRuntime().availableProcessors())
}
tasks.withType<Test>().configureEach {
    dependsOn(buildHostLlama)
    if (canBuildHostLlama) systemProperty("pocketdev.llama", hostLlama.get().file("libpocketdev-llama.so").asFile.path)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.08.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.hierynomus:sshj:0.40.0")
    constraints {
        // SSHJ still asks for 1.80, which has known vulnerabilities.
        for (module in listOf("bcprov", "bcpkix", "bcutil")) implementation("org.bouncycastle:$module-jdk18on:1.87")
    }
    // Part of SSHJ anyway; also used directly to read private keys.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.google.code.gson:gson:2.13.2")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
