import io.micronaut.build.internal.typescript.BundleWithEsbuild
import io.micronaut.build.internal.typescript.NpmPlatform
import io.micronaut.build.internal.typescript.TypeScriptTools

plugins {
    id("io.micronaut.build.internal.convention-test-library")
    id("io.micronaut.build.internal.convention-typescript")
}

dependencies {
    // what compiles the TypeScript sources, beside the compiler and the JSON mapper the convention names:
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
    implementation(libs.micronaut.serde.jackson)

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
    testImplementation(libs.micronaut.views.react) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.junit.jupiter.api)
    // what the logging example logged, as the logging system was handed it
    testImplementation(libs.logback.classic)
    // the customizers of the Netty pipeline in the guide
    testImplementation(libs.logbook.netty)
    testImplementation(libs.junit.jupiter.params)
    // runs a TypeScript test class whose tests fail, to see what JUnit is told
    testImplementation(libs.junit.platform.testkit)
    testRuntimeOnly(libs.junit.jupiter.engine)
}

// Every source set has TypeScript sources in src/<name>/typescript, compiled after its Java classes into a directory
// of its output, and only where a TypeScript compiler is named. A plugin of micronaut-build is to take the place of
// the convention, as io.micronaut.build.internal.python does for Python.
typescript {
    compileSourceSets()
    // The test files written against Vitest need the vitest package: its declarations to compile, its modules to
    // run. Without a node_modules directory that has it those files are left out, and the other tests run.
    npmModules("vitest")
}

// The tests that render a React page need a bundle of React and its components for the server, as a bundler writes
// it, at views/ssr-components.mjs on the class path. esbuild writes it from src/test/react with the react and
// react-dom packages that .github/typescript/package-lock.json pins, which -Pmicronaut.typescript.provision installs
// with esbuild itself. -Pmicronaut.typescript.react-bundle names a bundle written elsewhere instead. With neither, the
// React tests are skipped.
val namedReactBundle = providers.gradleProperty("micronaut.typescript.react-bundle")
val reactResources = layout.buildDirectory.dir("react-bundle")
val copyReactBundle = tasks.register<Copy>("copyReactBundle") {
    description = "Puts a React server bundle named by -Pmicronaut.typescript.react-bundle where the React module of Micronaut Views looks for it."
    // values of the configuration of the task, which the configuration cache keeps, and not of the script
    val projectDirectory = layout.projectDirectory.asFile
    onlyIf { namedReactBundle.isPresent }
    from(namedReactBundle.map { listOf(projectDirectory.resolve(it)) }.orElse(listOf()))
    into(reactResources.map { it.dir("views") })
    rename { "ssr-components.mjs" }
}
val typescriptTools: TypeScriptTools = TypeScriptTools.of(project)
val builtReactResources = layout.buildDirectory.dir("react-bundle-built")
val bundleReact = tasks.register<BundleWithEsbuild>("bundleReact") {
    description = "Bundles React and the page components of src/test/react for the server with esbuild."
    val sources = layout.projectDirectory.dir("src/test/react")
    entryPoint = sources.file("server.jsx")
    this.sources.from(sources)
    // React writes a stream of the type "bytes", which the ReadableStream of the run time does not support yet
    injected.from(sources.file("streams.js"))
    options.addAll("--format=esm", "--platform=browser", "--target=es2022", "--define:process.env.NODE_ENV=\"production\"")
    nodeModules = typescriptTools.nodeModules
    executable = NpmPlatform.host().esbuildExecutable()
    // the packages the build installs have esbuild for every platform of the TypeScript workflow; a directory that is
    // named may have none, and the React tests are skipped then
    required = typescriptTools.isNodeModulesProvisioned
    bundle = builtReactResources.map { it.file("views/ssr-components.mjs") }
    val nodeModulesNamed = typescriptTools.nodeModules.map { true }.orElse(false)
    onlyIf { nodeModulesNamed.get() }
    typescriptTools.usedBy(this)
}

dependencies {
    if (namedReactBundle.isPresent) {
        testRuntimeOnly(files(reactResources).builtBy(copyReactBundle))
    } else {
        testRuntimeOnly(files(builtReactResources).builtBy(bundleReact))
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform {
        // tests that fail on purpose are run by a test that checks how they fail
        excludeTags("fails")
    }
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
