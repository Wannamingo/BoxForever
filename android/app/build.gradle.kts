import java.util.Properties
import java.security.MessageDigest
import java.net.URI
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  id("com.android.application")
  id("org.jetbrains.kotlin.android")
  id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropertiesFile = rootProject.file("key.properties")
val keystoreProperties = Properties()
val hasKeystoreProperties = keystorePropertiesFile.exists()

if (hasKeystoreProperties) {
  keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

val hasReleaseKeystore = hasKeystoreProperties &&
  listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all {
    !keystoreProperties.getProperty(it).isNullOrBlank()
  }

val compactQa = providers.gradleProperty("boxForeverCompactQa").orNull == "true"
val boxForeverBridge = providers.gradleProperty("boxForeverBridge").orNull == "true"
val httpXisoPrototype = providers.gradleProperty("boxForeverHttpXisoPrototype").orNull == "true"
val frameGenerationQa = providers.gradleProperty("boxForeverFrameGenerationQa").orNull == "true"
val frameGenerationRelease = providers.gradleProperty("boxForeverFrameGenerationRelease").orNull == "true"
val fullFexQaId = "io.github.wannamingo.boxforever.fexp0full"
val fullFexQa = providers.gradleProperty("hakuxApplicationId").orNull == fullFexQaId
require(!frameGenerationQa || providers.gradleProperty("hakuxApplicationId").orNull in setOf(
  "io.github.wannamingo.boxforever.zerofg", "io.github.wannamingo.boxforever.zerofgadaptive", fullFexQaId,
)) { "ZeroFG requires its isolated QA package" }
val traceApuIdle = providers.gradleProperty("boxForeverTraceApuIdle").orNull == "true"
val onlineM0 = providers.gradleProperty("boxForeverOnlineM0").orNull == "true"
val onlineOrigin = providers.gradleProperty("boxForeverOnlineOrigin").getOrElse("")
val onlineVoice = providers.gradleProperty("boxForeverOnlineVoice").orNull == "true"
val onlineProduction = providers.gradleProperty("boxForeverOnlineProduction").orNull == "true"
val publicApplicationId = "io.github.wannamingo.boxforever"
require(!fullFexQa || (frameGenerationQa && onlineVoice && onlineOrigin == "https://boxforever.net" &&
  !onlineProduction && !onlineM0 && !boxForeverBridge && !httpXisoPrototype)) {
  "Full FEX QA requires ZeroFG, Online and voice on the isolated HTTPS profile"
}
require(!onlineVoice || onlineOrigin.isNotEmpty()) { "Room voice needs a configured room service" }
val onlineEndpoint = onlineOrigin.takeIf(String::isNotEmpty)?.let(::URI)
val onlinePackage = providers.gradleProperty("hakuxApplicationId").orNull
require(!onlineProduction || (onlineEndpoint?.scheme == "https" && onlineVoice &&
  (onlinePackage == null || onlinePackage == publicApplicationId) && !boxForeverBridge && !httpXisoPrototype)) {
  "Production Online requires the BoxForever package, an HTTPS origin and room voice"
}
require(!onlineM0 || providers.gradleProperty("hakuxApplicationId").orNull ==
  "io.github.wannamingo.boxforever.onlinem0") { "Online M0 requires the isolated QA package" }
val onlineLoopbackPackages = setOf("io.github.wannamingo.boxforever.onlinem1", "io.github.wannamingo.boxforever.onlinem2")
require(onlineEndpoint == null || (!onlineM0 &&
  (onlineProduction || fullFexQa || onlinePackage in onlineLoopbackPackages || onlinePackage in setOf("io.github.wannamingo.boxforever.onlinem1https","io.github.wannamingo.boxforever.qa327")))) {
  "Online rooms require an isolated QA package"
}
val onlineLoopback = onlineEndpoint?.let { it.scheme == "http" && it.host == "127.0.0.1" } == true
require(!onlineLoopback || onlinePackage in onlineLoopbackPackages) {
  "Loopback is reserved for the loopback QA packages"
}
require(onlineEndpoint == null || ((onlineEndpoint.scheme == "https" || onlineLoopback) &&
  onlineEndpoint.host != null && onlineEndpoint.path.isEmpty() && onlineEndpoint.userInfo == null &&
  onlineEndpoint.query == null && onlineEndpoint.fragment == null && onlineEndpoint.port != 0 &&
  onlineEndpoint.port <= 65535 && (onlineLoopback || onlineEndpoint.port in setOf(-1, 443)))) {
  "Online rooms require an HTTPS origin on port 443 or a loopback QA origin"
}
val compatibilityUrl = providers.gradleProperty("boxForeverCompatibilityUrl")
  .getOrElse("https://boxforever.net/games/")
val compatibilityReportUrl = providers.gradleProperty("boxForeverCompatibilityReportUrl")
  .getOrElse("https://boxforever.net/api/reports")
require(!compatibilityReportUrl.any { it == '"' || it == '\\' || it.isWhitespace() })
// The APK can include the assets and libraries while the selected core was
// built without their entry points. Check the prebuilt input before packaging.
val compatibilityCoreHash = run {
  val libs = file("src/main/jniLibs/arm64-v8a")
  val core = libs.resolve("libhakuxcore.so").readBytes()
  val needsFg = frameGenerationQa || (frameGenerationRelease && !boxForeverBridge)
  val needsRooms = onlineM0 || onlineEndpoint != null
  if (needsFg || needsRooms) {
    // Cheap preflight on NUL-terminated ELF names. The P0 artifact checks
    // also verify the exported symbol and DT_NEEDED using llvm-readelf.
    val symbols = core.toString(Charsets.ISO_8859_1)
    if (needsFg) {
      require(symbols.contains("Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetFrameGeneration\u0000")) {
        "ZeroFG needs a core built with HAKUX_ZEROFG_DIR (nativeSetFrameGeneration missing)"
      }
    }
    if (needsRooms) {
      require(libs.resolve("libdatachannel.so").isFile && symbols.contains("libdatachannel.so\u0000") &&
        symbols.contains("rtcCreatePeerConnection\u0000")) {
        "Online needs libdatachannel.so and a core built with HAKUX_ONLINE_M0"
      }
    }
  }
  MessageDigest.getInstance("SHA-256").digest(core).joinToString("") { "%02x".format(it) }
}
if (compatibilityUrl.isNotEmpty()) {
  require(!compatibilityUrl.any { it == '"' || it == '\\' || it.isWhitespace() })
}
val slangJniDirectory = providers.gradleProperty("boxForeverSlangJniLibs").orNull?.let { file(it) }
if (slangJniDirectory != null) {
  require(slangJniDirectory.resolve("arm64-v8a/liblibrashader_capi.so").isFile) {
    "boxForeverSlangJniLibs must contain arm64-v8a/liblibrashader_capi.so"
  }
}

android {
  namespace = "com.rfandango.haku_x"
  compileSdk = 36
  buildToolsVersion = "36.1.0"
  ndkVersion = "29.0.14206865"

  defaultConfig {
    applicationId = providers.gradleProperty("hakuxApplicationId")
      .getOrElse(if (boxForeverBridge) "com.rfandango.haku_x" else publicApplicationId)
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    minSdk = 28
    targetSdk = 36

    versionCode = if (boxForeverBridge) 42 else 73
    versionName = if (boxForeverBridge) "1.9.1" else "4.0.0"
    buildConfigField("boolean", "BOX_FOREVER_BRIDGE", boxForeverBridge.toString())
    buildConfigField("boolean", "HTTP_XISO_PROTOTYPE", httpXisoPrototype.toString())
    buildConfigField("boolean", "TRACE_APU_IDLE", traceApuIdle.toString())
    buildConfigField("boolean", "ONLINE_M0", onlineM0.toString())
    buildConfigField("boolean", "ONLINE_VOICE", (onlineVoice && !onlineProduction).toString())
    buildConfigField("String", "ONLINE_ORIGIN", "\"${if (onlineProduction) "" else onlineOrigin}\"")
    manifestPlaceholders["boxForeverOnlineHost"] =
      if (onlineProduction) "online.disabled.invalid" else onlineEndpoint?.host ?: "online.disabled.invalid"
    manifestPlaceholders["boxForeverOnlineScheme"] = if (onlineLoopback) "boxforever-online-qa" else "boxforever-online-disabled"
    manifestPlaceholders["boxForeverOnlineEnabled"] = (onlineEndpoint != null && !onlineProduction).toString()
    buildConfigField("boolean", "FRAME_GENERATION_AVAILABLE", "false")
    buildConfigField("boolean", "SLANG_PRESETS", (slangJniDirectory != null).toString())
    buildConfigField("String", "COMPATIBILITY_CATALOG_URL", "\"$compatibilityUrl\"")
    buildConfigField("String", "COMPATIBILITY_REPORT_URL", "\"$compatibilityReportUrl\"")
    buildConfigField("String", "COMPATIBILITY_CORE_SHA256", "\"$compatibilityCoreHash\"")
    manifestPlaceholders["boxForeverCleartext"] = (httpXisoPrototype || onlineLoopback).toString()
    manifestPlaceholders["YANDEX_CLIENT_ID"] = "479cc0faa6714f2eb95b7f76760edd5e"

    ndk {
      abiFilters += listOf("arm64-v8a")
    }
    // The native core (libhakuxcore.so, libSDL3.so) comes prebuilt in
    // src/main/jniLibs from native/ (tools/native/app-libs.sh); the app
    // builds no native code of its own.

  }

  signingConfigs {
    if (hasReleaseKeystore) {
      create("release") {
        storeFile = file(keystoreProperties.getProperty("storeFile"))
        storePassword = keystoreProperties.getProperty("storePassword")
        keyAlias = keystoreProperties.getProperty("keyAlias")
        keyPassword = keystoreProperties.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    debug {
      applicationIdSuffix = ".debug"
      resValue("string", "app_name", when {
        fullFexQa -> "BoxForever FEX QA"
        frameGenerationQa -> "BoxForever ZeroFG QA"
        else -> "BoxForever Debug"
      })
      buildConfigField("boolean", "FRAME_GENERATION_AVAILABLE", frameGenerationQa.toString())
      if (frameGenerationQa) versionNameSuffix = if (fullFexQa) "-FEX-P0-QA" else "-ZeroFG-QA"
      ndk {
        debugSymbolLevel = "NONE"
      }
      // A debuggable app is never compiled ahead of time: its Kotlin runs in
      // ART's interpreter until the JIT picks it up. Unshrunk (28 MB of dex),
      // the interpreter's method and field caches kept missing, and the
      // library stuttered on fast scrolls. R8 shrinks and optimizes it as in
      // release; names are kept (proguard-debug.pro).
      // Instrumentation calls app symbols that R8 may inline or remove in a standalone APK.
      isShrinkResources = compactQa
      isMinifyEnabled = providers.gradleProperty("boxForeverUiTests").orNull != "true"
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
        "proguard-debug.pro"
      )
    }
    release {
      resValue("string", "app_name", providers.gradleProperty("hakuxAppName").getOrElse("BoxForever"))
      isDebuggable = false
      isShrinkResources = true
      isMinifyEnabled = true
      buildConfigField("boolean", "FRAME_GENERATION_AVAILABLE", (frameGenerationRelease && !boxForeverBridge).toString())
      if (onlineProduction) {
        buildConfigField("boolean", "ONLINE_VOICE", "true")
        buildConfigField("String", "ONLINE_ORIGIN", "\"$onlineOrigin\"")
        manifestPlaceholders["boxForeverOnlineEnabled"] = "true"
        manifestPlaceholders["boxForeverOnlineHost"] = checkNotNull(onlineEndpoint?.host)
      }
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro"
      )
      if (hasReleaseKeystore) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
  }


  packaging {
    resources.excludes += setOf(
      "**/*.md",
      "META-INF/LICENSE*",
      "META-INF/NOTICE*"
    )
    jniLibs.useLegacyPackaging = true
    // Keep originals outside the APK. Retain the exact pre-hashed core bytes.
    jniLibs.keepDebugSymbols += setOf("**/libhakuxcore.so", "**/liblibrashader_capi.so",
      "**/liblivekit_ffi.so", "**/liblkjingle_peerconnection_so.so", "**/libjnidispatch.so",
      "**/lib*_hook.so", "**/libVkLayer_khronos_validation.so")
    if (compactQa) jniLibs.excludes += "**/libVkLayer_khronos_validation.so"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }

  buildFeatures {
    compose = true
    buildConfig = true    // BuildConfig.DEBUG: what only debug builds show (the hitch line)
  }

  // The repository's mods/ folder as assets/mods (syncModAssets below).
  sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/modAssets").get().asFile)
  slangJniDirectory?.let { sourceSets.getByName("main").jniLibs.srcDir(it) }
  sourceSets.getByName("main").java.srcDir(if (onlineVoice) "src/voiceEnabled/java" else "src/voiceDisabled/java")
  if (onlineVoice) {
    if (!onlineProduction) sourceSets.getByName("debug").manifest.srcFile("src/voiceEnabled/AndroidManifest.xml")
    sourceSets.getByName("release").manifest.srcFile("src/voiceEnabled/AndroidManifest.xml")
  }
  if (frameGenerationQa) sourceSets.getByName("debug").assets.srcDir("src/zeroFgQa/assets")
  if (frameGenerationRelease && !boxForeverBridge) sourceSets.getByName("release").assets.srcDir("src/zeroFgQa/assets")
}

// The repository's mods/ folder (mods and cheats per game: mods/README.md),
// packed as the APK's assets/mods for the library's Mods & cheats; its
// README stays out.
val syncModAssets = tasks.register<Sync>("syncModAssets") {
  from(rootProject.file("../mods")) { exclude("README.md") }
  into(layout.buildDirectory.dir("generated/modAssets/mods"))
}
tasks.named("preBuild") { dependsOn(syncModAssets) }

dependencies {
  implementation("com.google.mlkit:translate:17.0.3")
  implementation("com.google.mlkit:text-recognition:16.0.1")
  implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
  val ortAar = providers.gradleProperty("boxForeverOrtAar").orNull
  if (ortAar != null) implementation(files(ortAar))
  else implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
  if (onlineVoice) implementation("io.livekit:livekit-android:2.30.0")
  implementation("androidx.core:core-ktx:1.15.0")
  implementation("androidx.documentfile:documentfile:1.0.1")
  implementation("com.squareup.okhttp3:okhttp:4.12.0")
  implementation("com.google.zxing:core:3.5.4")
  implementation("com.hierynomus:smbj:0.15.0")
  runtimeOnly("org.slf4j:slf4j-nop:2.0.18")
  implementation("com.google.android.gms:play-services-auth:22.0.0")
  implementation("com.yandex.android:authsdk:3.1.3")
  implementation("org.jetbrains.kotlin:kotlin-parcelize-runtime:2.2.21")

  // The UI: Jetpack Compose with Material 3.
  implementation(platform("androidx.compose:compose-bom:2025.06.00"))
  implementation("androidx.compose.ui:ui")
  implementation("androidx.compose.ui:ui-tooling-preview")
  implementation("androidx.compose.material3:material3")
  implementation("androidx.compose.material:material-icons-core")
  implementation("androidx.activity:activity-compose:1.10.1")
  implementation("androidx.navigation:navigation-compose:2.9.0")
  implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
  implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
  debugImplementation("androidx.compose.ui:ui-tooling")

  androidTestImplementation(platform("androidx.compose:compose-bom:2025.06.00"))
  androidTestImplementation("androidx.compose.ui:ui-test-junit4")
  androidTestImplementation("androidx.test:runner:1.6.2")
  androidTestImplementation("androidx.test.ext:junit:1.2.1")

  // JVM unit tests (the hard disk image formats: data/hdd)
  testImplementation("junit:junit:4.13.2")
  testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
  testImplementation("org.json:json:20240303")
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_21)
  }
}
