import java.util.zip.ZipEntry
import java.util.zip.ZipFile

plugins {
    id("io.micronaut.build.internal.convention-base")
    id("io.micronaut.build.internal.convention-python")
    id("io.micronaut.build.internal.convention-typescript")
    id("me.champeau.jmh") version "0.7.4"
}

dependencies {
    annotationProcessor(projects.micronautInjectJava)
    jmhAnnotationProcessor(projects.micronautInjectJava)
    jmhAnnotationProcessor(libs.jmh.generator.annprocess)
    // the serializers of the data of io.micronaut.typescript.benchmark
    jmhAnnotationProcessor(libs.micronaut.serde.processor) {
        exclude(group = "io.micronaut")
    }
    jmhAnnotationProcessor(projects.micronautJsonCore)

    annotationProcessor(platform(libs.test.boms.micronaut.validation))
    annotationProcessor(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }

    compileOnly(platform(libs.test.boms.micronaut.validation))
    compileOnly(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }

    api(projects.micronautInject)
    api(projects.micronautInjectJavaTest)
    api(projects.micronautInjectPython)
    api(projects.micronautContextPython)
    api(projects.micronautHttpServer)
    api(projects.micronautHttpServerNetty)
    // the access logger's ConnectionMetadata resolves the QUIC channel class when it is initialized
    api(projects.micronautHttpNettyHttp3)
    api(projects.micronautHttpClient)
    api(projects.micronautJacksonDatabind)
    api(projects.micronautRouter)
    api(projects.micronautRuntime)
    api(projects.micronautRetry)
    api(projects.micronautCoreReactive)
    // the routes of io.micronaut.typescript.benchmark written in TypeScript, and the JSON they answer with. Micronaut
    // Serialization is the primary JSON mapper where it is on the class path, so the JSON of every benchmark here is
    // written and read by it
    api(projects.micronautContextTypescript)
    api(libs.micronaut.serde.jackson) {
        exclude(group = "io.micronaut", module = "micronaut-inject")
    }
    // FormDemuxerBenchmark decodes forms like the server does
    api(libs.managed.netty.contrib.multipart.core)

    api(platform(libs.test.boms.micronaut.validation))
    api(libs.managed.reactor)
    api(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }

    jmh(libs.jmh.core)
}

// The TypeScript sources of src/jmh/typescript are compiled by compileJmhTypeScript, where a TypeScript compiler is
// named or -Pmicronaut.typescript.provision installs one
typescript {
    compileSourceSets()
    packages.set("io.micronaut.,jakarta.,java.")
}

val jmhIncludes = providers.gradleProperty("jmh.includes")
    .map { it.split(",").map(String::trim).filter(String::isNotEmpty) }
    .getOrElse(listOf("io.micronaut.http.server.StartupBenchmark"))
val jmhFork = providers.gradleProperty("jmh.fork").map(String::toInt).getOrElse(1)
val jmhIterations = providers.gradleProperty("jmh.iterations").map(String::toInt).getOrElse(10)
val jmhWarmupIterations = providers.gradleProperty("jmh.warmupIterations").map(String::toInt).getOrElse(5)
val jmhProfilers = providers.gradleProperty("jmh.profilers")
    .map { it.split(",").map(String::trim).filter(String::isNotEmpty) }
    .getOrElse(emptyList())
val jmhPoolSizes = providers.gradleProperty("jmh.poolSizes")
    .map { it.split(",").map(String::trim).filter(String::isNotEmpty) }
// -Pjmh.benchmarkParameters='mode=STATIC;warm=false|true;fixture=shop' narrows a benchmark's @Param matrix
val jmhBenchmarkParameters = providers.gradleProperty("jmh.benchmarkParameters")
    .map { spec ->
        spec.split(";").map(String::trim).filter(String::isNotEmpty).associate { assignment ->
            val (name, values) = assignment.split("=", limit = 2)
            name.trim() to values.split("|").map(String::trim).filter(String::isNotEmpty)
        }
    }
val jmhHumanOutput = providers.gradleProperty("jmh.humanOutput")
    .map(layout.projectDirectory::file)
// Benchmark switches read by BenchOptions in the forked JMH JVM. A -D on the Gradle command line
// only reaches Gradle itself, so they are exposed as -P properties and forwarded as JVM arguments:
// -Pjmh.dateHeader=true, -Pjmh.accessLog=true
val jmhBenchSwitches = listOf(
    "jmh.dateHeader" to "micronaut.bench.date-header",
    "jmh.accessLog" to "micronaut.bench.access-log",
    // -Pjmh.pythonSampler=/path/histogram.txt profiles the Python side of the compilation pipeline
    "jmh.pythonSampler" to "micronaut.python.cpusampler"
).mapNotNull { (property, systemProperty) ->
    providers.gradleProperty(property).orNull?.let { "-D$systemProperty=$it" }
} + (if (jmhIncludes.any { it.contains("PythonPipelineBenchmark") }) listOf(
    // the stage timings PythonPipelineBenchmark reports; a JMH -jvmArgsAppend replaces the @Fork ones,
    // and no other benchmark pays for the instrumentation
    "-Dmicronaut.python.timings=true"
) else emptyList())

jmh {
    includes = jmhIncludes
    fork = jmhFork
    iterations = jmhIterations
    warmupIterations = jmhWarmupIterations
    profilers = jmhProfilers
    providers.gradleProperty("jmh.warmupTime").orNull?.let(warmup::set)
    providers.gradleProperty("jmh.timeOnIteration").orNull?.let(timeOnIteration::set)
    jmhPoolSizes.orNull?.let { sizes ->
        benchmarkParameters.put("poolSize", objects.listProperty(String::class.java).value(sizes))
    }
    jmhBenchmarkParameters.orNull?.forEach { (name, values) ->
        benchmarkParameters.put(name, objects.listProperty(String::class.java).value(values))
    }
    humanOutputFile.set(jmhHumanOutput)
    jvmArgsAppend.addAll(jmhBenchSwitches)
    duplicateClassesStrategy = DuplicatesStrategy.WARN
}

// The fat jar keeps every copy of a duplicated entry, so a service loader would only see the first
// META-INF/services file of each name. The service files are merged into one file per service.
val mergedServices = layout.buildDirectory.dir("jmh-merged-services")
val mergeJmhServices = tasks.register("mergeJmhServices") {
    val classpath = configurations.named("jmhRuntimeClasspath")
    val jmhOutput = sourceSets.named("jmh").map { it.output }
    val mainOutput = sourceSets.named("main").map { it.output }
    inputs.files(classpath, jmhOutput, mainOutput)
    outputs.dir(mergedServices)
    doLast {
        val services = sortedMapOf<String, LinkedHashSet<String>>()
        fun add(name: String, text: String) {
            val lines = services.getOrPut(name) { LinkedHashSet() }
            text.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.forEach(lines::add)
        }
        (jmhOutput.get().files + mainOutput.get().files + classpath.get().files).forEach { root ->
            if (root.isDirectory) {
                root.resolve("META-INF/services").listFiles()?.filter { it.isFile }?.forEach { add(it.name, it.readText()) }
            } else if (root.isFile && root.name.endsWith(".jar")) {
                val zip = ZipFile(root)
                try {
                    for (entry: ZipEntry in zip.entries().toList()) {
                        val name: String = entry.name
                        if (!entry.isDirectory && name.startsWith("META-INF/services/") && name.indexOf('/', "META-INF/services/".length) < 0) {
                            add(name.substringAfterLast('/'), zip.getInputStream(entry).bufferedReader().readText())
                        }
                    }
                } finally {
                    zip.close()
                }
            }
        }
        val dir = mergedServices.get().asFile.resolve("META-INF/services")
        dir.deleteRecursively()
        dir.mkdirs()
        services.forEach { (name, lines) -> dir.resolve(name).writeText(lines.joinToString("\n", postfix = "\n")) }
    }
}

tasks {
    processJmhResources {
        duplicatesStrategy = DuplicatesStrategy.WARN
    }

    named<Jar>("jmhJar") {
        isZip64 = true
        manifest.attributes["Multi-Release"] = "true"
        dependsOn(mergeJmhServices)
        val mergedDir = mergedServices.get().asFile
        // the merged files replace every copy of the service files of the classpath
        eachFile {
            if (path.startsWith("META-INF/services/") && !file.toPath().startsWith(mergedDir.toPath())) {
                exclude()
            }
        }
        from(mergedServices)
        // the GraalPy virtual filesystems stay in the module jars on the classpath: a copy in the
        // benchmark jar is a second instance GraalPy refuses to choose between
        exclude("GRAALPY-VFS/**")
    }
}

listOf("spotlessJavaCheck", "checkstyleMain", "checkstyleJmh").forEach {
    tasks.named(it) {
        enabled = false
    }
}
