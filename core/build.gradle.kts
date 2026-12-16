plugins {
    id("org.jetbrains.kotlin.jvm")
}

// Plain Kotlin/JVM, no Android classes: everything in here (the sign-in protocol, the server calls,
// the zoom arithmetic) can be run and checked on a PC with
// ``gradlew :core:cli --args="..."`` before it is ever run on a phone.
kotlin { jvmToolchain(17) }

dependencies {
    compileOnly("org.json:json:20240303")        // Android has org.json built in
}

val cliRuntime by configurations.creating
dependencies {
    cliRuntime("org.json:json:20240303")
}

tasks.register<JavaExec>("cli") {
    group = "verification"
    description = "Runs the PC checks of the core module (see Cli.kt)"
    classpath = sourceSets["main"].runtimeClasspath + cliRuntime
    mainClass.set("com.boostimise.enhancer.core.CliKt")
    workingDir = rootDir
}
