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
package io.micronaut.build.internal.typescript;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Bundles a script and the npm packages it imports into one module with esbuild, the native executable of the
 * {@code @esbuild/<os>-<cpu>} package of a {@code node_modules} directory. No Node.js runs: esbuild resolves the
 * imports in the {@code node_modules} directory the task names.
 *
 * <p>Where that directory has no esbuild for this platform the task is skipped, unless it is {@link #getRequired()
 * required}, as it is where the build installs the packages of the lock, which pins esbuild for every platform of the
 * TypeScript workflow.</p>
 */
public abstract class BundleWithEsbuild extends DefaultTask {

    /**
     * @return The script whose imports are bundled
     */
    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getEntryPoint();

    /**
     * @return The scripts it imports, and the ones injected, which are inputs of the bundle
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSources();

    /**
     * @return Scripts whose exports take the place of the globals of the same names in the bundled code
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getInjected();

    /**
     * @return Options of esbuild beyond the entry point, {@code --bundle} and the output file
     */
    @Input
    public abstract ListProperty<String> getOptions();

    /**
     * @return The {@code node_modules} directory. The packages in it are pinned by the lock, which is an input of the
     * task where the build installs them.
     */
    @Internal
    public abstract Property<String> getNodeModules();

    /**
     * @return The executable of esbuild, relative to the {@code node_modules} directory
     */
    @Input
    public abstract Property<String> getExecutable();

    /**
     * @return Whether a missing esbuild fails the task, rather than skipping it
     */
    @Input
    public abstract Property<Boolean> getRequired();

    /**
     * @return The bundle
     */
    @OutputFile
    public abstract RegularFileProperty getBundle();

    @Inject
    protected abstract ExecOperations getExec();

    @TaskAction
    void bundle() {
        File nodeModules = new File(getNodeModules().get());
        File esbuild = new File(nodeModules, getExecutable().get());
        if (!esbuild.isFile()) {
            if (getRequired().get()) {
                throw new GradleException("There is no esbuild for this platform at " + esbuild + ": the lock "
                    + TypeScriptTools.LOCK_FILE + " is to pin the " + NpmLock.ESBUILD_PREFIX + "<os>-<cpu> package of each platform the "
                    + "TypeScript tests run on");
            }
            getLogger().lifecycle("Skipping {}: {} has no esbuild for this platform", getPath(), nodeModules);
            return;
        }
        List<String> arguments = new ArrayList<>();
        arguments.add(getEntryPoint().get().getAsFile().getAbsolutePath());
        arguments.add("--bundle");
        arguments.addAll(getOptions().get());
        for (File script : getInjected()) {
            arguments.add("--inject:" + script.getAbsolutePath());
        }
        arguments.add("--outfile=" + getBundle().get().getAsFile().getAbsolutePath());
        arguments.add("--log-level=warning");
        getExec().exec(spec -> {
            spec.setExecutable(esbuild.getAbsolutePath());
            spec.setArgs(arguments);
            // as Node.js resolves a bare import where no node_modules directory is above the script
            spec.environment("NODE_PATH", nodeModules.getAbsolutePath());
        });
    }
}
