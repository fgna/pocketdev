plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Android itself for Robolectric. Loaded by Gradle, so it is cached and verified like every other dependency
// instead of being downloaded from Maven Central during each test run.
val robolectricAndroid by configurations.creating { isTransitive = false }
val newerConscrypt by configurations.creating { isTransitive = false }
val prepareRobolectricAndroid by tasks.registering(Sync::class) {
    from(robolectricAndroid)
    into(layout.buildDirectory.dir("robolectric-android"))
}

/** The commit and its date, for example "c0e9798 · 2026-12-25". Empty without Git. */
fun sourceCommit(): String {
    if (!rootDir.resolve(".git").exists()) return ""
    fun git(vararg arguments: String) = runCatching {
        providers.exec {
            workingDir = rootDir
            commandLine("git", *arguments)
        }.standardOutput.asText.get().trim()
    }.getOrNull()
    val commit = git("show", "-s", "--abbrev=7", "--date=short", "--format=%h %cd", "HEAD")?.replace(" ", " · ") ?: return ""
    val changes = git("--no-optional-locks", "status", "--porcelain", "--untracked-files=no")
    return if (changes.isNullOrEmpty()) commit else "$commit · with local changes"
}

/** Without it, minutes pass without a word. */
class TestProgress(private val logger: Logger) : TestListener {
    private var finished = 0

    override fun beforeSuite(suite: TestDescriptor) = Unit
    override fun beforeTest(test: TestDescriptor) = Unit
    override fun afterTest(test: TestDescriptor, result: TestResult) {
        if (++finished % 50 == 0) logger.lifecycle("$finished tests finished")
    }
    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent == null) logger.lifecycle("${result.testCount} tests: ${result.failedTestCount} failed, ${result.skippedTestCount} skipped")
    }
}

android {
    namespace = "de.fgna.pocketdev"
    compileSdk = 37

    defaultConfig {
        applicationId = "de.fgna.pocketdev"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // An encrypted dependency list readable only by Google; F-Droid rejects APKs that contain it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        debug {
            // Its version stays the same for many builds.
            buildConfigField("String", "COMMIT", "\"${sourceCommit()}\"")
        }
        release {
            // The embedded commit would depend on how the source was checked out.
            vcsInfo.include = false
            buildConfigField("String", "COMMIT", "\"\"")
        }
    }

    // Nightshift and its installation are plain files. The app brings along the version that fits to it.
    sourceSets.named("main") {
        assets.directories += listOf("src", "setup").map { rootDir.resolve("server/nightshift/$it").path }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // Every Bouncy Castle archive carries the same license file.
        resources.excludes += "META-INF/LICENSE.md"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // CI keeps only the log, so a failure must explain itself there.
        unitTests.all {
            // Most tests wait for a local SSH server or for the screen, so several classes run at once.
            it.maxParallelForks = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            // A test process lives only for minutes, too short for thorough optimization to pay off.
            it.jvmArgs("-XX:TieredStopAtLevel=1")
            it.addTestListener(TestProgress(it.logger))
            // Tests write Git settings into their own home directory, also where Nightshift sets this to a file that all of them would share.
            it.environment.remove("GIT_CONFIG_GLOBAL")
            it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            it.dependsOn(prepareRobolectricAndroid)
            it.systemProperty("robolectric.offline", "true")
            it.inputs.files(newerConscrypt)
            it.jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dpocketdev.newer.conscrypt=${newerConscrypt.asPath}") })
            it.systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-android").get().asFile.path)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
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
    // The version that this Robolectric release needs for the sdk = [35] of the tests.
    robolectricAndroid("org.robolectric:android-all-instrumented:15-robolectric-13954326-i7")
    // Robolectric brings an older one without Ed25519. A test uses this one in a process of its own.
    newerConscrypt("org.conscrypt:conscrypt-openjdk-uber:2.6.3")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
