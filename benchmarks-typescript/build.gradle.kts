import java.util.zip.ZipEntry
import java.util.zip.ZipFile

plugins {
    id("io.micronaut.build.internal.convention-base")
    id("me.champeau.jmh") version "0.7.4"
}

// JMH benchmarks of TypeScript on Micronaut, end to end: a request through the server's pipeline on an embedded
// channel, to a route written in TypeScript and to the same route written in Java. The routes are those of
// test-suite-typescript-benchmark, HttpArena's baseline and JSON profiles.
//
// A module of its own, beside benchmarks: these routes write JSON with Micronaut Serialization, whose mapper is the
// primary one where it is on the class path, and the benchmarks of that module measure Jackson Databind.
dependencies {
    jmhAnnotationProcessor(libs.jmh.generator.annprocess)
    jmh(libs.jmh.core)
    jmh(project(":test-suite-typescript-benchmark"))
    jmh(projects.micronautRuntime)
    jmh(projects.micronautContextTypescript)
    jmh(projects.micronautHttpServerNetty)
    jmh("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}") {
        exclude(group = "io.micronaut", module = "micronaut-inject")
    }
    jmhRuntimeOnly(libs.logback.classic)
}

val jmhIncludes = providers.gradleProperty("jmh.includes")
    .map { it.split(",").map(String::trim).filter(String::isNotEmpty) }
    .getOrElse(listOf("io.micronaut.typescript.benchmark.JsonRouteBenchmark"))
val jmhProfilers = providers.gradleProperty("jmh.profilers")
    .map { it.split(",").map(String::trim).filter(String::isNotEmpty) }
    .getOrElse(emptyList())
// -Pjmh.benchmarkParameters='lang=typescript;route=JSON|JSON_WRITTEN' narrows a benchmark's @Param matrix
val jmhBenchmarkParameters = providers.gradleProperty("jmh.benchmarkParameters")
    .map { spec ->
        spec.split(";").map(String::trim).filter(String::isNotEmpty).associate { assignment ->
            val (name, values) = assignment.split("=", limit = 2)
            name.trim() to values.split("|").map(String::trim).filter(String::isNotEmpty)
        }
    }

jmh {
    includes = jmhIncludes
    fork = providers.gradleProperty("jmh.fork").map(String::toInt).getOrElse(1)
    iterations = providers.gradleProperty("jmh.iterations").map(String::toInt).getOrElse(5)
    warmupIterations = providers.gradleProperty("jmh.warmupIterations").map(String::toInt).getOrElse(5)
    profilers = jmhProfilers
    providers.gradleProperty("jmh.warmupTime").orNull?.let(warmup::set)
    providers.gradleProperty("jmh.timeOnIteration").orNull?.let(timeOnIteration::set)
    jmhBenchmarkParameters.orNull?.forEach { (name, values) ->
        benchmarkParameters.put(name, objects.listProperty(String::class.java).value(values))
    }
    providers.gradleProperty("jmh.humanOutput").map(layout.projectDirectory::file).orNull?.let(humanOutputFile::set)
    providers.gradleProperty("jmh.resultsFile").map(layout.projectDirectory::file).orNull?.let(resultsFile::set)
    resultFormat = "JSON"
    duplicateClassesStrategy = DuplicatesStrategy.WARN
}

// The fat jar keeps every copy of a duplicated entry, so a service loader would only see the first
// META-INF/services file of each name. The service files are merged into one file per service, as in benchmarks.
val mergedServices = layout.buildDirectory.dir("jmh-merged-services")
val mergeJmhServices = tasks.register("mergeJmhServices") {
    val classpath = configurations.named("jmhRuntimeClasspath")
    val jmhOutput = sourceSets.named("jmh").map { it.output }
    inputs.files(classpath, jmhOutput)
    outputs.dir(mergedServices)
    doLast {
        val services = sortedMapOf<String, LinkedHashSet<String>>()
        fun add(name: String, text: String) {
            val lines = services.getOrPut(name) { LinkedHashSet() }
            text.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.forEach(lines::add)
        }
        (jmhOutput.get().files + classpath.get().files).forEach { root ->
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
        eachFile {
            if (path.startsWith("META-INF/services/") && !file.toPath().startsWith(mergedDir.toPath())) {
                exclude()
            }
        }
        from(mergedServices)
    }
}

listOf("spotlessJavaCheck", "checkstyleMain", "checkstyleJmh").forEach {
    tasks.named(it) {
        enabled = false
    }
}
