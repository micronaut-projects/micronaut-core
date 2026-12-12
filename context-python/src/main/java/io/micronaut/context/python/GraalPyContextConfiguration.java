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
package io.micronaut.context.python;

import io.micronaut.context.annotation.ConfigurationBuilder;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.value.PropertyResolver;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import io.micronaut.core.util.CollectionUtils;
import jakarta.inject.Inject;
import org.graalvm.polyglot.Context;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Configuration options for the GraalPy context.
 *
 * @since 5.2.0
 */
@ConfigurationProperties(GraalPyContextConfiguration.PREFIX)
public final class GraalPyContextConfiguration {
    public static final String PREFIX = "graalpy.context";
    /**
     * The property naming the directories that hold the application's Python sources on disk (see
     * {@link #getSourceRoots()}). A context built outside the application context, such as the reusable
     * context of the development runtime, reads it from the system property of the same name.
     *
     * @since 5.3.2
     */
    public static final String SOURCE_ROOTS_PROPERTY = PREFIX + ".source-roots";
    static final String LOG_LEVEL_OPTION = "log.level";
    static final String ROOT_LOG_LEVEL_PROPERTY = "logger.levels.root";
    /** Package prefixes Python code can always look up: the JDK, Jakarta and the framework itself. */
    private static final List<String> FRAMEWORK_PACKAGES = List.of("java.", "jakarta.", "io.micronaut.");
    /** Primitive type names, always visible so that primitive arrays such as {@code byte[]} are. */
    private static final Set<String> PRIMITIVE_TYPES = Set.of("boolean", "byte", "char", "short", "int", "long", "float", "double", "void");
    /** The JVM descriptor codes of the primitive array element types, as in {@code [B}. */
    private static final String PRIMITIVE_DESCRIPTORS = "ZBCSIJFD";
    private static final Logger LOG = LoggerFactory.getLogger(GraalPyContextFactory.class);
    /**
     * The builder settings the context factory sets on every context, because the Python runtime
     * depends on them: one configured under {@value #PREFIX} would be overwritten, so it is refused.
     */
    private static final List<String> FIXED_SETTINGS = List.of(
        "allow-experimental-options",
        "allow-create-process",
        "allow-environment-access",
        "allow-value-sharing",
        "allow-polyglot-access",
        "allow-host-class-lookup",
        "engine",
        "log-handler"
    );

    @ConfigurationBuilder(prefixes = "", excludes = {
        "out",
        "in",
        "err",
        "options",
        "environment",
        "exceptionHandler",
        "messageTransport",
        "sharedEngine",
        "hostClassFilter",
        "polyglotAccess",
        "hostAccess",
        "ioAccess",
        "customFileSystem",
        "customLogHandler",
        "processHandler",
        "environmentAccess",
        "hostClassLoader",
        "apply",
        // set by the context factory on every context, see FIXED_SETTINGS
        "allowExperimentalOptions",
        "allowCreateProcess",
        "allowEnvironmentAccess",
        "allowValueSharing",
        "allowPolyglotAccess",
        "allowHostClassLookup",
        "engine",
        "logHandler"
    })
    Context.Builder builder = Context.newBuilder(
        GraalPyContextCustomizers.languages(GraalPyContextCustomizers.currentClassLoader())
    );
    private Map<String, String> options = Map.of();
    private List<String> hostClassLookup = List.of();
    private List<String> sourceRoots = sourceRoots(System.getProperty(SOURCE_ROOTS_PROPERTY));
    private boolean allowHostSocketAccess;
    private String polyglotLogLevel = GraalPySlf4jLogHandler.polyglotRootLevel();

    GraalPyContextConfiguration() {
        // we use experimental features by default so don't warn about them
        builder.option("python.WarnExperimentalFeatures", "false")
            // Avoid creating records that the SLF4J backend will discard.
            .option(LOG_LEVEL_OPTION, polyglotLogLevel);
    }

    /**
     * @return The builder
     */
    public Context.Builder getBuilder() {
        return builder;
    }

    @Inject
    void rejectFixedSettings(PropertyResolver properties) {
        for (String setting : FIXED_SETTINGS) {
            String property = PREFIX + '.' + setting;
            if (properties.containsProperties(property)) {
                throw new ConfigurationException("The property [" + property + "] is not supported: Micronaut sets it on "
                    + "every GraalPy context, because the Python runtime depends on it. Narrow the classes Python can look "
                    + "up with [" + PREFIX + ".host-class-lookup], or change the context builder with a GraalPyContextCustomizer");
            }
        }
    }

    @Inject
    void configureRootLogLevel(@Property(name = ROOT_LOG_LEVEL_PROPERTY) @Nullable String rootLogLevel) {
        String configuredLevel = GraalPySlf4jLogHandler.polyglotLevel(rootLogLevel);
        if (configuredLevel != null && !options.containsKey(LOG_LEVEL_OPTION)) {
            builder.option(LOG_LEVEL_OPTION, configuredLevel);
            polyglotLogLevel = configuredLevel;
        }
    }

    String polyglotLogLevel() {
        return options.getOrDefault(LOG_LEVEL_OPTION, polyglotLogLevel);
    }

    /**
     * The configured options.
     * @return The options
     */
    public Map<String, String> getOptions() {
        return options;
    }

    /**
     * Sets the engine options.
     *
     * @param options The options.
     */
    void setOptions(@MapFormat(keyFormat = StringConvention.RAW, transformation = MapFormat.MapTransformation.FLAT) @Nullable Map<String, String> options) {
        if (options != null) {
            if (CollectionUtils.isNotEmpty(options)) {
                LOG.debug("Using GraalPy context options {}", options);
                builder.options(options);
                this.options = options;
            }
        }
    }

    /**
     * The package prefixes Python code may look up through {@code java.type} and {@code import}.
     * <p>
     * Empty, the default, means no restriction: every class the application class loader can load is
     * visible, whatever its package. The list is an opt-in way to narrow the libraries Python code can
     * look up; it is not a sandbox, since the JDK packages stay visible and the context lets Python
     * start processes and read the environment. An application that sets it must list its own
     * packages (the generated Python code looks up the application's Java classes by name) and every
     * library package its Python code touches.
     *
     * @return The allowed package prefixes, empty for no restriction
     */
    public List<String> getHostClassLookup() {
        return hostClassLookup;
    }

    /**
     * Restrict the host classes Python code may look up to the given package prefixes. The JDK,
     * Jakarta and the framework's own packages stay visible because generated Python code depends on
     * them. Not setting the property, or setting it empty, keeps every class visible.
     *
     * @param hostClassLookup The allowed package prefixes, for example {@code com.example}
     */
    void setHostClassLookup(@Nullable List<String> hostClassLookup) {
        this.hostClassLookup = hostClassLookup == null ? List.of() : List.copyOf(hostClassLookup);
    }

    /**
     * The directories that hold the application's Python sources on disk, such as {@code src/main/python}
     * and {@code src/test/python} of the project being developed or tested.
     * <p>
     * The compiler copies the sources into the virtual file system the application imports them from, so
     * by default their code is named after a virtual path ({@code /graalpy_vfs/src/...}) in tracebacks, in
     * the stack frames of Python exceptions and in the sources a debugger sees. A module whose source
     * file lies at the same relative path under one of these directories, with the same content, is
     * named after that file instead: editors can open its frames, and a breakpoint set on the file binds
     * to its code. A module without such a file, or whose file was edited since it was compiled, keeps
     * the virtual path, and its {@code __file__} remains the virtual path in either case.
     * <p>
     * Empty, the default, names every module after its virtual path. Development tools set it, as the
     * system property {@value #SOURCE_ROOTS_PROPERTY} when they also build contexts outside the
     * application context.
     *
     * @return The source directories, empty for none
     * @since 5.3.2
     */
    public List<String> getSourceRoots() {
        return sourceRoots;
    }

    /**
     * Sets the directories that hold the application's Python sources on disk.
     *
     * @param sourceRoots The source directories
     * @see #getSourceRoots()
     * @since 5.3.2
     */
    void setSourceRoots(@Nullable List<String> sourceRoots) {
        this.sourceRoots = sourceRoots == null ? List.of() : sourceRoots.stream()
            .map(String::trim)
            .filter(root -> !root.isEmpty())
            .toList();
    }

    /**
     * The source directories of a comma-separated list, the form of the system property.
     *
     * @param value The list, or null
     * @return The source directories
     */
    static List<String> sourceRoots(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(root -> !root.isEmpty())
            .toList();
    }

    /**
     * Whether Python code may open sockets, resolve host names and wait on sockets with {@code select}.
     * <p>
     * Off by default: Python's own socket APIs are available only to an application that opts in. It does not
     * restrict Java classes that Python code calls, which may still open connections. HTTP clients and database
     * drivers written in Python, such as httpx, redis-py or pg8000, need it,
     * and so do {@code subprocess.run} with captured output and the selector of {@code asyncio}. Turned off,
     * {@code socket.getaddrinfo}, {@code socket.socket} and {@code select} fail with
     * {@code UnsupportedOperation: ... was excluded}.
     * It applies to every context the application builds, the pooled ones included.
     *
     * @return Whether Python has host socket access
     * @since 5.3.2
     */
    public boolean isAllowHostSocketAccess() {
        return allowHostSocketAccess;
    }

    /**
     * @param allowHostSocketAccess Whether Python code may open sockets, resolve host names and select
     * @since 5.3.2
     */
    public void setAllowHostSocketAccess(boolean allowHostSocketAccess) {
        this.allowHostSocketAccess = allowHostSocketAccess;
    }

    /**
     * The host class filter for {@link Context.Builder#allowHostClassLookup(Predicate)}.
     * <p>
     * With {@link #getHostClassLookup()} set, a name is visible when it is in the JDK, Jakarta or
     * framework packages, or when an entry names its package (or a parent package) or the class
     * itself (or its enclosing class). Primitive types are always visible, and an array is visible
     * when its element type is: Truffle checks {@code byte[][]} and then each component,
     * {@code byte[]} and {@code byte}, and the JVM descriptor form ({@code [B},
     * {@code [Lcom.example.Foo;}) matches the same way.
     *
     * @return The filter
     */
    Predicate<String> hostClassFilter() {
        if (hostClassLookup.isEmpty()) {
            // the default: no restriction, user packages included
            return className -> true;
        }
        // an entry names a package (its classes and subpackages) or one class (and its nested classes)
        List<String> names = hostClassLookup.stream()
            .map(name -> name.endsWith(".") ? name.substring(0, name.length() - 1) : name)
            .toList();
        Predicate<String> classFilter = className -> FRAMEWORK_PACKAGES.stream().anyMatch(className::startsWith)
            || names.stream().anyMatch(name -> className.equals(name) || className.startsWith(name + '.') || className.startsWith(name + '$'));
        return className -> isVisible(className, classFilter);
    }

    /**
     * Whether a host class name is visible, matching an array by its element type.
     *
     * @param className The class name Truffle looks up, for example {@code byte[]} or {@code [B}
     * @param classFilter The filter for a non-array, non-primitive class name
     * @return Whether the class is visible
     */
    private static boolean isVisible(String className, Predicate<String> classFilter) {
        String name = className;
        while (name.endsWith("[]")) {
            name = name.substring(0, name.length() - 2);
        }
        if (name.startsWith("[")) {
            // a JVM descriptor: [B, [[I, [Lcom.example.Foo;
            String element = name.substring(name.lastIndexOf('[') + 1);
            if (element.length() == 1) {
                return PRIMITIVE_DESCRIPTORS.indexOf(element.charAt(0)) >= 0;
            }
            if (element.length() < 3 || element.charAt(0) != 'L' || !element.endsWith(";")) {
                return false;
            }
            name = element.substring(1, element.length() - 1);
        }
        return PRIMITIVE_TYPES.contains(name) || classFilter.test(name);
    }

    /**
     * Sets the engine environment.
     *
     * @param env The env.
     */
    void setEnvironment(@MapFormat(keyFormat = StringConvention.RAW, transformation = MapFormat.MapTransformation.FLAT) @Nullable Map<String, String> env) {
        if (env != null) {
            if (CollectionUtils.isNotEmpty(env)) {
                LOG.debug("Using GraalPy context env {}", env);
                builder.environment(env);
            }
        }
    }
}
