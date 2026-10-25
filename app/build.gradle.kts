import java.security.MessageDigest

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
val hexagonRuntime = providers.gradleProperty("petalHexagon").orElse("false").get().toBooleanStrict()
val chatterboxRuntime = providers.gradleProperty("petalChatterbox").orElse("false").get().toBooleanStrict()
val supertonicRuntime = providers.gradleProperty("petalSupertonic").orElse("false").get().toBooleanStrict()
val qwenTtsRuntime = providers.gradleProperty("petalQwenTts").orElse("false").get().toBooleanStrict()
val gmsLocation = providers.gradleProperty("petalGmsLocation").orElse("false").get().toBooleanStrict()
android {
    namespace = "org.petalos.assistant"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "org.petalos.assistant"
        minSdk = 28
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("int", "LLM_THREADS", providers.gradleProperty("petalThreads").orElse("4").get().also { require(it.toInt() in 1..8) })
        buildConfigField("boolean", "HAS_HEXAGON", hexagonRuntime.toString())
        buildConfigField("boolean", "HAS_CHATTERBOX", chatterboxRuntime.toString())
        buildConfigField("boolean", "HAS_SUPERTONIC", supertonicRuntime.toString())
        buildConfigField("boolean", "HAS_QWEN_TTS", qwenTtsRuntime.toString())
        buildConfigField("boolean", "HAS_GMS_LOCATION", gmsLocation.toString())
        manifestPlaceholders["extractNativeRuntime"] = hexagonRuntime.toString()
        versionCode = 2
        versionName = "0.2-preview"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += listOf("-DPETAL_SUPERTONIC=${supertonicRuntime}","-DPETAL_CHATTERBOX_SOURCE=${if (chatterboxRuntime) "${rootProject.projectDir}/third_party/chatterboxcpp" else ""}", "-DPETAL_CHATTERBOX_ORT=${rootProject.projectDir}/third_party/chatterbox-ort", "-DLLAMA_SOURCE_DIR=${rootProject.projectDir}/third_party/llama.cpp", "-DPETAL_ARM_ARCH=${providers.gradleProperty("petalArmArch").orElse("").get()}", "-DPETAL_HEXAGON_RUNTIME=${if (hexagonRuntime) "${rootProject.projectDir}/native-runtime/arm64-v8a" else ""}") } }
    }
    buildFeatures { aidl = true; compose = true; buildConfig = true }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    if (qwenTtsRuntime) {
        require(file("../qwen-runtime/arm64-v8a/libpetal_qwen_tts.so").isFile) { "Run scripts/prepare-qwen-tts-runtime.py first" }
        sourceSets.getByName("main").jniLibs.srcDir("${rootProject.projectDir}/qwen-runtime")
    }
    if (hexagonRuntime) {
        sourceSets.getByName("main").jniLibs.srcDir("${rootProject.projectDir}/native-runtime")
        packaging.jniLibs.useLegacyPackaging = true
    }
    if (gmsLocation) {
        // Optional Google fused-location bridge; the default build stays GMS-free.
        sourceSets.getByName("main").java.srcDir("src/gms/java")
    }
}
dependencies { implementation("com.squareup.okhttp3:okhttp:4.12.0"); implementation("ai.moonshine:moonshine-voice:0.1.5-petal-ort1250") }

dependencies {
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.material3:material3:1.3.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    if (gmsLocation) implementation("com.google.android.gms:play-services-location:21.3.0")
}

val validatePromptFiles by tasks.registering {
    val names = listOf("system.compact", "agent", "tools", "tool_result", "answer")
    val sources = names.map { file("src/main/assets/prompts/$it.txt") }
    inputs.files(sources)
    doLast {
        val text = sources.associate { it.nameWithoutExtension to it.readText().trim() }
        require(text.values.all { it.isNotBlank() }) { "Prompt .txt files must not be empty" }
        // Worst-case runtime system prompts: agent + tools + result, and persona + answer.
        val routing = text.getValue("agent").length + text.getValue("tools").length + text.getValue("tool_result").length
        val answering = text.getValue("system.compact").length + text.getValue("answer").length
        require(routing <= 8000 && answering <= 8000) { "Combined prompt must stay within 8000 characters; shorter prompts respond faster" }
    }
}
tasks.named("preBuild") { dependsOn(validatePromptFiles) }
if (qwenTtsRuntime) {
    val validateQwenTtsRuntime by tasks.registering {
        inputs.dir("../qwen-runtime")
        inputs.dir("src/main/cpp/qwen-runtime")
        inputs.file("../scripts/qwen-tts-mobile.patch")
        doLast {
            fun hash(path: java.io.File) = MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
            val metadata = groovy.json.JsonSlurper().parse(file("../qwen-runtime/build.json")) as Map<*, *>
            require(metadata["source_revision"] == "16bb5afcd06311031c72a8488f8d59660dc2fb46") { "Unexpected Qwen source revision" }
            require(metadata["ggml_revision"] == "af97976c7810cdabb1863172f31c432dab767de7") { "Unexpected Qwen GGML revision" }
            require(metadata["binary_sha256"] == hash(file("../qwen-runtime/arm64-v8a/libpetal_qwen_tts.so"))) { "Qwen native runtime checksum mismatch" }
            (metadata["inputs"] as Map<*, *>).forEach { (path, expected) ->
                require(expected == hash(rootProject.file(path.toString()))) { "Qwen runtime is stale. Run scripts/prepare-qwen-tts-runtime.py" }
            }
        }
    }
    tasks.named("preBuild") { dependsOn(validateQwenTtsRuntime) }
}
