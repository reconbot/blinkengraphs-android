plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

val versionText = rootDir.resolve("version.txt").readText().trim()

android {
    namespace = "app.blinkengraphs"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "net.rbrtr.blinkengraphs"
        // Os.recvmsg, which reads the routers' replies of a Hop Trace, came with 31.
        minSdk = 31
        targetSdk = 37
        versionName = versionText
        // Each release's must be higher than the last's, and is at most 2,100,000,000: 1.2.3 is 1002003.
        versionCode = versionText.split('.').map { it.toInt() }.let { (a, b, c) -> a * 1_000_000 + b * 1000 + c }
        buildConfigField("String", "SPEC", "\"${specVersion()}\"")
    }

    buildFeatures { compose = true; buildConfig = true }

    buildTypes {
        // Unsigned: release.yml signs it in a job that runs none of this repo's code (docs/adr/0008).
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    packaging { resources { excludes += listOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/**", "DebugProbesKt.bin") } }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Robolectric downloads Android itself while the tests run: from the mirror too (settings.gradle.kts).
            all {
                it.systemProperty("robolectric.dependency.repo.id", "maven-central-mirror")
                it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            }
        }
    }
    lint {
        warningsAsErrors = true
        // A new library's release is no fault of the change being checked; and Words takes its size and color, given at nearly every call, before its modifier.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "ModifierParameter")
    }
}

kotlin { compilerOptions { allWarningsAsErrors = true } }

/** The spec's release this pins, as its own manifest says. */
fun specVersion() = Regex("\"\\.\": *\"([^\"]+)\"").find(rootDir.resolve("spec/.release-please-manifest.json").readText())!!.groupValues[1]

/** The spec's data and this repo's own documents, which the app reads as assets. */
abstract class SpecAssets : DefaultTask() {
    @get:Inject abstract val files: FileSystemOperations
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val spec: DirectoryProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val documents: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun copy() {
        files.sync {
            from(spec) { include("defaults.json", "check-up.json", "tokens/**/*.json"); into("spec") }
            from(documents)
            into(output)
        }
    }
}

/** The spec's icon, drawn with nothing but rectangles, as Android's adaptive one: its tile is the background, its bars the foreground. */
abstract class LauncherIcon : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val svg: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun draw() {
        val rects = Regex("<rect ([^>]*?)/?>").findAll(svg.get().asFile.readText()).map { m ->
            Regex("([a-z-]+)=\"([^\"]*)\"").findAll(m.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
        }.toList()
        check(rects.size > 1) { "brand/icon.svg is no longer a tile and bars" }
        val size = rects.first().getValue("width").toFloat()
        // Launchers may crop to the middle 66 of 108: https://developer.android.com/develop/ui/views/launch/icon_design_adaptive
        val scale = SAFE / size
        val offset = (108 - SAFE) / 2
        fun bars(fill: (Map<String, String>) -> String) = rects.drop(1).joinToString("\n") { r ->
            fun n(name: String) = (r[name]?.toFloat() ?: 0f) * scale
            val w = n("width"); val h = n("height"); val c = n("rx")
            "    <path android:fillColor=\"${fill(r)}\" android:pathData=\"M${n("x") + offset + c},${n("y") + offset}h${w - 2 * c}a$c,$c 0 0 1 $c,${c}v${h - 2 * c}a$c,$c 0 0 1 ${-c},${c}h${2 * c - w}a$c,$c 0 0 1 ${-c},${-c}v${2 * c - h}a$c,$c 0 0 1 $c,${-c}z\" />"
        }
        fun vector(body: String) = "<vector xmlns:android=\"http://schemas.android.com/apk/res/android\" android:width=\"108dp\" android:height=\"108dp\" android:viewportWidth=\"108\" android:viewportHeight=\"108\">\n$body\n</vector>\n"
        fun write(path: String, text: String) = output.get().file(path).asFile.run { parentFile.mkdirs(); writeText("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n$text") }
        write("drawable/ic_launcher_foreground.xml", vector(bars { it.getValue("fill") }))
        write("drawable/ic_launcher_monochrome.xml", vector(bars { "#FFFFFFFF" }))
        write("values/ic_launcher.xml", "<resources><color name=\"ic_launcher_background\">${rects.first().getValue("fill")}</color></resources>\n")
        write("mipmap-anydpi/ic_launcher.xml", """<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
""")
    }

    private companion object { const val SAFE = 62f }
}

val specAssets = tasks.register<SpecAssets>("specAssets") {
    spec = rootDir.resolve("spec")
    documents.from(rootDir.resolve("LICENSE"), rootDir.resolve("licenses/Apache-2.0.txt"), rootDir.resolve("licenses/re2j.txt"), rootDir.resolve("licenses/brotli.txt"))
}
val launcherIcon = tasks.register<LauncherIcon>("launcherIcon") { svg = rootDir.resolve("spec/brand/icon.svg") }
androidComponents {
    onVariants {
        it.sources.assets?.addGeneratedSourceDirectory(specAssets, SpecAssets::output)
        it.sources.res?.addGeneratedSourceDirectory(launcherIcon, LauncherIcon::output)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":lookups"))
    implementation(libs.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
}
