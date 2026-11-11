plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    // JsonWriter writes the requests, and the element model the compiler will produce lives here
    api(projects.micronautCoreProcessor)
    // JsonMapper and JsonNode read the responses; the mapper implementation comes from the class path
    api(projects.micronautJsonCore)

    // the JsonMapper implementation: Micronaut Serialization on Jackson
    runtimeOnly("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")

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
