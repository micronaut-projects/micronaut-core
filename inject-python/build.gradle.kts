import io.micronaut.build.python.PythonVfsBytecodeCompile

plugins {
    id("io.micronaut.build.internal.convention-library")
}

micronautBuild {
    core {
        usesMicronautTest()
    }
    binaryCompatibility {
        // no released version to compare against yet: the baseline lookup fails for 5.3.0
        enabled = false
    }
}

dependencies {
    api(projects.micronautCoreProcessor)
    api(projects.micronautInjectJava)
    api(mnSourcegen.micronaut.sourcegen.generator.java)
    api(mnSourcegen.micronaut.sourcegen.generator)
    api(mnSourcegen.micronaut.sourcegen.annotations)
    api(libs.managed.graalpy) {
        artifact {
            type = "pom"
        }
    }
    api(libs.managed.graalpy.embedding) {
        exclude(group = "org.graalvm.python", module = "python-bouncycastle-support")
    }
    compileOnly(libs.jetbrains.annotations)

    testImplementation(projects.micronautContext)
    testImplementation(projects.micronautAop)
    testImplementation(projects.micronautContextPython)
    testImplementation(projects.micronautHttp)
    // the Java stub of a Python enum carries Jackson's @JsonValue
    testImplementation(libs.managed.jackson.annotations)
}
tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

val compileVfsPythonBytecode = tasks.register<PythonVfsBytecodeCompile>("compileVfsPythonBytecode") {
    sourceDirectory.set(layout.projectDirectory.dir("src/main/resources/GRAALPY-VFS/io.micronaut/micronaut-inject-python"))
    destinationDirectory.set(layout.buildDirectory.dir("generated/resources/python-bytecode/GRAALPY-VFS/io.micronaut/micronaut-inject-python"))
    filesListPath.set("fileslist.txt")
    compilerClasspath.from(configurations.runtimeClasspath)
    compilerClasspath.from(files(tasks.compileJava.flatMap { it.destinationDirectory }))
}

tasks.processResources {
    exclude("GRAALPY-VFS/io.micronaut/micronaut-inject-python/**")
    from(compileVfsPythonBytecode) {
        into("GRAALPY-VFS/io.micronaut/micronaut-inject-python")
    }
}

noReflection {
    allowIn("io.micronaut.python.compiler.InMemoryBeanDefinitionsProvider", "REFLECTIVE_ACCESS")
    allowIn("io.micronaut.python.compiler.IncrementalCompilation", "ENUM_CONSTANTS")
    allowIn("io.micronaut.python.compiler.JavaFileObjectClassLoader", "CLASS_LOADING")
    allowIn("io.micronaut.python.compiler.PyronautJavaCompiler", "CLASS_LOADING", "CLASS_NAMES", "SERVICE_LOADING")
    allowIn("io.micronaut.python.processing.PythonProcessingSession", "CLASS_LOADING", "HANDLES")
    allowIn("io.micronaut.python.processing.PythonStubGenerator", "CLASS_MEMBERS", "REFLECTIVE_ACCESS")
    allowIn("io.micronaut.python.processing.annotation.AnnotationMemberReflection", "CLASS_MEMBERS")
    allowIn("io.micronaut.python.processing.annotation.PythonAnnotationValues", "REFLECTIVE_ACCESS")
    allowIn("io.micronaut.python.processing.beans.PythonBeanDefinitionProcessor", "CLASS_NAMES")
    allowIn("io.micronaut.python.processing.element.AbstractPythonClassElement", "CLASS_NAMES")
    allowIn("io.micronaut.python.processing.element.AbstractPythonElement", "ENUM_CONSTANTS")
    allowIn("io.micronaut.python.processing.element.PythonAnnotationElement", "ENUM_CONSTANTS")
    allowIn("io.micronaut.python.processing.element.PythonScriptElement", "SERVICE_LOADING")
    allowIn("io.micronaut.python.imports.PythonImportMappings", "SERVICE_LOADING")
    allowIn("io.micronaut.python.processing.element.TypeAnnotatedClassElement", "CLASS_NAMES")
    allowIn("io.micronaut.python.processing.util.PythonAnnotationTypes", "ANNOTATIONS", "CLASS_MEMBERS", "CLASS_NAMES", "ENUM_CONSTANTS")
    allowIn("io.micronaut.python.processing.visitor.LoadedVisitor", "GENERIC_SIGNATURES")
    allowIn("io.micronaut.python.processing.visitor.PythonTypeElementVisitorProcessor", "ANNOTATIONS", "CLASS_NAMES", "SERVICE_LOADING")
}
tasks.withType<Checkstyle>().configureEach {
    // a worker of its own: in a shared Checkstyle worker the large stub generator exhausts the default heap
    maxHeapSize = "1g"
}
// pytest for the tests of pytest's assertion rewriting: -Ppytest-path names the site-packages of an environment that has
// it, and otherwise the Python CI installs it into the build directory with the python3 of the runner (pytest and its
// dependencies are pure Python, which the processor's GraalPy context imports)
val pytestVersion = libs.versions.pytest.get()
val pytestPath = providers.gradleProperty("pytest-path")
val installedPytest = layout.buildDirectory.dir("pytest/$pytestVersion")
val installPytest = tasks.register<Exec>("installPytest") {
    group = "verification"
    description = "Installs pytest for the tests of pytest's assertion rewriting"
    inputs.property("pytestVersion", pytestVersion)
    outputs.dir(installedPytest)
    commandLine("python3", "-m", "pip", "install", "--quiet", "--disable-pip-version-check", "--no-compile",
        "--target", installedPytest.get().asFile.absolutePath, "pytest==$pytestVersion")
}
tasks.withType<Test>().configureEach {
    if (pytestPath.isPresent) {
        systemProperty("micronaut.test.pytest.path", pytestPath.get())
    } else if (providers.gradleProperty("python-ci").isPresent) {
        dependsOn(installPytest)
        systemProperty("micronaut.test.pytest.path", installedPytest.get().asFile.absolutePath)
    }
}
