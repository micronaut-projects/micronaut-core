import org.graalvm.buildtools.gradle.dsl.GraalVMExtension
import org.graalvm.buildtools.gradle.dsl.GraalVMReachabilityMetadataRepositoryExtension

plugins {
    id("io.micronaut.build.internal.convention-test-library")
    id("io.micronaut.build.internal.convention-typescript")
}

description = "Test suite for an application written in TypeScript in a native image"

// A native image of GraalJS takes minutes and several gigabytes of memory to build, so the native tests of this module
// are opt-in. The native plugin is only applied, and nativeTest only exists, with -PtypescriptNativeTests=true (or with
// the ORG_GRADLE_PROJECT_typescriptNativeTests=true environment variable). The GraalVM workflows run the nativeTest
// tasks they find in the build, so they do not run this module. The native job of the TypeScript CI workflow
// (.github/workflows/typescript.yml) does, with the property. See README.md.
val nativeTests = providers.gradleProperty("typescriptNativeTests").map { it.toBoolean() }.getOrElse(false)

dependencies {
    // what compiles the TypeScript sources, beside the compiler and the JSON mapper the convention names:
    // the visitors of validation, for the validated body
    typescriptCompiler(platform(libs.test.boms.micronaut.validation))
    typescriptCompiler(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }

    annotationProcessor(projects.micronautInjectJava)

    implementation(projects.micronautRuntime)
    implementation(projects.micronautContextTypescript)
    implementation(projects.micronautHttpServerNetty)
    // what fetch sends with
    implementation(projects.micronautHttpClient)
    implementation(libs.micronaut.serde.jackson)
    implementation(platform(libs.test.boms.micronaut.validation))
    implementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    runtimeOnly(libs.logback.classic)

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
}

// The TypeScript sources are among the classes of the application: the image is built from the same class path the
// JVM runs. They are compiled only where there is a compiler.
typescript {
    compileSourceSets()
}
tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // a value of the configuration of the task, which the configuration cache keeps, and not of the script
    val tsc = typescript.tsc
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
                    buildArgs.add($$"--initialize-at-build-time=org.junit.platform.commons.logging.LoggerFactory$DelegatingLogger")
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
        val tsc = typescript.tsc
        onlyIf { tsc.isPresent }
    }
}
