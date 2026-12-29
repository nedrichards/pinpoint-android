import java.util.Properties

plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}
fun propertiesFrom(name: String) = Properties().apply {
    rootProject.file(name).takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val local = propertiesFrom("local.properties")
val signing = propertiesFrom("keystore.properties")
fun setting(key: String) = providers.gradleProperty(key).orNull ?: local.getProperty(key)
fun keyFile(path: String) = rootProject.file(
    if (path.startsWith("~/")) System.getProperty("user.home") + path.drop(1) else path
)
val production = mapOf(
    "storeFile" to "PINPOINT_KEYSTORE_FILE",
    "storePassword" to "PINPOINT_KEYSTORE_PASSWORD",
    "keyAlias" to "PINPOINT_KEY_ALIAS",
    "keyPassword" to "PINPOINT_KEY_PASSWORD",
).mapValues { (key, env) ->
    setting("pinpoint.$key") ?: signing.getProperty(key) ?: providers.environmentVariable(env).orNull
}
val explicitSigning = production.values.any { it != null }
if (explicitSigning) require(production.values.all { !it.isNullOrBlank() }) {
    "Incomplete Pinpoint production signing configuration"
}
android {
    sourceSets["androidTest"].assets.srcDir(rootProject.file("native/tests/fixtures/media-formats"))
    val debugKey = signingConfigs.getByName("debug").apply {
        setting("androidDebugSigning.storeFile")?.let {
            storeFile = keyFile(it)
            require(storeFile!!.isFile) { "Missing configured debug keystore" }
            storePassword = setting("androidDebugSigning.storePassword") ?: "android"
            keyAlias = setting("androidDebugSigning.keyAlias") ?: "androiddebugkey"
            keyPassword = setting("androidDebugSigning.keyPassword") ?: storePassword
        }
    }
    buildTypes.getByName("release").signingConfig = when {
        explicitSigning -> signingConfigs.create("production") {
            storeFile = keyFile(production.getValue("storeFile")!!)
            storePassword = production["storePassword"]
            keyAlias = production["keyAlias"]
            keyPassword = production["keyPassword"]
        }
        setting("pinpoint.debugSignRelease").toBoolean() -> debugKey
        else -> null
    }
    namespace = "dev.pinpoint"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.nedrichards.pinpoint"
        minSdk = 28
        targetSdk = 37
        versionCode = 2
        versionName = "0.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    sourceSets["main"].jniLibs.srcDir("build/rust")
}
val rust = tasks.register<Exec>("rust") {
    workingDir(rootDir)
    commandLine("./build-native.sh")
    inputs.files(rootProject.fileTree("native") { exclude("target/**") },rootProject.file("build-native.sh"))
    outputs.dir("build/rust")
}
tasks.named("preBuild") { dependsOn(rust) }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    for (lib in listOf("camera-camera2","camera-lifecycle","camera-view"))
        implementation("androidx.camera:$lib:1.5.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
}

val hostBridge = tasks.register<Exec>("hostBridge") {
    workingDir(rootDir)
    commandLine("./build-native.sh", "host")
}
tasks.withType<Test>().configureEach {
    dependsOn(hostBridge)
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("java.library.path",rootProject.file("native/target/debug").absolutePath)
}
dependencies { testImplementation("org.json:json:20250517") }
