plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    // a visitor of the build: it reads the routes as elements and writes a file
    implementation(projects.micronautCoreProcessor)

    testImplementation(projects.micronautInjectJavaTest)
    // the annotations of the controllers the specifications compile
    testImplementation(projects.micronautHttp)
    testImplementation(projects.micronautWebsocket)
    testImplementation(libs.managed.reactor)
    testImplementation(libs.managed.jakarta.annotation.api)
    // the annotations that name a property in JSON, which the visitor reads by their names
    testImplementation(libs.managed.jackson.annotations)
    testImplementation(libs.managed.jackson.databind)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The specification that compiles a page against the written client needs the TypeScript compiler
    val tsc = providers.gradleProperty("micronaut.typescript.tsc")
        .orElse(providers.environmentVariable("MICRONAUT_TYPESCRIPT_TSC"))
    if (tsc.isPresent) {
        systemProperty("micronaut.typescript.tsc", tsc.get())
    }
}
