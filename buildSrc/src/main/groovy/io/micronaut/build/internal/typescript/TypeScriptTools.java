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

import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.Directory;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.tasks.PathSensitivity;

/**
 * Where the TypeScript compiler and the npm packages of the tests are, for the whole build.
 *
 * <p>{@code -Pmicronaut.typescript.tsc} names the executable of the compiler, as the
 * {@code MICRONAUT_TYPESCRIPT_TSC} environment variable does, and {@code -Pmicronaut.typescript.node-modules} a
 * {@code node_modules} directory. With {@code -Pmicronaut.typescript.provision}, what is not named is what
 * {@link ProvisionTypeScriptTools} installs. Otherwise it is absent, and what needs it is skipped: a build that asks
 * for nothing downloads nothing.</p>
 */
public final class TypeScriptTools {

    /**
     * The name of the task of the root project that installs the tools.
     */
    public static final String PROVISION_TASK = "provisionTypeScriptTools";

    /**
     * The lock that pins the tools, from the root of the build.
     */
    public static final String LOCK_FILE = ".github/typescript/package-lock.json";

    private static final String TSC_PROPERTY = "micronaut.typescript.tsc";
    private static final String TSC_VARIABLE = "MICRONAUT_TYPESCRIPT_TSC";
    private static final String NODE_MODULES_PROPERTY = "micronaut.typescript.node-modules";
    private static final String PROVISION_PROPERTY = "micronaut.typescript.provision";
    private static final String REGISTRY_PROPERTY = "micronaut.typescript.registry";
    private static final String EXTENSION = "typescriptTools";

    private final Provider<String> tsc;
    private final Provider<String> nodeModules;
    private final RegularFile lockFile;
    private final boolean provisioned;
    private final boolean nodeModulesProvisioned;

    private TypeScriptTools(Project root) {
        ProviderFactory providers = root.getProviders();
        Provider<Directory> directory = root.getLayout().getBuildDirectory().dir("typescript-tools");
        Provider<Directory> provisionedNodeModules = directory.map(dir -> dir.dir("node_modules"));
        this.lockFile = root.getLayout().getProjectDirectory().file(LOCK_FILE);
        Provider<String> namedTsc = providers.gradleProperty(TSC_PROPERTY).orElse(providers.environmentVariable(TSC_VARIABLE));
        Provider<String> namedNodeModules = providers.gradleProperty(NODE_MODULES_PROPERTY);
        boolean provision = providers.gradleProperty(PROVISION_PROPERTY).map(value -> !value.equals("false")).getOrElse(false);
        this.provisioned = provision && !(namedTsc.isPresent() && namedNodeModules.isPresent());
        this.nodeModulesProvisioned = provision && !namedNodeModules.isPresent();
        if (provision) {
            this.tsc = namedTsc.orElse(provisionedNodeModules.map(dir -> dir.file(NpmPlatform.host().compilerExecutable()).getAsFile().getPath()));
            this.nodeModules = namedNodeModules.orElse(provisionedNodeModules.map(dir -> dir.getAsFile().getPath()));
        } else {
            this.tsc = namedTsc;
            this.nodeModules = namedNodeModules;
        }
        root.getTasks().register(PROVISION_TASK, ProvisionTypeScriptTools.class, task -> {
            task.setGroup("build setup");
            task.setDescription("Installs the TypeScript compiler and the npm packages that " + LOCK_FILE + " pins.");
            // the platform is looked for as the task asks for it, and not as the build is configured
            Provider<NpmPlatform> host = providers.provider(NpmPlatform::host);
            task.getOs().convention(host.map(NpmPlatform::os));
            task.getCpu().convention(host.map(NpmPlatform::cpu));
            task.getLibc().convention(host.map(NpmPlatform::libc));
            task.getLockFile().convention(lockFile);
            task.getRegistry().convention(providers.gradleProperty(REGISTRY_PROPERTY).orElse(NpmLock.REGISTRY));
            task.getOffline().convention(root.getGradle().getStartParameter().isOffline());
            task.getTarballs().convention(directory.map(dir -> dir.dir("tarballs")));
            task.getNodeModules().convention(provisionedNodeModules);
        });
    }

    /**
     * @param project A project of the build
     * @return The tools of the build. The first call registers the task that installs them in the root project.
     */
    public static TypeScriptTools of(Project project) {
        Project root = project.getRootProject();
        TypeScriptTools tools = root.getExtensions().findByType(TypeScriptTools.class);
        if (tools == null) {
            tools = new TypeScriptTools(root);
            root.getExtensions().add(TypeScriptTools.class, EXTENSION, tools);
        }
        return tools;
    }

    /**
     * @return The executable of the TypeScript compiler, absent where none is named and none is provisioned
     */
    public Provider<String> getTsc() {
        return tsc;
    }

    /**
     * @return The {@code node_modules} directory with the npm packages of the tests, absent where none is named and
     * none is provisioned
     */
    public Provider<String> getNodeModules() {
        return nodeModules;
    }

    /**
     * @return Whether one of the two is installed by the build
     */
    public boolean isProvisioned() {
        return provisioned;
    }

    /**
     * @return Whether the {@code node_modules} directory is the one the build installs from the lock, which has every
     * package the lock pins for this platform, rather than one that is named
     */
    public boolean isNodeModulesProvisioned() {
        return nodeModulesProvisioned;
    }

    /**
     * Declares that a task uses the compiler or the packages. Where the build installs them, the task runs after
     * they are installed, and again when the lock that pins them changes: their paths stay the same then.
     *
     * @param task The task
     */
    public void usedBy(Task task) {
        if (provisioned) {
            task.dependsOn(":" + PROVISION_TASK);
            task.getInputs().file(lockFile).withPropertyName("typeScriptToolsLock").withPathSensitivity(PathSensitivity.NONE);
        }
    }

}
