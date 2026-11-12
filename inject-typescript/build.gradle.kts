plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

noReflection {
    // The processors of a compilation are found on the class path as the Java compiler finds them. It is a step of
    // a build and never runs in an application.
    allowIn("io.micronaut.typescript.tool.TypeScriptCompile", "SERVICE_LOADING")
}

dependencies {
    // JsonWriter writes the requests, and the element model the compiler will produce lives here
    api(projects.micronautCoreProcessor)
    // the Java compiler hosts the processing: Java types, the annotation types and the classes that are written
    api(projects.micronautInjectJava)
    // what the build-time support of every guest language shares, such as how a signature is written in Java
    api(projects.micronautInjectPolyglot)
    // the Java types that stand for the TypeScript ones are built as Sourcegen models and written as Java source
    api(mnSourcegen.micronaut.sourcegen.generator.java)
    api(mnSourcegen.micronaut.sourcegen.generator)
    // the visitors of the generator need their annotations wherever the generator is on a compiler's class path
    api(mnSourcegen.micronaut.sourcegen.annotations)
    // JsonMapper and JsonNode read the responses. The mapper implementation comes from the class path of whoever runs
    // the compiler: this module does not depend on Micronaut Serialization, which depends on core.
    api(projects.micronautJsonCore)

    // the JsonMapper implementation of the tests: Micronaut Serialization on Jackson
    testRuntimeOnly("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")

    testImplementation(libs.junit.jupiter)
    // the Java API the typings spike declares
    testImplementation(projects.micronautHttpClientCore)
    testImplementation(projects.micronautHttpServer)
    testImplementation(projects.micronautRouter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The tests that talk to the compiler run only when its executable is named
    val tsc = providers.gradleProperty("micronaut.typescript.tsc")
        .orElse(providers.environmentVariable("MICRONAUT_TYPESCRIPT_TSC"))
    if (tsc.isPresent) {
        systemProperty("micronaut.typescript.tsc", tsc.get())
    }
    testLogging {
        showStandardStreams = true
    }
}
