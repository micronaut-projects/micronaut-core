plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    binaryCompatibility {
        enabledAfter("5.4.0")
    }
}

dependencies {
    api(projects.micronautInjectTypescript)
    api(projects.micronautInjectJavaTest)
    api(projects.micronautContext)
    // a context built from TypeScript sources runs them
    api(projects.micronautContextTypescript)
    api(libs.managed.groovy)
    api(libs.spock) {
        exclude(module = "groovy-all")
    }

    // the Java API the specifications import from TypeScript
    testImplementation(projects.micronautHttp)
    // renders the type arguments, as for every language
    testImplementation(projects.micronautInjectTestUtils)
    testImplementation(libs.managed.jakarta.annotation.api)
    // subscribes to what an async generator publishes
    testImplementation(libs.managed.reactor)
    // with the Netty server the JavaScript runs on the event loops that serve requests
    testImplementation(projects.micronautHttpServerNetty)
    // a controller written in TypeScript is called over HTTP, and its routes are checked as a Java controller's are
    testImplementation(projects.micronautHttpClient)
    testImplementation(projects.micronautHttpValidation)
    // a route written in TypeScript is also asked for over HTTP/3
    testImplementation(projects.micronautHttpNettyHttp3)
    // advice of the framework around a method written in TypeScript
    testImplementation(projects.micronautRetry)
    // constraints on a data class and on the parameters of a method, and the visitors that read them
    testImplementation(platform(libs.test.boms.micronaut.validation))
    testImplementation(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }
    testImplementation(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }
    // a data class is written and read as JSON by Micronaut Serialization
    testImplementation("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")
    testImplementation("io.micronaut.serde:micronaut-serde-support:${libs.versions.micronaut.serde.get()}")
    // the visitors that configure reflection for a native image, and that write a client for the browser
    testImplementation(projects.micronautGraal)
    testImplementation(projects.micronautHttpBrowserClient)
    // a message listener is written in TypeScript
    testImplementation(projects.micronautMessaging)
}

// -Pmicronaut.typescript.node-modules names a node_modules directory that has the vitest package. The specification
// that runs tests with Vitest needs its modules where the run time finds modules, and its declarations where the
// TypeScript compiler finds them.
val nodeModules = providers.gradleProperty("micronaut.typescript.node-modules")
val vitestModules = layout.buildDirectory.dir("vitest-modules")
// What reads the packages: the tool of the compiler module, and a JSON mapper for the package descriptions
val npmPackager: Configuration by configurations.creating {
    isCanBeConsumed = false
}
val packageVitest = tasks.register<JavaExec>("packageVitest") {
    description = "Writes the modules of the vitest package where the TypeScript run time finds them."
    onlyIf { nodeModules.isPresent }
    classpath = npmPackager
    mainClass.set("io.micronaut.typescript.tool.NpmPackages")
    outputs.dir(vitestModules)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(nodeModules.get(), vitestModules.get().asFile.path, "vitest")
    })
}

dependencies {
    npmPackager(projects.micronautInjectTypescript)
    npmPackager("io.micronaut.serde:micronaut-serde-jackson:${libs.versions.micronaut.serde.get()}")
    // a specification reads what the run time logs
    testImplementation(libs.logback.classic)
    // a debugger attaches to the JavaScript of an application through the inspector of GraalVM
    testRuntimeOnly("org.graalvm.polyglot:inspect:${libs.versions.managed.graal.get()}") {
        artifact {
            type = "pom"
        }
    }
    // runs test files with the vitest package, and brings the modules that start a run
    testImplementation(projects.micronautContextTypescriptVitest)
    testRuntimeOnly(files(vitestModules).builtBy(packageVitest))
}

tasks {
    sourcesJar {
        from("$projectDir/src/main/groovy")
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The specifications compile TypeScript, so they run only when the compiler executable is named
    val tsc = providers.gradleProperty("micronaut.typescript.tsc")
        .orElse(providers.environmentVariable("MICRONAUT_TYPESCRIPT_TSC"))
    if (tsc.isPresent) {
        systemProperty("micronaut.typescript.tsc", tsc.get())
    }
    // -Pmicronaut.typescript.maven names the mvn executable, for the specification that has Maven pack a library
    val maven = providers.gradleProperty("micronaut.typescript.maven")
    if (maven.isPresent) {
        systemProperty("micronaut.typescript.maven", maven.get())
    }
    if (nodeModules.isPresent) {
        // the compiler resolves `vitest` in this directory, for the declarations of the package
        systemProperty("micronaut.typescript.node-modules", nodeModules.get())
    }
}

// PARITY.md says what answers each compiler specification of the other languages. A specification that is added or
// moved needs an entry, and so does the answer that an entry names.
val checkTypeScriptParity = tasks.register("checkTypeScriptParity") {
    group = "verification"
    description = "Checks that PARITY.md has an entry for every compiler specification of the other languages."
    val root = rootDir
    val inventory = layout.projectDirectory.file("PARITY.md").asFile
    val specifications = fileTree(rootDir) {
        include("*/src/test/**/*.groovy", "*/src/test/**/*.kt", "*/src/test/**/*.java")
    }
    val answers = files(fileTree(layout.projectDirectory.dir("src/test")), fileTree(rootDir.resolve("test-suite-typescript/src/test")))
    val marker = layout.buildDirectory.file("parity/checked.txt")
    inputs.file(inventory).withPathSensitivity(PathSensitivity.NONE)
    inputs.files(specifications).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(marker)
    doLast {
        val base = Regex("""\bextends\s+(AbstractTypeElementSpec|AbstractBeanDefinitionSpec|AbstractKotlinCompilerSpec|""" +
            """AbstractPythonTypeElementSpec|AbstractEvaluatedExpressionsSpec)\b""")
        val statuses = setOf("covered", "partial", "candidate", "by-reference", "not-applicable", "unsupported")
        val expected = specifications.files.filter { base.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        val names = answers.files.map { it.nameWithoutExtension }.toSet()
        val problems = mutableListOf<String>()
        val entries = mutableSetOf<String>()
        val references = mutableMapOf<String, String>()
        val specificationName = Regex("""\b[A-Z][A-Za-z0-9]*(?:Spec|Test)\b""")
        val entry = Regex("""^- `([^`]+)` \((\d+), P\d\) - ([a-z-]+)(?:: (.+?))?\. """)
        inventory.readLines().filter { it.startsWith("- `") && it.contains("/") }.forEach { line ->
            val match = entry.find("$line ")
            if (match == null) {
                problems += "not an entry: ${line.take(160)}"
            } else {
                val (path, _, status, answer) = match.destructured
                if (!entries.add(path)) {
                    problems += "two entries: $path"
                }
                if (status !in statuses) {
                    problems += "the status $status of $path is none of $statuses"
                }
                val named = specificationName.findAll(answer).map { it.value }.toList()
                if ((status == "covered" || status == "partial") && named.isEmpty()) {
                    problems += "no specification answers $path"
                }
                if (status == "covered" || status == "partial") {
                    named.filter { it !in names }.forEach {
                        problems += "$path is answered by $it, which does not exist"
                    }
                }
                if (status == "by-reference" && answer.startsWith("inject-") && !answer.contains(' ')) {
                    references[path] = answer
                }
            }
        }
        references.filter { it.value !in entries }.forEach {
            problems += "${it.key} refers to ${it.value}, which has no entry"
        }
        var corpus = ""
        val counts = mutableMapOf<String, MutableMap<String, Int>>()
        inventory.readLines().forEach { line ->
            if (line.startsWith("## ")) {
                corpus = line.removePrefix("## ").substringBefore(',').trim()
            } else {
                entry.find("$line ")?.let { counts.getOrPut(corpus) { mutableMapOf() }.merge(it.groupValues[3], 1, Int::plus) }
            }
        }
        val columns = listOf("covered", "partial", "candidate", "by-reference", "not-applicable", "unsupported")
        inventory.readLines().filter { line -> counts.keys.any { line.startsWith("| $it |") } }.forEach { line ->
            val cells = line.split('|').map { it.trim() }
            val found = columns.map { counts.getValue(cells[1])[it] ?: 0 }
            if (cells.subList(4, 10) != found.map { it.toString() }) {
                problems += "the counts of ${cells[1]} are $found"
            }
        }
        (expected - entries).sorted().forEach { problems += "no entry: $it" }
        (entries - expected).sorted().forEach { problems += "an entry for a specification that does not exist: $it" }
        if (problems.isNotEmpty()) {
            throw GradleException("PARITY.md does not match the compiler specifications:\n  " +
                problems.joinToString("\n  "))
        }
        marker.get().asFile.writeText("${entries.size} entries")
    }
}
tasks.named("check") {
    dependsOn(checkTypeScriptParity)
}
