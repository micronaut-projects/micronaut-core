plugins {
    id("io.micronaut.build.internal.convention-test-library")
    application
}

// Spike S5 of the TypeScript study: the routes of HttpArena's baseline and JSON profiles, in Java and in TypeScript,
// on one Micronaut server. bench.lang picks which controller serves them. See README.md.

val typescriptCompiler: Configuration by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    typescriptCompiler(projects.micronautInjectTypescript)
    // the compiler reads JSON with the mapper it finds: the build that runs it supplies one
    typescriptCompiler("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")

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

// The TypeScript sources are compiled only where the executable of the TypeScript compiler is named
val tsc = providers.gradleProperty("micronaut.typescript.tsc")
    .orElse(providers.environmentVariable("MICRONAUT_TYPESCRIPT_TSC"))

val main = sourceSets.main.get()
val tsSources = layout.projectDirectory.dir("src/main/typescript")
val tsClasses = layout.buildDirectory.dir("classes/typescript/main")
val tsWork = layout.buildDirectory.dir("typescript/main")
val against = main.compileClasspath + files(main.java.classesDirectory)
val compileTypeScript = tasks.register<JavaExec>("compileTypeScript") {
    description = "Compiles the TypeScript sources of the benchmark."
    onlyIf { tsc.isPresent }
    dependsOn(main.compileJavaTaskName)
    classpath = typescriptCompiler + against
    mainClass.set("io.micronaut.typescript.tool.TypeScriptCompile")
    inputs.dir(tsSources).withPropertyName("typeScriptSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(against).withPropertyName("typeScriptClasspath").withNormalizer(ClasspathNormalizer::class)
    outputs.dir(tsClasses).withPropertyName("typeScriptClasses")
    outputs.dir(tsWork).withPropertyName("typeScriptWork")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "--tsc", tsc.get(),
            "--sources", tsSources.asFile.path,
            "--classpath", against.asPath,
            "--output", tsClasses.get().asFile.path,
            "--work", tsWork.get().asFile.path,
            "--packages", "io.micronaut.,jakarta.,java.,httparena."
        )
    })
    doFirst {
        delete(tsClasses)
    }
}
(main.output.classesDirs as ConfigurableFileCollection).from(files(tsClasses).builtBy(compileTypeScript))

// GraalJS comes as POM dependencies, which land in the distribution's lib directory twice
tasks.withType<Sync>().matching { it.name == "installDist" }.configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
tasks.withType<AbstractArchiveTask>().matching { it.name.startsWith("dist") }.configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
