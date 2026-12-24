plugins {
    id("io.micronaut.build.internal.convention-library")
    id("io.micronaut.build.internal.convention-typescript")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    annotationProcessor(projects.micronautInjectJava)

    api(projects.micronautCore)
    // the runtime is a bean, and binds the beans written in TypeScript as the context creates them
    api(projects.micronautContext)
    // with the Netty server the JavaScript runs on the event loops that serve requests
    compileOnly(projects.micronautHttpNetty)
    // where the application has an HTTP client, JavaScript has fetch
    compileOnly(projects.micronautHttpClientCore)
    compileOnly(projects.micronautHttpServer)
    // the run-time types every guest language shares
    api(projects.micronautContextPolyglot)
    // a Java publisher is awaited and iterated from JavaScript, and an async generator is a publisher to Java
    api(projects.micronautCoreReactive)
    // where the application has Reactor, the propagated context goes through that of Reactor
    compileOnly(libs.managed.reactor)
    api(libs.managed.graal.polyglot)
    // GraalJS: the language, and the Truffle runtime it runs on. org.graalvm.polyglot:js only leads to this one, and both
    // are files of the same name, which the distribution of an application cannot have twice
    runtimeOnly(libs.managed.graal.js) {
        artifact {
            type = "pom"
        }
    }

    testAnnotationProcessor(projects.micronautInjectJava)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // an EventLoop is the ScheduledExecutorService a JavaScript event loop runs on
    testImplementation(libs.managed.netty.handler)
    // a Mono is awaited and a Flux iterated
    testImplementation(libs.managed.reactor)
    // the lines an engine ran are counted by the coverage tool of GraalVM, which an application adds where it wants them
    testRuntimeOnly(libs.managed.graal.coverage.tool)
    // what the console of JavaScript logs is read from the logger
    testImplementation(libs.logback.classic)
    // the HTTP comparison serves the same route from Java and from TypeScript
    testImplementation(projects.micronautHttpServerNetty)
    // what sends a fetch is tested with a client that answers as the test says
    testImplementation(projects.micronautHttpClientCore)
    // JSON is Micronaut Serialization, which reads introspections and needs no reflection
    testImplementation(libs.micronaut.serde.jackson)
    // the declarations of the Java API are checked against what GraalJS does with the same API
    testImplementation(projects.micronautInjectTypescript)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // -Pmicronaut.typescript.interpreter runs the tests the way a JDK without the Graal compiler runs JavaScript
    // -Pmicronaut.typescript.http-benchmark runs the comparison that needs wrk on the PATH
    if (providers.gradleProperty("micronaut.typescript.http-benchmark").isPresent) {
        systemProperty("micronaut.typescript.http-benchmark", "true")
    }
    if (providers.gradleProperty("micronaut.typescript.interpreter").isPresent) {
        jvmArgs(
            "-Dtruffle.TruffleRuntime=com.oracle.truffle.api.impl.DefaultTruffleRuntime",
            "-Dpolyglot.engine.WarnInterpreterOnly=false"
        )
    }
    testLogging {
        showStandardStreams = true
    }
}
