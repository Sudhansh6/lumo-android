import javax.inject.Inject
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.sudhansh6.lumo"
    compileSdk = 34

    lint {
        // READ_LOGS is granted over adb on this personal device; ChromeOS is not a target.
        disable += setOf("ProtectedPermissions", "PermissionImpliesUnsupportedChromeOsHardware")
        // Android 10 phone: calls above API 29 must fail the build, not crash at runtime.
        fatal += setOf("NewApi")
        abortOnError = true
    }

    defaultConfig {
        applicationId = "com.sudhansh6.lumo"
        manifestPlaceholders["lumoAppLabel"] = "Lumo"
        minSdk = 29
        targetSdk = 34
        // Every build is a release: 1.0.<minutes since 2026-11-01>, shown in Settings as "Lumo 1.0 · built <date>".
        val buildMinutes = ((System.currentTimeMillis() - 1_793_491_200_000L) / 60_000L).toInt()
        versionCode = 100_000 + buildMinutes
        versionName = "1.0.$buildMinutes"
        // The bundled on-device speech library targets the S9's 64-bit ABI only.
        ndk { abiFilters += "arm64-v8a" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
        }
    }

    val previewSigning = signingConfigs.create("preview") {
        val propertiesFile = rootProject.file(".local-signing/preview.properties")
        if (propertiesFile.isFile) {
            val properties = Properties().apply { propertiesFile.inputStream().use(::load) }
            storeFile = rootProject.file(".local-signing/lumo-preview.p12")
            storePassword = properties.getProperty("storePassword")
            keyPassword = properties.getProperty("keyPassword")
            keyAlias = properties.getProperty("keyAlias")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            manifestPlaceholders["lumoAppLabel"] = "Lumo Preview"
            signingConfig = previewSigning
            matchingFallbacks += "release"
        }
    }
}

// Specs on the phone (docs/RULES.md): docs/**/*.md ship as read-only assets under assets/docs, and
// MindRuntime.prepare mirrors them to files/mind/docs. Images, scripts and SECURITY_AUDIT.md stay out (its open
// findings would be readable by any app: base.apk is world-readable).
abstract class BundleDocs : DefaultTask() {
    @get:Internal abstract val docsDir: DirectoryProperty
    @get:Input abstract val includes: ListProperty<String>
    @get:Input abstract val excludes: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val docs: FileTree
        get() {
            // Read the task properties first: inside matching {}, `includes`/`excludes` resolve to PatternFilterable's own.
            val inc = includes.get()
            val exc = excludes.get()
            return docsDir.asFileTree.matching { include(inc); exclude(exc) }
        }

    @TaskAction
    fun bundle() {
        val tree = docs
        val target = outputDir.dir("docs")
        fs.sync {
            from(tree)
            into(target)
            includeEmptyDirs = false
        }
    }
}

val bundleDocs = tasks.register<BundleDocs>("bundleDocs") {
    docsDir.set(rootProject.layout.projectDirectory.dir("docs"))
    // Only the product spec ships to the phone (the user: the compiled feature list is the spec; handoffs stay on the Mac).
    includes.set(listOf("SPEC.md"))
    excludes.set(listOf("SECURITY_AUDIT.md", "research/img/**", "**/__pycache__/**"))
    outputDir.set(layout.buildDirectory.dir("generated/docsAssets"))
}

androidComponents {
    onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(bundleDocs, BundleDocs::outputDir) }
}


dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-video:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.zxing:core:3.5.3") // Maven Central; in-process QR decoding, no scanner service.
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // The optional SDK uses newer Kotlin metadata; the app calls its pinned JVM ABI at runtime.
    runtimeOnly("com.google.ai.edge.litertlm:litertlm-android:0.17.0-alpha1") {
        // Do not let this optional runtime upgrade the app's Kotlin stdlib via kotlin-reflect.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    }
    runtimeOnly("org.jetbrains.kotlin:kotlin-reflect:2.0.21")
    // S: "Use this phone's Google account" for Gmail (Identity Authorization API, gmail.readonly).
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("com.google.mediapipe:tasks-text:0.10.14") {
        exclude(group = "com.google.auto.value", module = "auto-value")
    }
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.0.21")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
