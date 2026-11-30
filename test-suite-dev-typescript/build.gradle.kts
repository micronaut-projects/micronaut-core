plugins {
    id("io.micronaut.build.internal.convention-test-library")
    id("io.micronaut.build.internal.convention-typescript")
}

// The embedded TypeScript compiler of micronaut-dev, and the development runtime reloading an application written
// in TypeScript: the tests compile their own fixture, so the project has no TypeScript sources and its test
// classpath holds no generated application of its own.
dependencies {
    testImplementation(projects.micronautDev)
    testImplementation(projects.micronautInjectTypescript)
    testImplementation(projects.micronautContextTypescript)
    testImplementation(projects.micronautRuntime)
    // the application of the fixture answers requests, on the event loops development mode keeps across restarts
    testImplementation(projects.micronautHttpServerNetty)
    // the compiler reads JSON with the mapper it finds, and so does the server
    testImplementation(libs.micronaut.serde.jackson)
    // test mode runs the tests written in TypeScript, which are tests of JUnit to it
    testImplementation(libs.junit.platform.launcher)
    testImplementation(libs.micronaut.test.junit5) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
}

// The tests compile TypeScript, so they run only where the executable of the TypeScript compiler is named. The
// provider is a value of the configuration of the task, which the configuration cache keeps, and not of the script.
tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    val tsc = typescript.tsc
    onlyIf { tsc.isPresent }
}
