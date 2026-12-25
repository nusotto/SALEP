import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.salep.editor"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "app.salep.editor"
        minSdk = 30
        targetSdk = 36
        // The release workflow says which version it is. Android only compares the code: 1.2.3 is 10203.
        versionName = providers.gradleProperty("salepVersion").getOrElse("0.1.0")
        versionCode = versionName!!.split('.').fold(0) { code, part -> code * 100 + part.toInt() }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += cargoTargets.keys }
    }

    androidResources { localeFilters += listOf("en", "tr") }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    testOptions.unitTests.isIncludeAndroidResources = true

    lint { warningsAsErrors = false }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    debugImplementation(libs.compose.test.manifest)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.test.junit4)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.compose.test.junit4)
}

// --- Rust ---------------------------------------------------------------------------------------

/** Android ABI to Rust target. */
val cargoTargets: Map<String, String>
    get() = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")

/** Builds the core for every ABI. Always optimised: a debug build cannot keep up with video. */
abstract class CargoBuild @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input abstract val targets: MapProperty<String, String>

    @get:Input abstract val api: Property<Int>

    @get:Input abstract val ndkVersion: Property<String>

    @get:Internal abstract val ndk: DirectoryProperty

    @get:Internal abstract val workspace: DirectoryProperty

    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        val bin = ndk.get().dir("toolchains/llvm/prebuilt").asFile.listFiles()
            ?.firstOrNull { it.isDirectory }?.resolve("bin")
            ?: throw GradleException("No LLVM toolchain in ${ndk.get()}")
        val suffix = if (System.getProperty("os.name").startsWith("Windows")) ".cmd" else ""
        output.get().asFile.deleteRecursively()
        targets.get().forEach { (abi, target) ->
            val name = target.uppercase().replace('-', '_')
            exec.exec {
                workingDir(workspace)
                environment("CARGO_TARGET_${name}_LINKER", "$bin/$target${api.get()}-clang$suffix")
                // Android 15 and later run on devices with 16 KB memory pages.
                environment("CARGO_TARGET_${name}_RUSTFLAGS", "-Clink-arg=-Wl,-z,max-page-size=16384")
                commandLine("cargo", "build", "--release", "--locked", "-p", "salep-jni", "--target", target)
            }
            workspace.file("target/$target/release/libsalep_jni.so").get().asFile
                .copyTo(output.get().asFile.resolve("$abi/libsalep_jni.so"))
        }
    }
}

val rustSources = files(
    rootDir.resolve("rust-toolchain.toml"),
    fileTree(rootDir.resolve("core")) {
        include("**/*.rs", "**/Cargo.toml", "Cargo.lock")
        exclude("target/**")
    },
)

val cargoBuild by tasks.registering(CargoBuild::class) {
    group = "build"
    description = "Builds the Rust core for Android."
    sources.from(rustSources)
    targets = cargoTargets
    api = android.defaultConfig.minSdk!!
    ndkVersion = android.ndkVersion
    ndk = androidComponents.sdkComponents.ndkDirectory
    workspace = rootDir.resolve("core")
}

androidComponents {
    onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(cargoBuild, CargoBuild::output) }
}

/** The same core built for this computer, so that unit tests exercise it instead of a stand-in. */
val cargoHost by tasks.registering(Exec::class) {
    group = "verification"
    description = "Builds the Rust core for unit tests."
    inputs.files(rustSources).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(rootDir.resolve("core/target/debug")).withPropertyName("library")
    workingDir(rootDir.resolve("core"))
    commandLine("cargo", "build", "--locked", "-p", "salep-jni")
}

val cargoTest by tasks.registering(Exec::class) {
    group = "verification"
    description = "Runs the Rust tests."
    workingDir(rootDir.resolve("core"))
    commandLine("cargo", "test", "--locked", "--workspace")
}

tasks.named("check") { dependsOn(cargoTest) }

tasks.withType<Test>().configureEach {
    dependsOn(cargoHost)
    systemProperty("java.library.path", rootDir.resolve("core/target/debug").path)
    maxHeapSize = "2g"
}
