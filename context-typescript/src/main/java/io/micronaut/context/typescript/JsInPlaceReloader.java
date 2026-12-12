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
package io.micronaut.context.typescript;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.reload.InPlaceResourceReloader;
import io.micronaut.core.annotation.Internal;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Applies an edit of what the methods of TypeScript classes do to the running application, where a development
 * launcher found the modules changed and no class.
 *
 * <p>The launcher has made the new modules readable through the class loader of the application. For each module
 * that a context has evaluated, {@link JsModulePatch} works out a script from the JavaScript the contexts were given
 * and the JavaScript there is now. Every context of the application, the event loops and the worker contexts, runs
 * the scripts on its own thread, between two tasks, in the scope of each module. The module keeps its classes, its
 * functions and what it holds, so the Java objects of the beans, the routes and every other module go on with what
 * they refer to, and nothing restarts. A context that evaluates a module later reads it as it is now.</p>
 *
 * <p>Refused, so that the application restarts: any other resource, among them the list of what the modules import
 * from Java, which an edit changes that uses a Java type the module did not use; a change that adds or removes a
 * file; and what {@link JsModulePatch} refuses. A failure in one context fails the reload, and the restart that
 * follows discards what the other contexts applied.</p>
 *
 * <p>What holds a method or a function itself and not the object or the name it is read from, as a callback that
 * was registered or a bound method that was kept, goes on calling the old one.</p>
 */
@Internal
@Singleton
@DevelopmentActive
final class JsInPlaceReloader implements InPlaceResourceReloader {

    private static final Logger LOG = LoggerFactory.getLogger(JsInPlaceReloader.class);
    private static final String MODULES = "META-INF/micronaut/typescript/modules";
    private static final String MODEL = "META-INF/micronaut/typescript/model.json";
    private static final String LINES = ".js.lines";
    // what the build tells a native image of the modules, which changes with the names a module reads
    private static final Pattern NATIVE_IMAGE = Pattern.compile("META-INF/native-image/(?:io\\.micronaut\\.typescript/[^/]+|.+-typescript)/reachability-metadata\\.json");
    private static final Duration CONTEXT_TIMEOUT = Duration.ofSeconds(30);
    private static final int MAX_PASSES = 3;

    private final BeanProvider<JsRuntime> runtime;

    JsInPlaceReloader(BeanProvider<JsRuntime> runtime) {
        this.runtime = runtime;
    }

    @Override
    public boolean canReload(Set<String> changedResources, Set<String> removedResources) {
        if (!removedResources.isEmpty() || changedResources.isEmpty() || !runtime.isPresent()) {
            return false;
        }
        boolean module = false;
        for (String resource : changedResources) {
            if (JsMain.MODULE.equals(modulePath(resource))) {
                // main.ts ran before the application did, and is how it was started: no context has the module to
                // patch, and what changed takes effect when the application is started again
                return false;
            }
            if (modulePath(resource) != null || linesOf(resource) != null) {
                // a module, or the lines of one that is what it was: an edit of the blank lines of its source
                module = true;
            } else if (!isBesideModules(resource)) {
                return false;
            }
        }
        return module;
    }

    @Override
    public Result reload(Set<String> changedResources) throws Exception {
        JsRuntime application = runtime.get();
        JsModuleFileSystem modules = application.moduleFileSystem();
        if (!modules.isPatchable()) {
            throw new IllegalStateException("The modules of the application do not hand over their scope: it was not started in development mode");
        }
        Map<String, String> sources = new LinkedHashMap<>();
        Map<String, String> scripts = new LinkedHashMap<>();
        for (String resource : changedResources) {
            String path = modulePath(resource);
            if (path == null) {
                if (!isBesideModules(resource)) {
                    throw new IllegalArgumentException("Not a resource the TypeScript run time patches in place: " + resource);
                }
                String lines = linesOf(resource);
                if (lines != null) {
                    // read again when an error next names a line of the module, whether the module changed or not
                    modules.forgetSourceLines(lines);
                }
                continue;
            }
            String now = modules.current(path);
            if (now == null) {
                throw new IllegalStateException("The module " + path + " is not on the class path");
            }
            String was = modules.loaded(path);
            if (was == null || was.equals(now)) {
                // no context has evaluated it: the one that does reads it as it is now
                continue;
            }
            String script = JsModulePatch.script(path, was, now);
            sources.put(path, now);
            if (script != null) {
                scripts.put(path, script);
            }
        }
        // a context that evaluates a module from here on is given it as it is now, and patching it again changes nothing
        sources.forEach(modules::replace);
        long deadline = System.nanoTime() + CONTEXT_TIMEOUT.toNanos();
        Set<JsEventLoop> done = new HashSet<>();
        for (int pass = 0; pass < MAX_PASSES && !scripts.isEmpty(); pass++) {
            Map<JsEventLoop, CompletableFuture<@Nullable Void>> patches = new LinkedHashMap<>();
            for (JsEventLoop context : application.group().contexts()) {
                if (done.add(context)) {
                    // on its thread, between two tasks: nothing the context runs sees a module half patched
                    patches.put(context, context.<@Nullable Void>submit(() -> {
                        scripts.forEach(context::patchModule);
                        return null;
                    }));
                }
            }
            if (patches.isEmpty()) {
                break;
            }
            for (CompletableFuture<@Nullable Void> patch : patches.values()) {
                try {
                    patch.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    throw new IllegalStateException("A context refused the patch: " + cause.getMessage(), cause);
                } catch (TimeoutException e) {
                    throw new IllegalStateException("A context did not patch its modules within " + CONTEXT_TIMEOUT, e);
                }
            }
        }
        LOG.debug("Patched the TypeScript module(s) {} in {} context(s)", sources.keySet(), done.size());
        return new Result(sources.size(), "TypeScript module(s)");
    }

    /**
     * @param resource The name of a resource
     * @return The absolute path of the module it is, or null where it is no module the build emitted
     */
    static @Nullable String modulePath(String resource) {
        if (!resource.startsWith(MODULES + "/") || !resource.endsWith(".js")) {
            return null;
        }
        return resource.substring(MODULES.length());
    }

    /**
     * @param resource The name of a resource
     * @return The absolute path of the module it has the lines of the source of, or null where it is no such table
     */
    static @Nullable String linesOf(String resource) {
        if (!resource.startsWith(MODULES + "/") || !resource.endsWith(LINES)) {
            return null;
        }
        return resource.substring(MODULES.length(), resource.length() - ".lines".length());
    }

    // What changes with a module and is nothing to a running application: which line of the source each line of the
    // module was emitted for, which is read again, the model the build keeps, and what a native image is told
    private static boolean isBesideModules(String resource) {
        return linesOf(resource) != null || resource.equals(MODEL) || NATIVE_IMAGE.matcher(resource).matches();
    }
}
