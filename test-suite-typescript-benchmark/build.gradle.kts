plugins {
    id("io.micronaut.build.internal.convention-test-library")
    id("io.micronaut.build.internal.convention-typescript")
    application
}

// Spike S5 of the TypeScript study: the routes of HttpArena's baseline and JSON profiles, in Java and in TypeScript,
// on one Micronaut server. bench.lang picks which controller serves them. See README.md.

dependencies {
    implementation(projects.micronautRuntime)
    implementation(projects.micronautContextTypescript)
    implementation(projects.micronautHttpServerNetty)
    implementation("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}") {
        exclude(group = "io.micronaut", module = "micronaut-inject")
    }
    annotationProcessor(projects.micronautInjectJava)
    annotationProcessor("io.micronaut.serde:micronaut-serde-processor:${libs.versions.micronaut.serde.get()}") {
        exclude(group = "io.micronaut")
    }
    annotationProcessor(projects.micronautJsonCore)
    runtimeOnly(libs.logback.classic)
}

application {
    mainClass.set("httparena.Application")
}

// The TypeScript sources of src/main/typescript are compiled by compileTypeScript, only where a TypeScript compiler
// is named
typescript {
    compileSourceSets()
    packages.set("io.micronaut.,jakarta.,java.,httparena.")
}

// GraalJS comes as POM dependencies, which land in the distribution's lib directory twice
tasks.withType<Sync>().matching { it.name == "installDist" }.configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
tasks.withType<AbstractArchiveTask>().matching { it.name.startsWith("dist") }.configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
