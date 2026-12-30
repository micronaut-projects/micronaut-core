plugins {
    id("io.micronaut.build.internal.convention-test-library")
    id("io.micronaut.build.internal.convention-typescript")
}

description = "Test suite for npm libraries used from an application written in TypeScript, and the guide's examples of them"

dependencies {
    implementation(projects.micronautRuntime)
    implementation(projects.micronautContextTypescript)
    implementation(projects.micronautHttpServerNetty)
    implementation(libs.micronaut.serde.jackson)

    // what fetch sends with
    testImplementation(projects.micronautHttpClient)
    testImplementation(libs.micronaut.test.junit5) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.logback.classic)
}

// The libraries that .github/typescript/package-lock.json pins and -Pmicronaut.typescript.provision installs. They are a
// module of their own because its sources do not compile without them: a node_modules directory that is named with
// -Pmicronaut.typescript.node-modules may have Vitest alone, and test-suite-typescript runs with that.
val libraries = listOf("effect", "zod")
typescript {
    compileSourceSets()
    npmModules(*libraries.toTypedArray())
}

// Looked for as a task is about to run, and not as the build is configured: the build may be about to install them.
tasks.matching { it.name in setOf("compileTypeScript", "compileTestTypeScript", "packageNpmModules") || it is Test }.configureEach {
    // values of the configuration of the task, which the configuration cache keeps, and not of the script
    val directory = typescript.nodeModules
    val names = libraries
    // only if the npm packages are installed
    onlyIf {
        directory.isPresent && names.all { name -> File(directory.get(), "$name/package.json").isFile }
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
