import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// Machine-local, never committed — same spirit as sdk.dir in local.properties. Blank when unset;
// GooglePlacesNearbyFinder treats a blank key as "feature not configured," not an error.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val placesApiKey: String = localProperties.getProperty("PLACES_API_KEY", "")

// Gemini auth for GeminiClient, under the same names gemini_client.py reads from the environment.
// GOOGLE_API_KEY alone → Gemini Developer API; plus GOOGLE_GENAI_USE_VERTEXAI=true → Vertex AI
// (API-key mode). Restrict the key in Cloud Console to this app's package + signing cert.
fun truthy(name: String) = localProperties.getProperty(name, "").trim().lowercase() in setOf("1", "true", "yes", "on")
val googleApiKey: String = localProperties.getProperty("GOOGLE_API_KEY", "")
val geminiApiKey: String = localProperties.getProperty("GEMINI_API_KEY", "")
val useVertexAi: Boolean = truthy("GOOGLE_GENAI_USE_VERTEXAI") || truthy("GOOGLE_GENAI_USE_ENTERPRISE")
// Vertex AI through our Cloud Run proxy (server/vertex-proxy) — when VERTEX_PROXY_URL is set it
// wins over the API key. The Google credential stays on the server; the app holds only this URL
// and a revocable app key that can do nothing but call generateContent through the proxy.
val vertexProxyUrl: String = localProperties.getProperty("VERTEX_PROXY_URL", "").trim().trimEnd('/')
val vertexProxyKey: String = localProperties.getProperty("VERTEX_PROXY_KEY", "").trim()
// ElevenLabsSpeech: no longer on the conversation path (the hybrid engine speaks in the Live voice).
val elevenLabsApiKey: String = localProperties.getProperty("ELEVENLABS_API_KEY", "")
val elevenLabsVoiceId: String = localProperties.getProperty("ELEVENLABS_VOICE_ID", "")
// Gemini Live native audio (GeminiLiveConversationEngine, used with EMO_ENGINE=live). On unless
// GEMINI_LIVE=false; the hybrid engine is the automatic fallback either way. GEMINI_LIVE_MODEL pins one model id ahead of
// the built-in chain; GEMINI_LIVE_VOICE picks the prebuilt voice (keep it a male voice: PersonaPrompt uses masculine Hindi forms).
val geminiLiveEnabled: Boolean = localProperties.getProperty("GEMINI_LIVE", "true").trim().lowercase() !in setOf("0", "false", "no", "off")
val geminiLiveModel: String = localProperties.getProperty("GEMINI_LIVE_MODEL", "").trim()
val geminiLiveVoice: String = localProperties.getProperty("GEMINI_LIVE_VOICE", "Puck").trim()
// Which cloud engine opens a conversation: "hybrid" (default; per-turn flash-lite / Live behind
// one voice) or "live" (the mic-driven Live engine first, for debugging).
val emoEngine: String = localProperties.getProperty("EMO_ENGINE", "hybrid").trim().lowercase().ifEmpty { "hybrid" }

// Accounts (Firebase Auth + the EMO backend). No google-services.json / Google Services plugin:
// FirebaseBootstrap builds FirebaseOptions from these. Blank = account features not configured.
val firebaseAppId: String = localProperties.getProperty("FIREBASE_APP_ID", "").trim()
val firebaseApiKey: String = localProperties.getProperty("FIREBASE_API_KEY", "").trim()
val firebaseProjectId: String = localProperties.getProperty("FIREBASE_PROJECT_ID", "emopal-dc39f").trim()
val googleWebClientId: String = localProperties.getProperty("GOOGLE_WEB_CLIENT_ID", "").trim()
val emoApiUrl: String = localProperties.getProperty("EMO_API_URL", "").trim().trimEnd('/')
val privacyUrl: String = localProperties.getProperty("PRIVACY_URL", "").trim()
val termsUrl: String = localProperties.getProperty("TERMS_URL", "").trim()
val supportEmail: String = localProperties.getProperty("SUPPORT_EMAIL", "").trim()

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

android {
    namespace = "com.amit.emopal"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.amit.emopal"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "PLACES_API_KEY", "\"$placesApiKey\"")
        buildConfigField("String", "GOOGLE_API_KEY", "\"$googleApiKey\"")
        buildConfigField("String", "GEMINI_API_KEY", "\"$geminiApiKey\"")
        buildConfigField("boolean", "GOOGLE_GENAI_USE_VERTEXAI", "$useVertexAi")
        buildConfigField("String", "VERTEX_PROXY_URL", "\"$vertexProxyUrl\"")
        buildConfigField("String", "VERTEX_PROXY_KEY", "\"$vertexProxyKey\"")
        buildConfigField("String", "ELEVENLABS_API_KEY", "\"$elevenLabsApiKey\"")
        buildConfigField("String", "ELEVENLABS_VOICE_ID", "\"$elevenLabsVoiceId\"")
        buildConfigField("boolean", "GEMINI_LIVE", "$geminiLiveEnabled")
        buildConfigField("String", "GEMINI_LIVE_MODEL", "\"$geminiLiveModel\"")
        buildConfigField("String", "GEMINI_LIVE_VOICE", "\"$geminiLiveVoice\"")
        buildConfigField("String", "EMO_ENGINE", "\"$emoEngine\"")
        buildConfigField("String", "FIREBASE_APP_ID", "\"$firebaseAppId\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"$firebaseApiKey\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"$firebaseProjectId\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
        buildConfigField("String", "EMO_API_URL", "\"$emoApiUrl\"")
        buildConfigField("String", "PRIVACY_URL", "\"$privacyUrl\"")
        buildConfigField("String", "TERMS_URL", "\"$termsUrl\"")
        buildConfigField("String", "SUPPORT_EMAIL", "\"$supportEmail\"")

        // sherpa-onnx ships all four ABIs (~120MB uncompressed); every real device we target
        // is arm64, so the other three are pure APK bloat.
        ndk { abiFilters += "arm64-v8a" }
    }

    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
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

    // MediaPipe .task bundles and sherpa-onnx's .onnx models must not be compressed or the
    // native runtimes can't mmap them.
    androidResources { noCompress += listOf("task", "litertlm", "tflite", "bin", "onnx") }

    // GeminiClient logs through android.util.Log; let JVM unit tests run it as a no-op.
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(files("libs/sherpa-onnx-1.13.6.aar"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.billing.ktx)
    implementation(libs.androidx.activity.compose)
    // CarConnection — the official "is my phone connected to Android Auto right now" signal.
    // No manifest declaration of its own, no Bluetooth permission needed for this part.
    implementation(libs.androidx.car.app)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    // Accounts: Firebase Auth + messaging only (never Firebase AI — see checkGeminiCallSites).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.messaging)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    // --- AI companion ---

    implementation(libs.mediapipe.tasks.vision)
    implementation(libs.mediapipe.tasks.genai)
    // Raw interpreter, not MediaPipe's ImageEmbedder task: face_embedder.tflite (MobileFaceNet,
    // see its own file comment) carries no TFLite Model Metadata, which ImageEmbedder requires to
    // load a model at all. MediaPipe doesn't expose org.tensorflow:tensorflow-lite transitively —
    // it bundles its own runtime internally — so this is a fresh, independent dependency.
    implementation(libs.tensorflow.lite)

    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.video)
    implementation(libs.camerax.view)
    implementation(libs.androidx.exifinterface)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation("androidx.room:room-testing:${libs.versions.room.get()}")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}

// Every Gemini call goes through data/ai/GeminiClient.kt (direct REST like gemini_client.py: model
// fallback, timeouts, busy backoff). Fails the build if anything else calls a Gemini endpoint or
// brings Firebase AI back (com.google.firebase.ai / .vertexai; Firebase Auth and Messaging are allowed) — add a method to GeminiClient instead. Comment lines are ignored.
val checkGeminiCallSites by tasks.registering {
    val sources = layout.projectDirectory.dir("src")
    inputs.dir(sources)
    doLast {
        val forbidden = Regex("""com\.google\.firebase\.(ai|vertexai)|generativelanguage\.googleapis\.com|aiplatform\.googleapis\.com|:generateContent|:streamGenerateContent|BidiGenerateContent""")
        val offenders = sources.asFileTree.matching { include("**/*.kt", "**/*.java"); exclude("test/**", "androidTest/**") }.files
            .filter { it.name != "GeminiClient.kt" }
            .flatMap { file ->
                file.readLines().withIndex()
                    .filter { (_, line) ->
                        val code = line.trim()
                        !code.startsWith("//") && !code.startsWith("*") && !code.startsWith("/*") &&
                            forbidden.containsMatchIn(code)
                    }
                    .map { (i, line) -> "  ${file.relativeTo(projectDir)}:${i + 1}: ${line.trim()}" }
            }
        if (offenders.isNotEmpty()) {
            throw GradleException(
                "Gemini must be called through GeminiClient only (data/ai/GeminiClient.kt):\n" +
                    offenders.joinToString("\n")
            )
        }
    }
}
tasks.named("preBuild") { dependsOn(checkGeminiCallSites) }
