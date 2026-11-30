/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.build.internal.typescript

import groovy.transform.CompileStatic
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.ConfigurableFileTree
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.ClasspathNormalizer
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.util.PatternFilterable
import org.gradle.jvm.tasks.Jar
import org.gradle.process.CommandLineArgumentProvider

/**
 * What the {@code io.micronaut.build.internal.convention-typescript} plugin gives a project: where the TypeScript
 * compiler and the npm packages are, and the tasks that use them.
 */
@CompileStatic
abstract class TypeScriptExtension {

    /**
     * The configuration with the modules that compile TypeScript and read npm packages.
     */
    public static final String COMPILER_CONFIGURATION = "typescriptCompiler"

    private final Project project
    private final TypeScriptTools tools
    private boolean compiles

    TypeScriptExtension(Project project, TypeScriptTools tools) {
        this.project = project
        this.tools = tools
    }

    /**
     * @return The executable of the TypeScript compiler. It is absent where none is named and none is provisioned:
     * what compiles TypeScript is skipped then.
     */
    Provider<String> getTsc() {
        tools.tsc
    }

    /**
     * @return The {@code node_modules} directory with the npm packages of the tests, absent as the compiler is
     */
    Provider<String> getNodeModules() {
        tools.nodeModules
    }

    /**
     * @return The prefixes of the Java packages the compiler declares to the sources, separated by commas. Without
     * a value the compiler declares the API of Micronaut, Jakarta and the JDK, and the packages the sources import.
     */
    abstract Property<String> getPackages()

    /**
     * Declares that a task uses the compiler or the packages, so that it runs after the build has installed them.
     * The tasks this extension registers and the tests are declared already.
     *
     * @param task The task
     */
    void usedBy(org.gradle.api.Task task) {
        tools.usedBy(task)
    }

    /**
     * @return The executable of the TypeScript compiler as a file the tasks that run it read, none where no compiler
     * is named: another compiler at the same path, as one installed again, is another input of those tasks
     */
    FileCollection getCompiler() {
        Project project = this.project
        Provider<String> tsc = tools.tsc
        project.files(project.provider {
            tsc.isPresent() ? [tsc.get()] : []
        })
    }

    // What tells one installation of npm packages from another, where the directory is the same: the description
    // of each package, and the file a package manager keeps in the directory. An upgrade of a package is another
    // input of the tasks that read the directory.
    private FileCollection installed(Provider<String> nodeModules) {
        Project project = this.project
        project.files(project.provider {
            if (!nodeModules.isPresent()) {
                return (FileCollection) project.files()
            }
            (FileCollection) project.fileTree(nodeModules.get()).matching { PatternFilterable pattern ->
                pattern.include("*/package.json", "@*/*/package.json", ".package-lock.json", ".modules.yaml", ".yarn-state.yml", ".yarn-integrity")
            }
        })
    }

    /**
     * Compiles the TypeScript sources of every source set. The sources of a source set are in
     * {@code src/<name>/typescript}. A {@code compile<Name>TypeScript} task compiles them after the Java classes of
     * the source set, into a directory of its output. The modules of the {@code typescriptCompiler} configuration
     * compile them, and compile the sources that changed where the output of the last run is there: the tool removes
     * what it wrote before and no longer writes. Without a compiler the tasks and the tests of the project are skipped.
     */
    void compileSourceSets() {
        if (compiles) {
            return
        }
        compiles = true
        Configuration compiler = project.configurations.getByName(COMPILER_CONFIGURATION)
        SourceSetContainer sourceSets = project.extensions.getByType(SourceSetContainer)
        Provider<String> tsc = tools.tsc
        Provider<String> nodeModules = tools.nodeModules
        Property<String> packages = this.packages
        FileCollection executable = getCompiler()
        sourceSets.all { SourceSet sourceSet ->
            Directory sources = project.layout.projectDirectory.dir("src/${sourceSet.name}/typescript")
            if (!sources.asFile.directory) {
                return
            }
            Provider<Directory> classes = project.layout.buildDirectory.dir("classes/typescript/${sourceSet.name}")
            Provider<Directory> work = project.layout.buildDirectory.dir("typescript/${sourceSet.name}")
            // The tests import from the TypeScript sources of the application. What a later compilation needs of
            // those is kept beside the classes of the application, where the compilation of the tests finds it. The
            // tests are compiled against the jar of the application and not against its directories of classes, as
            // an application is against the jar of a library.
            FileCollection own = project.files(sourceSet.java.classesDirectory)
            FileCollection against = sourceSet.name == SourceSet.MAIN_SOURCE_SET_NAME
                ? sourceSet.compileClasspath + own
                : (sourceSet.compileClasspath - sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME).output) +
                    project.files(project.tasks.named("jar", Jar).flatMap { Jar jar -> jar.archiveFile }) + own
            TaskProvider<JavaExec> compile = project.tasks.register(sourceSet.getCompileTaskName("typeScript"), JavaExec) { JavaExec task ->
                task.description = "Compiles the TypeScript sources of the ${sourceSet.name} source set."
                task.onlyIf("a TypeScript compiler is named") { tsc.isPresent() }
                task.dependsOn(sourceSet.compileJavaTaskName)
                task.classpath = compiler + against
                task.mainClass.set("io.micronaut.typescript.tool.TypeScriptCompile")
                // the snapshot files of Vitest are kept with the sources, and are no input of the compiler
                ConfigurableFileTree tree = project.fileTree(sources)
                tree.exclude("**/__snapshots__/**")
                task.inputs.files(tree).withPropertyName("typeScriptSources").withPathSensitivity(PathSensitivity.RELATIVE)
                task.inputs.files(against).withPropertyName("typeScriptClasspath").withNormalizer(ClasspathNormalizer)
                task.inputs.property("typeScriptNodeModules", nodeModules.orElse(""))
                task.inputs.files(installed(nodeModules)).withPropertyName("typeScriptInstalledPackages").withPathSensitivity(PathSensitivity.RELATIVE)
                task.inputs.files(executable).withPropertyName("typeScriptCompiler").withPathSensitivity(PathSensitivity.NONE)
                task.inputs.property("typeScriptPackages", packages.orElse(""))
                task.outputs.dir(classes).withPropertyName("typeScriptClasses")
                task.outputs.dir(work).withPropertyName("typeScriptWork")
                task.argumentProviders.add({
                    List<String> arguments = []
                    if (nodeModules.isPresent()) {
                        arguments.addAll(["--node-modules", nodeModules.get()])
                    }
                    arguments.addAll([
                        // the sources that changed are compiled against what the output keeps of the others
                        "--incremental", "true",
                        "--tsc", tsc.get(),
                        "--sources", sources.asFile.path,
                        "--classpath", against.asPath,
                        "--output", classes.get().asFile.path,
                        "--work", work.get().asFile.path
                    ])
                    if (packages.isPresent()) {
                        arguments.addAll(["--packages", packages.get()])
                    }
                    arguments
                } as CommandLineArgumentProvider)
                tools.usedBy(task)
            }
            // among the classes of the source set, so that a test written in TypeScript is found as one written in
            // Java is
            (sourceSet.output.classesDirs as ConfigurableFileCollection).from(project.files(classes).builtBy(compile))
        }
        project.tasks.withType(Test).configureEach { Test task ->
            task.onlyIf("a TypeScript compiler is named") { tsc.isPresent() }
        }
    }

    /**
     * Puts npm packages on the class path of the tests, where the TypeScript run time finds their modules. The
     * packages are read from the {@code node_modules} directory, with the packages they need. Without the directory
     * nothing is written.
     *
     * @param names The names of the packages
     */
    void npmModules(String... names) {
        Configuration compiler = project.configurations.getByName(COMPILER_CONFIGURATION)
        Provider<String> nodeModules = tools.nodeModules
        Provider<Directory> modules = project.layout.buildDirectory.dir("npm-modules")
        List<String> packages = names.toList()
        TaskProvider<JavaExec> packaging = project.tasks.register("packageNpmModules", JavaExec) { JavaExec task ->
            task.description = "Writes the modules of the npm packages ${packages.join(', ')} where the TypeScript run time finds them."
            task.onlyIf("a node_modules directory is named") { nodeModules.isPresent() }
            task.classpath = compiler
            task.mainClass.set("io.micronaut.typescript.tool.NpmPackages")
            task.inputs.property("npmNodeModules", nodeModules.orElse(""))
            task.inputs.files(installed(nodeModules)).withPropertyName("npmInstalledPackages").withPathSensitivity(PathSensitivity.RELATIVE)
            task.inputs.property("npmPackages", packages)
            task.outputs.dir(modules)
            task.argumentProviders.add({
                [nodeModules.get(), modules.get().asFile.path] + packages
            } as CommandLineArgumentProvider)
            tools.usedBy(task)
        }
        project.dependencies.add("testRuntimeOnly", project.files(modules).builtBy(packaging))
    }
}
