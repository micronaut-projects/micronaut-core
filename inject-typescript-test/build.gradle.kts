plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    api(projects.micronautInjectTypescript)
    api(projects.micronautInjectJavaTest)
    api(projects.micronautContext)
    // a context built from TypeScript sources runs them
    api(projects.micronautContextTypescript)
    api(libs.managed.groovy)
    api(libs.spock) {
        exclude(module = "groovy-all")
    }

    // the Java API the specifications import from TypeScript
    testImplementation(projects.micronautHttp)
    testImplementation(libs.managed.jakarta.annotation.api)
    // subscribes to what an async generator publishes
    testImplementation(libs.managed.reactor)
    // with the Netty server the JavaScript runs on the event loops that serve requests
    testImplementation(projects.micronautHttpServerNetty)
    // a controller written in TypeScript is called over HTTP, and its routes are checked as a Java controller's are
    testImplementation(projects.micronautHttpClient)
    testImplementation(projects.micronautHttpValidation)
    // advice of the framework around a method written in TypeScript
    testImplementation(projects.micronautRetry)
    // constraints on a data class and on the parameters of a method, and the visitors that read them
    testImplementation(platform(libs.test.boms.micronaut.validation))
    testImplementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }
    // a data class is written and read as JSON by Micronaut Serialization
    testImplementation("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")
    testImplementation("io.micronaut.serde:micronaut-serde-support:${libs.versions.micronaut.serde.get()}")
}

// -Pmicronaut.typescript.node-modules names a node_modules directory that has Vitest's packages. The specification
// that runs tests with Vitest's own runner needs them where the run time finds modules. For version 4, the default,
// those are @vitest/runner and @vitest/expect; with -Pmicronaut.typescript.vitest-version=5 it is vitest itself,
// which has the runner inside.
val nodeModules = providers.gradleProperty("micronaut.typescript.node-modules")
val vitestVersion = providers.gradleProperty("micronaut.typescript.vitest-version").orElse("4")
val vitestModules = vitestVersion.flatMap { layout.buildDirectory.dir("vitest$it-modules") }
val packageVitest = tasks.register<JavaExec>("packageVitest") {
    description = "Writes the modules of Vitest's runner where the TypeScript run time finds them."
    onlyIf { nodeModules.isPresent }
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.micronaut.typescript.tool.NpmPackages")
    outputs.dir(vitestModules)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(nodeModules.get(), vitestModules.get().asFile.path) +
            (if (vitestVersion.get() == "5") listOf("vitest") else listOf("@vitest/runner", "@vitest/expect"))
    })
}

dependencies {
    testRuntimeOnly(files(vitestModules).builtBy(packageVitest))
    // how the run is started, and what stands in for a module of that version that cannot be loaded
    testRuntimeOnly(files(vitestVersion.map { "src/test/vitest$it" }))
}

tasks {
    sourcesJar {
        from("$projectDir/src/main/groovy")
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The specifications compile TypeScript, so they run only when the compiler executable is named
    val tsc = providers.gradleProperty("micronaut.typescript.tsc")
        .orElse(providers.environmentVariable("MICRONAUT_TYPESCRIPT_TSC"))
    if (tsc.isPresent) {
        systemProperty("micronaut.typescript.tsc", tsc.get())
    }
    if (nodeModules.isPresent) {
        systemProperty("micronaut.typescript.vitest", vitestVersion.get())
    }
}
