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
    // the compiler reads JSON with the mapper it finds: the build that runs it supplies one
    typescriptCompiler("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")
    // a visitor that writes a client for the browser from the routes of the controllers
    typescriptCompiler(projects.micronautHttpBrowserClient)
    // the visitors of validation, for the examples of the guide that validate, as the suites of the other languages have
    typescriptCompiler(platform(libs.test.boms.micronaut.validation))
    typescriptCompiler(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }

    implementation(projects.micronautRuntime)
    implementation(projects.micronautContextTypescript)
    // the registrar of an expression context, which the compiler of the tests runs
    compileOnly(projects.micronautCoreProcessor)
    implementation(projects.micronautHttpServerNetty)
    implementation(projects.micronautWebsocket)
    implementation("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")

    testImplementation(projects.micronautHttpClient)
    // the endpoints of the management chapter
    testImplementation(projects.micronautManagement)
    testImplementation(platform(libs.test.boms.micronaut.validation))
    testImplementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    // runs the test files written against Vitest, as dynamic tests of JUnit
    testImplementation(projects.micronautContextTypescriptVitest)
    testImplementation(libs.micronaut.test.junit5) {
        exclude(group = "io.micronaut")
    }
    // the test beans written in Java: what a page is given as props, and where a page is rendered
    testAnnotationProcessor(projects.micronautInjectJava)
    // the Java beans of the application, as the context of an evaluated expression
    annotationProcessor(projects.micronautInjectJava)
    // server-side rendering of React, whose rendering contexts a test replaces with those of the event loops
    testImplementation("io.micronaut.views:micronaut-views-react:6.3.1") {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.junit.jupiter.api)
    // the customizers of the Netty pipeline in the guide
    testImplementation(libs.logbook.netty)
    testImplementation(libs.junit.jupiter.params)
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

// The tests that render a React page need a bundle of React and its components for the server, as a bundler writes
// it. -Pmicronaut.typescript.react-bundle names the file; without it those tests are skipped.
val reactBundle = providers.gradleProperty("micronaut.typescript.react-bundle")
val reactResources = layout.buildDirectory.dir("react-bundle")
val copyReactBundle = tasks.register<Copy>("copyReactBundle") {
    description = "Puts the React server bundle where the React module of Micronaut Views looks for it."
    onlyIf { reactBundle.isPresent }
    from(reactBundle.map { listOf(file(it)) }.orElse(listOf()))
    into(reactResources.map { it.dir("views") })
    rename { "ssr-components.mjs" }
}

dependencies {
    testRuntimeOnly(files(reactResources).builtBy(copyReactBundle))
}

// Every source set has TypeScript sources in src/<name>/typescript. They are compiled after the Java classes of the
// source set, into a directory of its output.
sourceSets.all {
    val sourceSet = this
    val sources = layout.projectDirectory.dir("src/${sourceSet.name}/typescript")
    val classes = layout.buildDirectory.dir("classes/typescript/${sourceSet.name}")
    val work = layout.buildDirectory.dir("typescript/${sourceSet.name}")
    // The tests import from the TypeScript sources of the application. What a later compilation needs of those is
    // kept beside the classes of the application, where the compilation of the tests finds it. The tests are compiled
    // against the jar of the application and not against its directories of classes, as an application is against
    // the jar of a library.
    val own = files(sourceSet.java.classesDirectory)
    val against = if (sourceSet.name == SourceSet.MAIN_SOURCE_SET_NAME) {
        sourceSet.compileClasspath + own
    } else {
        (sourceSet.compileClasspath - sourceSets[SourceSet.MAIN_SOURCE_SET_NAME].output) + files(provider { tasks.named("jar") }) + own
    }
    val compile = tasks.register<JavaExec>(sourceSet.getCompileTaskName("typeScript")) {
        description = "Compiles the TypeScript sources of the ${sourceSet.name} source set."
        onlyIf { tsc.isPresent }
        dependsOn(sourceSet.compileJavaTaskName)
        classpath = typescriptCompiler + against
        mainClass.set("io.micronaut.typescript.tool.TypeScriptCompile")
        // the snapshot files of Vitest are kept with the sources, and are no input of the compiler
        inputs.files(fileTree(sources) { exclude("**/__snapshots__/**") }).withPropertyName("typeScriptSources").withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.files(against).withPropertyName("typeScriptClasspath").withNormalizer(ClasspathNormalizer::class)
        inputs.property("typeScriptNodeModules", nodeModules.orElse(""))

        outputs.dir(classes).withPropertyName("typeScriptClasses")
        outputs.dir(work).withPropertyName("typeScriptWork")
        argumentProviders.add(CommandLineArgumentProvider {
            (if (nodeModules.isPresent) listOf("--node-modules", nodeModules.get()) else listOf()) + listOf(
                "--tsc", tsc.get(),
                "--sources", sources.asFile.path,
                "--classpath", against.asPath,
                "--output", classes.get().asFile.path,
                "--work", work.get().asFile.path
                // no packages are named: the Java API of Micronaut, Jakarta and the JDK is declared, and the packages the
                // sources import (BL28)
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
    // -Pmicronaut.typescript.react-benchmark runs the comparison of where a React page is rendered
    if (providers.gradleProperty("micronaut.typescript.react-benchmark").isPresent) {
        systemProperty("micronaut.typescript.react-benchmark", "true")
    }
    // A snapshot of a test file written against Vitest is kept in __snapshots__ beside its source, as Vitest keeps
    // it on Node. -Pmicronaut.typescript.vitest.update=all writes every snapshot again; on a server of continuous
    // integration none is written, so that one that was not kept fails its test.
    val testSources = layout.projectDirectory.dir("src/test/typescript")
    systemProperty("micronaut.typescript.vitest.snapshots", testSources.asFile.path)
    inputs.files(fileTree(testSources) { include("**/__snapshots__/**") }).withPropertyName("vitestSnapshots").withPathSensitivity(PathSensitivity.RELATIVE)
    // -Pmicronaut.typescript.vitest.name selects tests of the files written against Vitest by their names
    providers.gradleProperty("micronaut.typescript.vitest.name").orNull?.let { systemProperty("micronaut.typescript.vitest.name", it) }
    providers.gradleProperty("micronaut.typescript.vitest.update").orNull?.let { systemProperty("micronaut.typescript.vitest.update", it) }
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
