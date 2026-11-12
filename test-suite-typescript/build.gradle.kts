plugins {
    id("io.micronaut.build.internal.convention-test-library")
}

// What compiles the TypeScript sources: the compiler this repository builds. A plugin of micronaut-build is to take
// the place of the tasks below, as io.micronaut.build.internal.python does for Python.
val typescriptCompiler: Configuration by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    typescriptCompiler(projects.micronautInjectTypescript)

    implementation(projects.micronautRuntime)
    implementation(projects.micronautContextTypescript)
    implementation(projects.micronautHttpServerNetty)
    implementation("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")

    testImplementation(projects.micronautHttpClient)
    // runs the test files written against Vitest, as dynamic tests of JUnit
    testImplementation(projects.micronautContextTypescriptVitest)
    testImplementation(libs.micronaut.test.junit5) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.junit.jupiter.api)
    // runs a TypeScript test class whose tests fail, to see what JUnit is told
    testImplementation(libs.junit.platform.testkit)
    testRuntimeOnly(libs.junit.jupiter.engine)
}

// The sources are compiled only where the executable of the TypeScript compiler is named
val tsc = providers.gradleProperty("micronaut.typescript.tsc")
    .orElse(providers.environmentVariable("MICRONAUT_TYPESCRIPT_TSC"))

// The test files written against Vitest need the vitest package: its declarations to compile, its modules to run.
// -Pmicronaut.typescript.node-modules names a node_modules directory that has it. Without it those files are left
// out, and the other tests run.
val nodeModules = providers.gradleProperty("micronaut.typescript.node-modules")
val npmModules = layout.buildDirectory.dir("npm-modules")
val packageNpmModules = tasks.register<JavaExec>("packageNpmModules") {
    description = "Writes the modules of the vitest package where the TypeScript run time finds them."
    onlyIf { nodeModules.isPresent }
    classpath = typescriptCompiler
    mainClass.set("io.micronaut.typescript.tool.NpmPackages")
    outputs.dir(npmModules)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(nodeModules.get(), npmModules.get().asFile.path, "vitest")
    })
}

dependencies {
    testRuntimeOnly(files(npmModules).builtBy(packageNpmModules))
}

// Every source set has TypeScript sources in src/<name>/typescript. They are compiled after the Java classes of the
// source set, into a directory of its output.
sourceSets.all {
    val sourceSet = this
    val sources = layout.projectDirectory.dir("src/${sourceSet.name}/typescript")
    val classes = layout.buildDirectory.dir("classes/typescript/${sourceSet.name}")
    val work = layout.buildDirectory.dir("typescript/${sourceSet.name}")
    val against = sourceSet.compileClasspath + files(sourceSet.java.classesDirectory)
    // the tests import from the TypeScript sources of the application, whose classes are on their class path
    val library = if (sourceSet.name == "main") null else layout.projectDirectory.dir("src/main/typescript")
    val compile = tasks.register<JavaExec>(sourceSet.getCompileTaskName("typeScript")) {
        description = "Compiles the TypeScript sources of the ${sourceSet.name} source set."
        onlyIf { tsc.isPresent }
        dependsOn(sourceSet.compileJavaTaskName)
        classpath = typescriptCompiler + against
        mainClass.set("io.micronaut.typescript.tool.TypeScriptCompile")
        inputs.dir(sources).withPropertyName("typeScriptSources").withPathSensitivity(PathSensitivity.RELATIVE).optional()
        inputs.files(against).withPropertyName("typeScriptClasspath").withNormalizer(ClasspathNormalizer::class)
        inputs.property("typeScriptNodeModules", nodeModules.orElse(""))
        if (library != null) {
            inputs.dir(library).withPropertyName("typeScriptLibrary").withPathSensitivity(PathSensitivity.RELATIVE).optional()
        }
        outputs.dir(classes).withPropertyName("typeScriptClasses")
        outputs.dir(work).withPropertyName("typeScriptWork")
        argumentProviders.add(CommandLineArgumentProvider {
            (if (library == null) listOf() else listOf("--library", library.asFile.path)) +
            (if (nodeModules.isPresent) listOf("--node-modules", nodeModules.get()) else listOf()) + listOf(
                "--tsc", tsc.get(),
                "--sources", sources.asFile.path,
                "--classpath", against.asPath,
                "--output", classes.get().asFile.path,
                "--work", work.get().asFile.path,
                "--packages", "io.micronaut.,jakarta.,java.,org.junit.jupiter.api."
            )
        })
        doFirst {
            // a class that is no longer written must not stay behind
            delete(classes)
        }
    }
    // among the classes of the source set, so that a test written in TypeScript is found as one written in Java is
    (sourceSet.output.classesDirs as ConfigurableFileCollection).from(files(classes).builtBy(compile))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform {
        // tests that fail on purpose are run by a test that checks how they fail
        excludeTags("fails")
    }
    onlyIf { tsc.isPresent }
    filter {
        // test files that fail on purpose are run by a test that checks how they fail
        excludeTestsMatching("example.failing.*")
        isFailOnNoMatchingTests = false
    }
    testLogging {
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
