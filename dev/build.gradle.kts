plugins {
    id("io.micronaut.build.internal.convention-library")
}

dependencies {
    annotationProcessor(projects.micronautInjectJava)

    api(projects.micronautContext)

    // the gate filter and the compile-error page exist only when an HTTP server is present
    compileOnly(projects.micronautHttp)
    compileOnly(projects.micronautHttpServer)
    // the listening sockets kept across generations exist only when the Netty server is present
    compileOnly(projects.micronautHttpServerNetty)
    // the client connections kept across generations exist only when the Netty client is present
    compileOnly(projects.micronautHttpClient)
    // the /dev endpoint exists only when the management module is present
    compileOnly(projects.micronautManagement)
    // the embedded Groovy compiler exists when the project's own Groovy is on the launch classpath
    compileOnly(libs.managed.groovy)
    // the embedded Kotlin compiler exists when the Kotlin Build Tools API and its implementation are on the launch
    // classpath, and runs KSP when the KSP implementation is too; the build plugin puts them there at the project's versions
    compileOnly(libs.managed.kotlin.build.tools.api)
    compileOnly(libs.managed.ksp.api)
    compileOnly(libs.ksp.commonDeps)
    compileOnly(libs.ksp.aaEmbeddable)
    // the embedded Python compiler exists when the Pyronaut compiler is on the launch classpath
    compileOnly(projects.micronautInjectPython)
    // the launch of a Python application warms up GraalPy when the Python runtime is on the classpath
    compileOnly(projects.micronautContextPython)
    // the embedded TypeScript compiler exists when the compile tool of micronaut-inject-typescript is on the launch classpath
    compileOnly(projects.micronautInjectTypescript)
    // the built-in test runner exists when the project's JUnit Platform launcher is on the launch classpath
    compileOnly(libs.junit.platform.launcher)
    // attaches the agent to a JVM launched without -javaagent, when the project puts it on the classpath
    compileOnly(libs.bytebuddy.agent)
    // JNA, through which the native macOS watch service calls FSEvents when micronaut-runtime-osx is on the development runtime classpath
    compileOnly(libs.managed.methvin.directoryWatcher)
    // the threads of Reactor's schedulers get the parent tier's loader when Reactor is on the classpath
    compileOnly(libs.managed.reactor)
    // Logback, when it is the application's SLF4J provider, is configured from the application's resources
    compileOnly(libs.logback.classic)

    testImplementation(projects.micronautInjectJava)
    testImplementation(projects.micronautHttp)
    // the gate filter tests route requests to the /dev endpoint; the management module stays off the test runtime
    // classpath, whose endpoints would start with every application the tests launch
    testImplementation(projects.micronautRouter)
    testCompileOnly(projects.micronautManagement)
    // a Netty application in development mode, run in a JVM of its own, to see what Netty keeps from its first use
    testImplementation(projects.micronautHttpServerNetty)
    testImplementation(projects.micronautJacksonDatabind)
    // a declarative client of a development mode application, on the event loops retained across generations
    testImplementation(projects.micronautHttpClient)
    // a Reactor application in development mode, run in a JVM of its own, to see what the shared schedulers' threads keep
    testImplementation(libs.managed.reactor)
    // an H2 data source retained across generations, in a JVM of its own, to see what H2 keeps from its first use
    testImplementation(libs.h2)
    // a UCP pool of H2 retained across generations, in a JVM of its own, to see what UCP's JVM-wide threads keep
    testImplementation(libs.ucp)
    testImplementation(libs.ojdbc)
    // a Hikari pool closed while the threads that used it live on, in a JVM of its own, to see what they keep of it
    testImplementation(libs.hikari)
    testImplementation(libs.logback.classic)
    testImplementation(projects.micronautInjectGroovy)
    testImplementation(libs.bytebuddy.agent)
    testImplementation(libs.junit.platform.launcher)
    testImplementation(projects.micronautRuntimeOsx)
    // JNA, to call the FSEvents callback with native memory on any platform
    testCompileOnly(libs.managed.methvin.directoryWatcher)
    testImplementation(libs.managed.kotlin.build.tools.impl)
    testImplementation(libs.managed.kotlin.stdlib)
    testImplementation(libs.ksp.aaEmbeddable)
    testImplementation(libs.managed.ksp.api)
    testImplementation(projects.micronautInjectKotlin)
    // the compile-error page
    testImplementation(projects.micronautHttpServer)
    // the Python warm-up builds its engine and context through the polyglot API; without GraalPy itself, its
    // context finds no Python language, so the test runs on any JDK, in the Java build
    testRuntimeOnly("org.graalvm.truffle:truffle-api:${libs.versions.managed.graalpy.get()}")
    testAnnotationProcessor(projects.micronautInjectJava)
}

// a Kotlin older than the embedded compiler supports, on the classpath of a JVM of its own in one test
val unsupportedKotlin: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    unsupportedKotlin("org.jetbrains.kotlin:kotlin-build-tools-impl:2.3.21")
}

tasks.named<Jar>("jar") {
    manifest {
        attributes(
            "Premain-Class" to "io.micronaut.dev.agent.DevAgent",
            "Agent-Class" to "io.micronaut.dev.agent.DevAgent",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "false"
        )
    }
}

tasks.withType<Test>().configureEach {
    // the fast path test attaches the agent to the test JVM
    jvmArgs("-Djdk.attach.allowAttachSelf=true", "-XX:+EnableDynamicAgentLoading")
    val unsupportedKotlinFiles: FileCollection = unsupportedKotlin
    inputs.files(unsupportedKotlinFiles).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dmicronaut.dev.test.unsupported-kotlin-classpath=" + unsupportedKotlinFiles.asPath)
    })
}

micronautBuild {
    binaryCompatibility {
        // released first in 5.3.0, which is not released yet: on the 5.4.0 line there is no version to compare
        // with. Back to enabledAfter("5.3.0") once 5.3.0 is released.
        enabledAfter("5.4.0")
    }
}

noReflection {
    // the loaders of the reloadable tier are classloaders; the manifest and the kinds parse names into enums
    allowIn("io.micronaut.dev.loader.GenerationClassLoader", "CLASS_LOADING")
    allowIn("io.micronaut.dev.loader.DevClassLoader", "CLASS_LOADING")
    // what runs inside an embedded compiler loads from its own path first
    allowIn("io.micronaut.dev.compile.CompilerPluginLoader", "CLASS_LOADING")
    allowIn("io.micronaut.dev.manifest.DevManifest", "ENUM_CONSTANTS")
    // whether the Python runtime is on the classpath
    allowIn("io.micronaut.dev.PythonWarmUp", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.SourceKind", "ENUM_CONSTANTS")
    allowIn("io.micronaut.dev.compile.CompileMode", "ENUM_CONSTANTS")
    // MicronautDevMain.launchApplication, which looks up and invokes the application's main, suppresses the check itself
    allowIn("io.micronaut.dev.DevRuntime", "ENUM_CONSTANTS")
    allowIn("io.micronaut.dev.Compilations", "ENUM_CONSTANTS")
    allowIn("io.micronaut.dev.Pending", "ENUM_CONSTANTS")
    allowIn("io.micronaut.dev.DevRuntime", "SERVICE_LOADING")
    allowIn("io.micronaut.dev.DevRuntime", "CLASS_LOADING")
    allowIn("io.micronaut.dev.ManifestRetentionPolicy", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.GroovySourceCompiler", "CLASS_NAMES")
    allowIn("io.micronaut.dev.compile.GroovySourceCompiler", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.GroovyCompilation", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.KotlinSourceCompiler", "CLASS_NAMES")
    allowIn("io.micronaut.dev.compile.KotlinSourceCompiler", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.KotlinCompilation", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.KotlinCompilation", "SERVICE_LOADING")
    allowIn("io.micronaut.dev.compile.KspCompilation", "CLASS_NAMES")
    allowIn("io.micronaut.dev.compile.KspCompilation", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.KspCompilation", "SERVICE_LOADING")
    allowIn("io.micronaut.dev.compile.PythonSourceCompiler", "CLASS_NAMES")
    allowIn("io.micronaut.dev.compile.PythonSourceCompiler", "CLASS_LOADING")
    allowIn("io.micronaut.dev.compile.TypeScriptSourceCompiler", "CLASS_NAMES")
    allowIn("io.micronaut.dev.compile.TypeScriptSourceCompiler", "CLASS_LOADING")
    allowIn("io.micronaut.dev.test.JUnitPlatformTestRunner", "CLASS_NAMES")
    allowIn("io.micronaut.dev.test.JUnitPlatformTestRunner", "CLASS_LOADING")
    // the selected test classes are loaded through the generation's loader and handed to the engines
    allowIn("io.micronaut.dev.test.JUnitPlatformExecution", "CLASS_LOADING")
    allowIn("io.micronaut.dev.test.TestEventListeners", "SERVICE_LOADING")
    allowIn("io.micronaut.dev.TestSession", "SERVICE_LOADING")
    // the parent tier statics are initialized, and the compiled languages listed, for the runtime
    allowIn("io.micronaut.dev.GenerationMemory", "CLASS_LOADING")
    allowIn("io.micronaut.dev.agent.DynamicAttach", "CLASS_LOADING")
    // the fast path redefines method bodies through the agent
    allowIn("io.micronaut.dev.DevRuntime", "INSTRUMENTATION")
    allowIn("io.micronaut.dev.InPlaceUpdates", "INSTRUMENTATION")
    allowIn("io.micronaut.dev.DevWatchService", "CLASS_LOADING")
    // Logback is configured from the application's resources when it is present
    allowIn("io.micronaut.dev.DevLogging", "CLASS_LOADING")
    // the route-declaring classes include the superclasses and interfaces of a route bean
    allowIn("io.micronaut.dev.http.DevRouter", "INTERFACES")
    // a class redefined in place is checked for being, or declaring, located routes, whose tables the router keeps per instance
    allowIn("io.micronaut.dev.http.DevRouter", "CLASS_LOADING")
    allowIn("io.micronaut.dev.http.DevRouter", "CLASS_MEMBERS")
}
