import org.graalvm.buildtools.gradle.dsl.GraalVMExtension
import org.graalvm.buildtools.gradle.dsl.GraalVMReachabilityMetadataRepositoryExtension

plugins {
    id("io.micronaut.build.internal.convention-test-library")
}

description = "Test suite for an application written in TypeScript in a native image"

// A native image of GraalJS takes minutes and several gigabytes of memory to build, so the native tests of this module
// are opt-in. The native plugin is only applied, and nativeTest only exists, with -PtypescriptNativeTests=true (or with
// the ORG_GRADLE_PROJECT_typescriptNativeTests=true environment variable). The GraalVM workflows run the nativeTest
// tasks they find in the build, so they do not run this module. The native job of the TypeScript CI workflow
// (.github/workflows/typescript.yml) does, with the property. See README.md.
val nativeTests = providers.gradleProperty("typescriptNativeTests").map { it.toBoolean() }.getOrElse(false)

// What compiles the TypeScript sources: the compiler this repository builds, as in test-suite-typescript.
val typescriptCompiler: Configuration by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    typescriptCompiler(projects.micronautInjectTypescript)
    // the compiler reads JSON with the mapper it finds: the build that runs it supplies one
    typescriptCompiler("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")
    // the visitors of validation, for the validated body
    typescriptCompiler(platform(libs.test.boms.micronaut.validation))
    typescriptCompiler(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }

    annotationProcessor(projects.micronautInjectJava)

    implementation(projects.micronautRuntime)
    implementation(projects.micronautContextTypescript)
    implementation(projects.micronautHttpServerNetty)
    implementation("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")
    implementation(platform(libs.test.boms.micronaut.validation))
    implementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    runtimeOnly(libs.logback.classic)

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
}

// The sources are compiled only where the executable of the TypeScript compiler is named
val tsc = providers.gradleProperty("micronaut.typescript.tsc")
    .orElse(providers.environmentVariable("MICRONAUT_TYPESCRIPT_TSC"))

val main: SourceSet = sourceSets.main.get()
val tsSources = layout.projectDirectory.dir("src/main/typescript")
val tsClasses = layout.buildDirectory.dir("classes/typescript/main")
val tsWork = layout.buildDirectory.dir("typescript/main")
val against = main.compileClasspath + files(main.java.classesDirectory)
val compileTypeScript = tasks.register<JavaExec>("compileTypeScript") {
    description = "Compiles the TypeScript sources of the application."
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
            "--work", tsWork.get().asFile.path
        )
    })
    doFirst {
        // a class that is no longer written must not stay behind
        delete(tsClasses)
    }
}
// among the classes of the application: the image is built from the same class path the JVM runs
(main.output.classesDirs as ConfigurableFileCollection).from(files(tsClasses).builtBy(compileTypeScript))

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    onlyIf { tsc.isPresent }
    testLogging {
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

if (nativeTests) {
    apply(plugin = "org.graalvm.buildtools.native")

    configure<GraalVMExtension> {
        toolchainDetection = false
        (this as ExtensionAware).configure<GraalVMReachabilityMetadataRepositoryExtension> {
            enabled = true
        }
        binaries {
            all {
                if (JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_21)) {
                    buildArgs.add("--initialize-at-build-time=org.junit.platform.commons.logging.LoggerFactory\$DelegatingLogger")
                    buildArgs.add("--initialize-at-build-time=org.junit.platform.suite.engine.IsSuiteClass")
                    buildArgs.add("--initialize-at-build-time=org.junit.platform.suite.engine.IsPotentialTestContainer")
                }
                // No resources are detected and no language is named here: what the image needs of TypeScript is the
                // metadata that context-typescript carries and that the TypeScript compilation writes.
            }
            named("main") {
                // the application alone, for measurements: nativeCompile. The module is a library to Gradle, whose
                // image would be a shared library
                mainClass.set("io.micronaut.context.typescript.TypeScriptApplication")
                sharedLibrary.set(false)
            }
        }
    }

    configurations.named("nativeImageTestClasspath") {
        exclude(group = "org.apache.groovy")
        exclude(group = "org.spockframework")
    }

    tasks.matching { it.name == "nativeTestCompile" || it.name == "nativeCompile" }.configureEach {
        onlyIf { tsc.isPresent }
    }
}
