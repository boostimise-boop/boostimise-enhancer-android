plugins {
    id("org.jetbrains.kotlin.jvm")
}

// Plain Kotlin/JVM, no Android classes: everything in here (the model-pack installer, the sign-in
// protocol, the server calls, the bridge to ONNX Runtime) can be run and checked on a PC with
// ``gradlew :core:cli --args="..."`` before it is ever run on a phone.
kotlin { jvmToolchain(17) }

dependencies {
    // The app brings ONNX Runtime for Android; the checks on a PC bring the desktop build of the same version.
    compileOnly("com.microsoft.onnxruntime:onnxruntime:1.23.0")
    compileOnly("org.json:json:20240303")        // Android has org.json built in
}

val cliRuntime by configurations.creating
dependencies {
    cliRuntime("com.microsoft.onnxruntime:onnxruntime:1.23.0")
    cliRuntime("org.json:json:20240303")
}

tasks.register<JavaExec>("cli") {
    group = "verification"
    description = "Runs the PC checks of the core module (see Cli.kt)"
    classpath = sourceSets["main"].runtimeClasspath + cliRuntime
    mainClass.set("com.boostimise.enhancer.core.CliKt")
    workingDir = rootDir
}
