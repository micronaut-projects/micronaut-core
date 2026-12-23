import io.micronaut.build.internal.typescript.TypeScriptToolVersions
import io.micronaut.build.internal.typescript.TypeScriptTools

plugins {
    id("io.micronaut.build.internal.convention-library")
    id("io.micronaut.build.internal.convention-typescript")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

noReflection {
    // The processors of a compilation are found on the class path as the Java compiler finds them. It is a step of
    // a build and never runs in an application.
    allowIn("io.micronaut.typescript.tool.TypeScriptJavaCompiler", "SERVICE_LOADING")
}

dependencies {
    // JsonWriter writes the requests, and the element model the compiler will produce lives here
    api(projects.micronautCoreProcessor)
    // the Java compiler hosts the processing: Java types, the annotation types and the classes that are written
    api(projects.micronautInjectJava)
    // what the build-time support of every guest language shares, such as how a signature is written in Java
    api(projects.micronautInjectPolyglot)
    // the Java types that stand for the TypeScript ones are built as Sourcegen models and written as Java source
    api(mnSourcegen.micronaut.sourcegen.generator.java)
    api(mnSourcegen.micronaut.sourcegen.generator)
    // the visitors of the generator need their annotations wherever the generator is on a compiler's class path
    api(mnSourcegen.micronaut.sourcegen.annotations)
    // JsonMapper and JsonNode read the responses. The mapper implementation comes from the class path of whoever runs
    // the compiler: this module does not depend on Micronaut Serialization, which depends on core.
    api(projects.micronautJsonCore)

    // the JsonMapper implementation of the tests: Micronaut Serialization on Jackson
    testRuntimeOnly(libs.micronaut.serde.jackson)

    testImplementation(libs.junit.jupiter)
    // the Java API the typings spike declares
    testImplementation(projects.micronautHttpClientCore)
    testImplementation(projects.micronautHttpServer)
    testImplementation(projects.micronautRouter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The module's sources are large enough that Checkstyle ran out of the default heap of its worker on CI. The heap
// of the worker is an incubating property of Gradle, and the only way to give it one.
tasks.withType<Checkstyle>().configureEach {
    @Suppress("UnstableApiUsage")
    maxHeapSize.set("1g")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        showStandardStreams = true
    }
}

// The release of the TypeScript compiler the client speaks the protocol of is the one .github/typescript/package.json
// pins, which Renovate updates: TscApiClient.COMPILER_VERSION reads it from a resource written here. A release needs
// the syntax tables of its own, which inject-typescript/generate-syntax-tables.mjs writes, so an update of the compiler
// without them fails here, naming what to run.
val compilerVersionResources = layout.buildDirectory.dir("generated/typescript-compiler-version")
val writeCompilerVersion = tasks.register("writeTypeScriptCompilerVersion") {
    description = "Writes the version of the TypeScript compiler that " + TypeScriptToolVersions.PACKAGE_FILE + " pins, for TscApiClient."
    val packageFile = rootProject.layout.projectDirectory.file(TypeScriptToolVersions.PACKAGE_FILE)
    val tables = layout.projectDirectory.dir("src/main/resources/io/micronaut/typescript/compiler/api")
    val output = compilerVersionResources.map { it.file("io/micronaut/typescript/compiler/api/compiler.version") }
    inputs.file(packageFile).withPropertyName("packageFile").withPathSensitivity(PathSensitivity.NONE)
    inputs.dir(tables).withPropertyName("syntaxTables").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(compilerVersionResources).withPropertyName("resources")
    doLast {
        val version = TypeScriptToolVersions.read(packageFile.asFile).compiler()
        val kinds = tables.dir("tsc-$version").file("syntax-kinds.properties").asFile
        if (!kinds.isFile) {
            throw GradleException("There are no syntax tables for TypeScript $version, which ${TypeScriptToolVersions.PACKAGE_FILE} pins: " +
                "with a checkout of microsoft/TypeScript at the tag of that release, in inject-typescript run\n" +
                "  mkdir -p src/main/resources/io/micronaut/typescript/compiler/api/tsc-$version\n" +
                "  node generate-syntax-tables.mjs <TypeScript>/packages/typescript/enums/syntaxKind.d.ts " +
                "<TypeScript>/packages/typescript/src/api/node/protocol.generated.ts " +
                "src/main/resources/io/micronaut/typescript/compiler/api/tsc-$version <tag>")
        }
        val file = output.get().asFile
        file.parentFile.mkdirs()
        file.writeText(version + "\n")
    }
}
sourceSets.main {
    resources.srcDir(writeCompilerVersion)
}

// The lock that pins that release by hash, and the npm packages the tests of an application run with: a build that
// compiles TypeScript with this module installs the native compiler from it, as the plugin of micronaut-build does.
tasks.processResources {
    from(rootProject.layout.projectDirectory.file(TypeScriptTools.LOCK_FILE)) {
        into("META-INF/micronaut/typescript")
    }
}
