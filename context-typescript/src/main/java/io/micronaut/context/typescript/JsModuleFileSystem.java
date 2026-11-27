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

import io.micronaut.core.annotation.Experimental;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.io.FileSystem;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessMode;
import java.nio.file.DirectoryStream;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The only file system a JavaScript context sees: the modules the TypeScript compiler emitted, a module for
 * every {@code java:} specifier an application imports, and the few modules of Node.js that are written for the run
 * time, see {@link JsNodeModules}.
 *
 * <p>The compiler leaves an import such as {@code import { Singleton } from "java:jakarta.inject"} in the emitted
 * JavaScript. At run time that specifier resolves to a module generated here. An annotation is exported as a
 * decorator that does nothing, because the build already read it from the source, and that can be applied as it is
 * or called with its members; any other Java type is exported as the host class. The module {@code micronaut}
 * exports {@code annotation}, with which an application declares annotations of its own; those do nothing either.</p>
 */
@Experimental
public final class JsModuleFileSystem implements FileSystem {

    /**
     * The member of an annotation, which is a function to JavaScript, that gives its Java type.
     */
    static final String JAVA_TYPE_MEMBER = "__micronautJavaType";

    /**
     * The function a module that can be patched calls with its path and with what evaluates in its scope.
     */
    static final String MODULE_FUNCTION = "__micronautModule";
    // where the modules of the npm packages are
    private static final String NPM_ROOT = "/node_modules/";

    private static final String JAVA_SCHEME = "java:";
    // what the build writes: the emitted modules by their path, and a line for every name imported from Java
    private static final String MODULES = "META-INF/micronaut/typescript/modules";
    private static final String JAVA_IMPORTS = "META-INF/micronaut/typescript/java.imports";
    // and a line for every name a package is imported by, with the path of the module that answers it
    private static final String PACKAGE_IMPORTS = "META-INF/micronaut/typescript/package.imports";
    // a frame of the stack of an error, as V8 and GraalJS write it: at name (path:line:column), or at path:line:column
    private static final Pattern STACK_FRAME = Pattern.compile("^\\s*at (?:(.*?) \\()?([^()\\s]+):(\\d+):(\\d+)\\)?\\s*$");
    // the line a module ends with for an annotation or an interface it declares, which names the Java type of it
    private static final Pattern NAMED_JAVA_TYPE = Pattern.compile(
        "^typeof " + JAVA_TYPE_MEMBER + " === \"function\" && " + JAVA_TYPE_MEMBER + "\\([\\w$]+, \"([\\w.$]+)\"\\);$", Pattern.MULTILINE);
    // where the modules of the packages of npm are
    private static final String PACKAGES = "/node_modules/";
    private static final Path JAVA_ROOT = JsModulePath.of("/micronaut-java");
    private static final String JAVA_MODULE_SUFFIX = ".mjs";
    private static final String MODULE_MIME_TYPE = "application/javascript+module";
    // The module the build has a module of the application import its console from, by the name of its logger
    private static final String CONSOLE_SCHEME = "micronaut-console:";
    private static final Path CONSOLE_ROOT = JsModulePath.of("/micronaut-console");
    // Where a module is found as it is, while a test has another stand in its place
    private static final Path ACTUAL_ROOT = JsModulePath.of("/micronaut-actual");
    // an import of a relative path, as a compiler emits it: after from, and after import with or without a parenthesis
    private static final Pattern RELATIVE_IMPORT = Pattern.compile("(\\bfrom\\s*|\\bimport\\s*\\(?\\s*)([\"'])(\\.\\.?/[^\"'\\n]*)\\2");
    // The module an application imports `annotation` from, to declare annotations of its own
    private static final String HELPER_MODULE = "micronaut";
    private static final Path HELPER_MODULE_PATH = JAVA_ROOT.resolve("micronaut-helpers" + JAVA_MODULE_SUFFIX);
    // A declared annotation does nothing when it runs, as an annotation of the Java API: the build read both from the
    // source. Applied, it receives a class, or a target and a key; called, it receives its members or nothing.
    private static final String HELPER_MODULE_SOURCE = """
        const decorator = () => undefined;
        const declared = (...args) => args.length >= 2 || typeof args[0] === "function" ? undefined : decorator;
        // each declared annotation is a function of its own, which the module that declares it names by its Java type
        export const annotation = () => (...args) => declared(...args);
        export const annotated = () => undefined;
        // a Java interface the build wrote, which its module names; nothing calls it
        export const javaInterface = () => () => {
            throw new TypeError("A Java interface that TypeScript declares is a class to Java, and no function");
        };
        export const provided = () => {
            throw new Error("This method is provided by the framework, which has not implemented it: its class is not a bean the framework completes");
        };
        // A parameter that a schema checks. The decorator of a parameter is handed neither the method nor a way to
        // replace it, so the methods of a class are replaced once its module has been evaluated, in the first
        // microtask after it, and before that where Java creates an object of a class: see JsBean.
        const checks = new Map();
        const applyChecks = () => {
            const pending = Array.from(checks);
            checks.clear();
            for (const [prototype, methods] of pending) {
                for (const [method, checked] of methods) {
                    check(prototype, method, checked);
                }
            }
        };
        const AsyncFunction = (async () => {}).constructor;
        // the names of the parameters of a method, read from its source: what a failure names the value by
        const parameterNames = (method) => {
            const names = [];
            try {
                const source = Function.prototype.toString.call(method);
                let depth = 0, quote = "", start = -1, top = true;
                for (let i = source.indexOf("("); i >= 0 && i < source.length; i++) {
                    const c = source[i];
                    if (quote) {
                        if (c === "\\\\") i++; else if (c === quote) quote = "";
                    } else if (c === '"' || c === "'" || c === "`") {
                        quote = c;
                    } else if (c === "(" || c === "[" || c === "{") {
                        if (depth++ === 0) { start = i + 1; top = true; }
                    } else if (c === ")" || c === "]" || c === "}") {
                        if (--depth === 0) { if (top) names.push(source.slice(start, i)); break; }
                    } else if (c === "," && depth === 1) {
                        names.push(source.slice(start, i)); start = i + 1;
                    }
                }
            } catch (ignored) {
                // a failure then names the value by its place
            }
            return names.map((text) => /^\\s*(?:\\.\\.\\.)?\\s*([A-Za-z_$][\\w$]*)/.exec(text)?.[1]);
        };
        // where in the value an issue is: lines[0].sku
        const place = (parameter, issue) => {
            let text = parameter;
            for (const part of issue.path ?? []) {
                const key = typeof part === "object" && part !== null ? part.key : part;
                text += typeof key === "number" ? `[${key}]` : text === "" ? String(key) : `.${String(key)}`;
            }
            return text;
        };
        const settle = (owner, name, parameter, result, args, index) => {
            if (result.issues) {
                const issues = Array.from(result.issues);
                globalThis.__micronautCheckFailed(`${owner}.${name}`, issues.map((issue) => place(parameter, issue)), issues.map((issue) => String(issue.message)));
            }
            args[index] = result.value;
        };
        const check = (prototype, name, checked) => {
            const original = prototype[name];
            if (typeof original !== "function") {
                return;
            }
            const names = parameterNames(original);
            const owner = prototype.constructor?.name ?? "";
            const waits = original instanceof AsyncFunction;
            const replaced = function (...args) {
                let pending;
                for (const [index, standard] of checked) {
                    const parameter = names[index] ?? `argument ${index + 1}`;
                    const result = standard.validate(args[index]);
                    if (result !== null && typeof result === "object" && typeof result.then === "function") {
                        if (!waits) {
                            throw new TypeError(`The schema that checks the parameter ${parameter} of ${owner}.${name} answers with a promise: declare the method async`);
                        }
                        (pending ??= []).push(Promise.resolve(result).then((settled) => settle(owner, name, parameter, settled, args, index)));
                    } else {
                        settle(owner, name, parameter, result, args, index);
                    }
                }
                return pending ? Promise.all(pending).then(() => original.apply(this, args)) : original.apply(this, args);
            };
            Object.defineProperty(replaced, "name", { value: name });
            Object.defineProperty(prototype, name, { ...Object.getOwnPropertyDescriptor(prototype, name), value: replaced });
        };
        // A logger with a name, whose lines have fields. Without a logging system the lines go to the console.
        const LEVELS = ["error", "warn", "info", "debug", "trace"];
        export class Logger {
            #logger;
            #fields;
            constructor(name, fields) {
                if (typeof name !== "string" || name === "") {
                    throw new TypeError('A logger is created with its name, such as new Logger("shop.orders")');
                }
                this.name = name;
                this.#fields = fields == null ? null : Object.freeze({ ...fields });
                this.#logger = globalThis.__micronautLog?.logger(name);
            }
            get fields() {
                return this.#fields ?? Object.freeze({});
            }
            with(fields) {
                return new Logger(this.name, { ...this.#fields, ...fields });
            }
            isEnabled(level) {
                const index = LEVELS.indexOf(level);
                if (index < 0) {
                    throw new TypeError("A level is one of " + LEVELS.join(", ") + ", and not " + String(level));
                }
                return this.#logger === undefined || globalThis.__micronautLog.enabled(index, this.#logger);
            }
            #line(level, message, fields, error) {
                const log = globalThis.__micronautLog;
                if (this.#logger !== undefined && !log.enabled(level, this.#logger)) {
                    return;
                }
                if (fields instanceof Error) {
                    error = fields;
                    fields = undefined;
                }
                const text = String(typeof message === "function" ? message() : message);
                const all = this.#fields === null ? fields : fields == null ? this.#fields : { ...this.#fields, ...fields };
                if (this.#logger !== undefined) {
                    log.line(level, this.#logger, text, all ?? null, error ?? null);
                } else {
                    const rest = [];
                    if (all != null) {
                        rest.push(all);
                    }
                    if (error != null) {
                        rest.push(error);
                    }
                    console[LEVELS[level]](this.name + ": " + text, ...rest);
                }
            }
            error(message, fields, error) {
                this.#line(0, message, fields, error);
            }
            warn(message, fields, error) {
                this.#line(1, message, fields, error);
            }
            info(message, fields, error) {
                this.#line(2, message, fields, error);
            }
            debug(message, fields, error) {
                this.#line(3, message, fields, error);
            }
            trace(message, fields, error) {
                this.#line(4, message, fields, error);
            }
        }
        export const Checked = (schema) => {
            const standard = schema?.["~standard"];
            if (typeof standard?.validate !== "function") {
                throw new TypeError('Checked takes a Standard Schema: an object whose property "~standard" has a validate function, as a schema of Zod, Valibot or ArkType is');
            }
            return (target, name, index) => {
                if (typeof name !== "string" || typeof index !== "number" || typeof target === "function") {
                    throw new TypeError("Checked is written on a parameter of a method of a class that is not static");
                }
                if (checks.size === 0) {
                    if (globalThis.__micronautChecks === undefined) {
                        Object.defineProperty(globalThis, "__micronautChecks", { value: applyChecks });
                    }
                    Promise.resolve().then(applyChecks);
                }
                let methods = checks.get(target);
                if (methods === undefined) {
                    checks.set(target, methods = new Map());
                }
                let checked = methods.get(name);
                if (checked === undefined) {
                    methods.set(name, checked = []);
                }
                checked.push([index, standard]);
            };
        };
        """;

    private final Map<String, byte[]> modules = new ConcurrentHashMap<>();
    private final Map<String, JavaModule> javaModules = new ConcurrentHashMap<>();
    private final Map<String, Source> imports = new ConcurrentHashMap<>();
    private final Map<String, Optional<JsSourceLines>> sourceLines = new ConcurrentHashMap<>();
    // what stands in the place of a module, for the thread that put it there: the event loop a test runs on
    private final Map<String, Map<Thread, byte[]>> standIns = new ConcurrentHashMap<>();
    // the path of the module behind each name a package is imported by, such as "chai" or "@vitest/utils/error"
    private final Map<String, String> packageImports = new ConcurrentHashMap<>();
    // where a module that was not added is looked for
    private final @Nullable ClassLoader classLoader;
    // whether a module hands the context what evaluates in its scope, so that it can be patched while it runs
    private volatile boolean patchable;
    // how many times each module was given other JavaScript, which is the time the file system says it was written
    private final Map<String, Long> replaced = new ConcurrentHashMap<>();
    // what the contexts that read these modules may reach of Java and of the environment
    private volatile JsAccess access = JsAccess.ALL;
    // the Java types that the modules of the application name for what they declare, and the modules, as they were
    // read, whose lines were looked at for them
    private final Set<String> named = ConcurrentHashMap.newKeySet();
    private final Map<String, byte[]> namesRead = new ConcurrentHashMap<>();

    /**
     * Creates a file system with the modules that are added to it.
     */
    public JsModuleFileSystem() {
        this.classLoader = null;
    }

    private JsModuleFileSystem(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /**
     * Has every module of the application end with a call of {@value #MODULE_FUNCTION}, which hands the context
     * what evaluates a script in the scope of the module. A development mode patches a module that is running
     * through it, see {@link JsModulePatch}. The call is no part of what the build wrote, and the modules are not
     * given it otherwise. The modules of npm packages are never given it.
     *
     * @return This file system
     */
    JsModuleFileSystem patchable() {
        patchable = true;
        return this;
    }

    /**
     * @return Whether the modules can be patched while they run
     */
    boolean isPatchable() {
        return patchable;
    }

    // Whether a module is one the build emitted for a source of the application, which an edit may patch: not the
    // module of an npm package, which no edit of a source changes
    private static boolean isApplicationModule(String key) {
        return key.endsWith(".js") && !key.startsWith(NPM_ROOT);
    }

    /**
     * Forgets the lines of the source of a module, which are read again from the class path.
     *
     * @param path The absolute path of the module
     */
    void forgetSourceLines(String path) {
        sourceLines.remove(key(path));
    }

    /**
     * @param path The absolute path of a module
     * @return The JavaScript the contexts were given for it, as the build wrote it, or null where no context asked
     *     for it yet
     */
    @Nullable String loaded(String path) {
        byte[] content = modules.get(key(path));
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /**
     * @param path The absolute path of a module
     * @return The JavaScript the class path has for it now, or null where it has none
     */
    @Nullable String current(String path) {
        byte[] content = classLoader == null ? null : load(classLoader, key(path));
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /**
     * Has the contexts that ask for a module from now on be given other JavaScript for it, and forgets the lines
     * of its source, which are read again from the class path.
     *
     * @param path The absolute path of the module
     * @param source The JavaScript
     */
    void replace(String path, String source) {
        String key = key(path);
        modules.put(key, source.getBytes(StandardCharsets.UTF_8));
        sourceLines.remove(key);
        // the engine keeps what it read of a file for the contexts to come, for as long as the file is not written again
        replaced.merge(key, 1L, Long::sum);
    }

    /**
     * @return What the contexts that read these modules may look up of Java and read of the environment
     */
    JsAccess access() {
        return access;
    }

    /**
     * Sets what the contexts may reach that are created from now on. It is kept here because every context of an
     * application is created with its modules.
     *
     * @param access What a context may look up of Java and read of the environment
     */
    void access(JsAccess access) {
        this.access = access;
    }

    /**
     * @param className The name of a Java class, with a {@code $} before the name of a nested one
     * @return Whether a module of a {@code java:} specifier exports the type, which the build listed for the modules
     *     of the application, or a module of the application names it as the Java type of what it declares
     */
    boolean declares(String className) {
        int simpleName = className.lastIndexOf('.');
        JavaModule module = simpleName < 0 ? null : javaModules.get(className.substring(0, simpleName));
        return module != null && module.declares(className.substring(simpleName + 1)) || names(className);
    }

    // Whether a module that was read names the class as the Java type of an annotation or an interface that
    // TypeScript declares. The build writes such a line at the end of the module, and the run time looks the class
    // up when the annotation is handed to Java as a class. A package of npm is not asked: it would name any class.
    private boolean names(String className) {
        modules.forEach((path, content) -> {
            if (!path.contains(PACKAGES) && namesRead.put(path, content) != content) {
                Matcher line = NAMED_JAVA_TYPE.matcher(new String(content, StandardCharsets.UTF_8));
                while (line.find()) {
                    named.add(line.group(1));
                }
            }
        });
        return named.contains(className);
    }

    /**
     * @return The class loader of the application, where the file system reads its class path, or null
     */
    @Nullable ClassLoader classLoader() {
        return classLoader;
    }

    /**
     * Creates a file system of what the build wrote to the class path: the modules the compiler emitted, which are
     * read when they are first imported, and the names they import from Java, which are read now.
     *
     * @param classLoader Finds the resources
     * @return The file system
     */
    public static JsModuleFileSystem ofClassPath(ClassLoader classLoader) {
        JsModuleFileSystem fileSystem = new JsModuleFileSystem(classLoader);
        try {
            Enumeration<URL> manifests = classLoader.getResources(JAVA_IMPORTS);
            while (manifests.hasMoreElements()) {
                for (String line : new String(read(manifests.nextElement()), StandardCharsets.UTF_8).split("\n")) {
                    String[] imported = line.strip().split(" ");
                    if (imported.length != 3) {
                        continue;
                    }
                    JavaModule module = fileSystem.javaModule(imported[1]);
                    int nested = imported[2].indexOf('.');
                    if (nested > 0) {
                        // a type an annotation declares, as Mapper.Mapping: a member of what the annotation is exported as
                        module.nested(imported[2].substring(0, nested), imported[2].substring(nested + 1), imported[0]);
                        continue;
                    }
                    switch (imported[0]) {
                        case "annotation" -> module.annotation(imported[2]);
                        case "factory" -> module.annotationFactory(imported[2]);
                        default -> module.type(imported[2]);
                    }
                }
            }
            Enumeration<URL> packages = classLoader.getResources(PACKAGE_IMPORTS);
            while (packages.hasMoreElements()) {
                for (String line : new String(read(packages.nextElement()), StandardCharsets.UTF_8).split("\n")) {
                    String[] imported = line.strip().split(" ");
                    if (imported.length == 2) {
                        fileSystem.packageImport(imported[0], imported[1]);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read what the TypeScript of the application imports from Java", e);
        }
        return fileSystem;
    }

    /**
     * Names the module that answers an import by the name of a package. The build decides which file of a package
     * a name stands for; nothing is resolved here.
     *
     * @param name What is imported, such as {@code chai} or {@code @vitest/utils/error}
     * @param path The absolute path of the module
     * @return This file system
     */
    public JsModuleFileSystem packageImport(String name, String path) {
        packageImports.put(name, path);
        return this;
    }

    /**
     * Reads the stack of a JavaScript error, as its {@code stack} property holds it, into frames that name the
     * TypeScript source and line of each module the build has a line table for. It serves whoever is handed an
     * error as data and not as an exception, as a test runner written in JavaScript hands over the failure of a test.
     *
     * @param stack The text of the stack
     * @return The frames, outermost last
     */
    public StackTraceElement[] stackTrace(String stack) {
        List<StackTraceElement> frames = new ArrayList<>();
        for (String line : stack.split("\n")) {
            Matcher frame = STACK_FRAME.matcher(line);
            if (!frame.matches()) {
                continue;
            }
            String function = frame.group(1) == null ? "<anonymous>" : frame.group(1);
            String module = frame.group(2);
            int moduleLine = Integer.parseInt(frame.group(3));
            JsSourceLines lines = module.startsWith("/") ? sourceLines(module) : null;
            int sourceLine = lines == null ? 0 : lines.line(moduleLine, Integer.parseInt(frame.group(4)));
            frames.add(lines != null && sourceLine > 0
                ? new StackTraceElement("<js>", function, lines.source(), sourceLine)
                : new StackTraceElement("<js>", function, module, moduleLine));
        }
        return frames.toArray(StackTraceElement[]::new);
    }

    /**
     * Adds a module the compiler emitted.
     *
     * @param path The absolute path the module is imported by, for example {@code /app/books.js}
     * @param source The JavaScript
     * @return This file system
     */
    public JsModuleFileSystem module(String path, String source) {
        modules.put(key(path), source.getBytes(StandardCharsets.UTF_8));
        return this;
    }

    /**
     * Describes what the module of a {@code java:} specifier exports.
     *
     * @param name The name after the scheme, a Java package such as {@code jakarta.inject}
     * @return The module, to add exports to
     */
    public JavaModule javaModule(String name) {
        return javaModules.computeIfAbsent(name, JavaModule::new);
    }

    /**
     * Adds the table that says which line of the TypeScript source each line of a module was emitted for.
     *
     * @param path The absolute path of the module
     * @param table The table the build wrote for it
     * @return This file system
     */
    public JsModuleFileSystem sourceLines(String path, String table) {
        sourceLines.put(key(path), Optional.of(JsSourceLines.parse(table)));
        return this;
    }

    /**
     * Finds the module an import names.
     *
     * @param importer The absolute path of the module that imports
     * @param specifier What it imports from: a relative path, an absolute one, or the name of a package
     * @return The absolute path of the module, as the loader of the modules finds it
     */
    public String resolve(String importer, String specifier) {
        Path named = parsePath(specifier);
        if (specifier.startsWith(".")) {
            Path directory = JsModulePath.of(importer).getParent();
            named = directory == null ? named : directory.resolve(specifier);
        }
        return key(toRealPath(named));
    }

    /**
     * Puts a module in the place of another for the thread that calls this, which is an event loop: a context that
     * imports the module on that loop from now on is given what stands in, and every other loop the module itself.
     * A test replaces a module for itself this way. A context that has imported the module already keeps it.
     *
     * @param path The absolute path of the module
     * @param content The JavaScript that stands in its place
     * @return This file system
     */
    public JsModuleFileSystem standIn(String path, String content) {
        standIns.computeIfAbsent(key(path), module -> new ConcurrentHashMap<>()).put(Thread.currentThread(), content.getBytes(StandardCharsets.UTF_8));
        return this;
    }

    /**
     * Takes away what the calling thread put in the place of a module.
     *
     * @param path The absolute path of the module
     */
    public void removeStandIn(String path) {
        Map<Thread, byte[]> placed = standIns.get(key(path));
        if (placed != null) {
            placed.remove(Thread.currentThread());
        }
    }

    /**
     * @param path The absolute path of a module
     * @return The path the module itself is imported by where another stands in its place. What is imported by it is
     *     the module as it was emitted, and what that module imports are the modules every other import finds.
     */
    public String actual(String path) {
        return ACTUAL_ROOT + key(path);
    }

    // The module itself, by the path it has under the root of the modules as they are: its relative imports are
    // written as absolute ones, since the module is read from another place than its own
    private byte @Nullable [] actualContent(Path real) throws IOException {
        Path module = JsModulePath.ROOT.resolve(ACTUAL_ROOT.relativize(real));
        byte[] content = original(module);
        if (content == null) {
            return null;
        }
        Path directory = module.getParent();
        Matcher imported = RELATIVE_IMPORT.matcher(new String(content, StandardCharsets.UTF_8));
        StringBuilder written = new StringBuilder(content.length + 64);
        while (imported.find()) {
            String absolute = key(directory == null ? JsModulePath.of(imported.group(3)) : directory.resolve(imported.group(3)));
            imported.appendReplacement(written, Matcher.quoteReplacement(imported.group(1) + imported.group(2) + absolute + imported.group(2)));
        }
        imported.appendTail(written);
        return written.toString().getBytes(StandardCharsets.UTF_8);
    }

    // The lines of the source of a module, from what was added or from what the build wrote beside the module
    @Nullable JsSourceLines sourceLines(String path) {
        String actual = ACTUAL_ROOT + "/";
        if (key(path).startsWith(actual)) {
            // the module itself, where a test has another in its place, has the lines of its source all the same
            return sourceLines(key(path).substring(actual.length() - 1));
        }
        return sourceLines.computeIfAbsent(key(path), module -> {
            byte[] table = classLoader == null ? null : load(classLoader, module + ".lines");
            return table == null ? Optional.empty() : Optional.of(JsSourceLines.parse(new String(table, StandardCharsets.UTF_8)));
        }).orElse(null);
    }

    // A module as the build emitted it, as text, or null where there is none by that path
    @Nullable String emitted(String path) {
        String actual = ACTUAL_ROOT + "/";
        String module = key(path).startsWith(actual) ? key(path).substring(actual.length() - 1) : key(path);
        byte[] content = original(JsModulePath.of(module));
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /**
     * @param path The absolute path of a module
     * @return A source whose default export is the namespace of that module, with the default export of the module
     *     in it if it has one. One source serves every context, so the contexts of an engine share the code compiled
     *     for it.
     */
    Source importSource(String path) {
        return imports.computeIfAbsent(path, p -> Source.newBuilder("js", "import * as namespace from " + quote(p) + "; export default namespace;", "import " + p)
            .mimeType(MODULE_MIME_TYPE)
            .buildLiteral());
    }

    @Override
    public Path parsePath(URI uri) {
        if ("java".equals(uri.getScheme())) {
            return javaModulePath(uri.getSchemeSpecificPart());
        }
        if (CONSOLE_SCHEME.equals(uri.getScheme() + ":")) {
            return CONSOLE_ROOT.resolve(uri.getSchemeSpecificPart() + JAVA_MODULE_SUFFIX);
        }
        if ("node".equals(uri.getScheme())) {
            return JsNodeModules.path(uri.getSchemeSpecificPart());
        }
        if ("file".equals(uri.getScheme())) {
            return JsModulePath.of(uri.getPath());
        }
        throw new UnsupportedOperationException("Cannot import from " + uri);
    }

    @Override
    public Path parsePath(String path) {
        // The module loader resolves a specifier it does not take for a URI against the importing module
        int scheme = path.lastIndexOf(JAVA_SCHEME);
        if (scheme >= 0) {
            return javaModulePath(path.substring(scheme + JAVA_SCHEME.length()));
        }
        int console = path.lastIndexOf(CONSOLE_SCHEME);
        if (console >= 0) {
            return CONSOLE_ROOT.resolve(path.substring(console + CONSOLE_SCHEME.length()) + JAVA_MODULE_SUFFIX);
        }
        String node = JsNodeModules.schemeName(path);
        if (node != null) {
            return JsNodeModules.path(node);
        }
        // the bare name alone: a package of a scope, or a path, that ends with the name is itself
        if (path.equals(HELPER_MODULE)) {
            return HELPER_MODULE_PATH;
        }
        return JsModulePath.of(path);
    }

    @Override
    public void checkAccess(Path path, Set<? extends AccessMode> modes, LinkOption... linkOptions) throws IOException {
        if (modes.contains(AccessMode.WRITE)) {
            throw new IOException("The module file system is read-only: " + path);
        }
        if (!isAbsentNodeModule(path)) {
            content(path);
        }
    }

    @Override
    public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
        throw new IOException("The module file system is read-only: " + dir);
    }

    @Override
    public void delete(Path path) throws IOException {
        throw new IOException("The module file system is read-only: " + path);
    }

    @Override
    public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException {
        return new ReadOnlyChannel(content(path));
    }

    @Override
    public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) throws IOException {
        throw new NotDirectoryException(dir.toString());
    }

    @Override
    public String getSeparator() {
        // of the paths of the modules, and not of the files of the machine
        return "/";
    }

    @Override
    public Path toAbsolutePath(Path path) {
        JsModulePath given = JsModulePath.of(path);
        return given.isAbsolute() || JsNodeModules.name(given) != null ? given : JsModulePath.ROOT.resolve(given);
    }

    @Override
    public Path toRealPath(Path path, LinkOption... linkOptions) {
        JsModulePath given = JsModulePath.of(path);
        if (JsNodeModules.name(given) != null) {
            return given;
        }
        Path real = toAbsolutePath(given).normalize();
        Path name = real.getFileName();
        Path node = null;
        if (!given.isAbsolute()) {
            // The loader hands over an import by the name of a package as the name, and a relative import resolved
            // against the importing module. So a name a package is imported by is the package, before a module of
            // the application that has the name as its path.
            String bare = packageImports.get(key(real).substring(1));
            if (bare != null) {
                return JsModulePath.of(bare);
            }
            // and then a module of Node.js, where no package of the name is installed
            String bareName = key(real).substring(1);
            node = JsNodeModules.bare(bareName);
            if (node != null && !JsNodeModules.isAbsent(bareName)) {
                return node;
            }
        }
        if (name == null || real.startsWith(JAVA_ROOT) || real.startsWith(CONSOLE_ROOT) || real.startsWith(ACTUAL_ROOT) || exists(real)) {
            return real;
        }
        // TypeScript imports another source without its extension, and the compiler emits the import as written:
        // "./books" is the module books.js, or the index of a directory of that name
        Path module = real.resolveSibling(name + ".js");
        if (exists(module)) {
            return module;
        }
        Path index = real.resolve("index.js");
        if (exists(index)) {
            return index;
        }
        // A name a package is imported by that reaches here as a path: what the path ends with
        String wanted = key(real);
        String imported = null;
        String answering = null;
        for (Map.Entry<String, String> candidate : packageImports.entrySet()) {
            String specifier = candidate.getKey();
            if ((wanted.equals("/" + specifier) || wanted.endsWith("/" + specifier)) && (imported == null || specifier.length() > imported.length())) {
                imported = specifier;
                answering = candidate.getValue();
            }
        }
        if (answering != null) {
            return JsModulePath.of(answering);
        }
        // a module of Node.js that is not there, where the application has no module of the name either: reading it
        // says what to use in its place
        return node != null ? node : real;
    }

    // Whether a module of the application has this path
    private boolean exists(Path real) {
        String key = key(real);
        if (modules.containsKey(key)) {
            return true;
        }
        if (classLoader == null) {
            return false;
        }
        byte[] content = load(classLoader, key);
        if (content == null) {
            return false;
        }
        modules.put(key, content);
        return true;
    }

    @Override
    public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) throws IOException {
        byte[] content = isAbsentNodeModule(path) ? new byte[0] : content(path);
        FileTime epoch = FileTime.fromMillis(0);
        Map<String, Object> result = new HashMap<>();
        result.put("lastModifiedTime", FileTime.fromMillis(1000L * replaced.getOrDefault(key(toRealPath(path)), 0L)));
        result.put("lastAccessTime", epoch);
        result.put("creationTime", epoch);
        result.put("isRegularFile", true);
        result.put("isDirectory", false);
        result.put("isSymbolicLink", false);
        result.put("isOther", false);
        result.put("size", (long) content.length);
        return result;
    }

    // A module of Node.js that is not there is found, and fails where it is read: the reason then reaches the import
    private boolean isAbsentNodeModule(Path path) {
        String node = JsNodeModules.name(toRealPath(path));
        return node != null && JsNodeModules.isAbsent(node);
    }

    private byte[] content(Path path) throws IOException {
        Path real = toRealPath(path);
        String node = JsNodeModules.name(real);
        byte @Nullable [] content;
        if (real.equals(HELPER_MODULE_PATH)) {
            content = HELPER_MODULE_SOURCE.getBytes(StandardCharsets.UTF_8);
        } else if (node != null) {
            content = JsNodeModules.content(node);
        } else if (real.startsWith(CONSOLE_ROOT)) {
            // the console of the logger the path names; where the context has no logging system, the console it has
            String file = real.getFileName().toString();
            String logger = file.substring(0, file.length() - JAVA_MODULE_SUFFIX.length());
            content = ("export default globalThis." + JsConsole.MODULE_CONSOLE + "?.(" + quote(logger) + ") ?? globalThis.console;\n").getBytes(StandardCharsets.UTF_8);
        } else if (real.startsWith(JAVA_ROOT)) {
            String file = real.getFileName().toString();
            JavaModule module = javaModules.get(file.substring(0, file.length() - JAVA_MODULE_SUFFIX.length()));
            content = module == null ? null : module.source().getBytes(StandardCharsets.UTF_8);
        } else if (real.startsWith(ACTUAL_ROOT)) {
            content = actualContent(real);
        } else {
            Map<Thread, byte[]> placed = standIns.isEmpty() ? null : standIns.get(key(real));
            byte[] standIn = placed == null ? null : placed.get(Thread.currentThread());
            if (standIn != null) {
                // what a test put in the place of the module, for the loop the test runs on
                return standIn;
            }
            content = original(real);
            if (content != null && patchable && isApplicationModule(key(real))) {
                // on a line of its own after the last, so that no line of the module is another. The function takes
                // nothing: a parameter would be a name of the scope the script is evaluated in, before one of the module.
                byte[] hook = ("\n" + MODULE_FUNCTION + "(" + quote(key(real)) + ", () => eval(" + MODULE_FUNCTION + ".script));\n").getBytes(StandardCharsets.UTF_8);
                // before the comment that names the source map of the module, where it ends with one: a debugger
                // reads the comment only where nothing but a comment follows it
                int end = sourceMapComment(content);
                byte[] hooked = new byte[content.length + hook.length];
                System.arraycopy(content, 0, hooked, 0, end);
                System.arraycopy(hook, 0, hooked, end, hook.length);
                System.arraycopy(content, end, hooked, end + hook.length, content.length - end);
                content = hooked;
            }
        }
        if (content == null) {
            throw new NoSuchFileException(path.toString());
        }
        return content;
    }

    // A module as the build emitted it or as it was added, by its path
    private byte @Nullable [] original(Path real) {
        byte[] content = modules.get(key(real));
        if (content == null && classLoader != null) {
            content = load(classLoader, key(real));
            if (content != null) {
                modules.put(key(real), content);
            }
        }
        return content;
    }

    // Where the comment that names a source map starts, if it is the last line of a module, or else where the module ends
    private static int sourceMapComment(byte[] module) {
        int end = module.length;
        while (end > 0 && (module[end - 1] == '\n' || module[end - 1] == '\r')) {
            end--;
        }
        int line = end;
        while (line > 0 && module[line - 1] != '\n') {
            line--;
        }
        byte[] comment = "//# sourceMappingURL=".getBytes(StandardCharsets.US_ASCII);
        if (end - line < comment.length) {
            return module.length;
        }
        for (int i = 0; i < comment.length; i++) {
            if (module[line + i] != comment[i]) {
                return module.length;
            }
        }
        return line;
    }

    private static byte @Nullable [] load(ClassLoader classLoader, String path) {
        try {
            // every resource of the name is asked for, which is what a class loader of compiled sources answers
            Enumeration<URL> found = classLoader.getResources(MODULES + path);
            while (found.hasMoreElements()) {
                // a class loader of compiled sources may answer with every resource the name begins
                URL resource = found.nextElement();
                String address = resource.getPath();
                // an address writes a space and a letter outside ASCII otherwise than the path of the module does
                if (address.endsWith(MODULES + path) || decoded(address).endsWith(MODULES + path)) {
                    return read(resource);
                }
            }
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read the module " + path, e);
        }
    }

    // The path of an address without its percent escapes, or as it is where they are none
    private static String decoded(String address) {
        if (address.indexOf('%') < 0) {
            return address;
        }
        try {
            // a plus sign is itself in a path
            return URLDecoder.decode(address.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return address;
        }
    }

    private static byte[] read(URL resource) throws IOException {
        try (InputStream stream = resource.openStream()) {
            return stream.readAllBytes();
        }
    }

    private static Path javaModulePath(String name) {
        return JAVA_ROOT.resolve(name + JAVA_MODULE_SUFFIX);
    }

    // What a module is kept by: its absolute path, with slashes, whatever file system the path was made by
    static String key(Path path) {
        return JsModulePath.of(path).toAbsolutePath().normalize().toString();
    }

    private static String key(String path) {
        return key(JsModulePath.of(path));
    }

    private static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /**
     * What the module of one {@code java:} specifier exports. The build knows the names an application imports and
     * what each of them is; at run time nothing is discovered.
     */
    public static final class JavaModule {
        private final String name;
        private final Map<String, String> exports = new LinkedHashMap<>();
        // the types an exported annotation declares, by the name of the annotation and then by their own
        private final Map<String, Map<String, String>> nested = new LinkedHashMap<>();

        private JavaModule(String name) {
            this.name = name;
        }

        /**
         * Exports an annotation that is applied as it is, as in {@code @Singleton}, or called with its members, as
         * in {@code @Controller("/books")}.
         *
         * @param annotation The simple name of the annotation
         * @return This module
         */
        public JavaModule annotation(String annotation) {
            return export(annotation, "annotation");
        }

        /**
         * Exports an annotation whose value is a class. It is always called, because a class given as the value
         * cannot be told from the class the annotation is applied to.
         *
         * @param annotation The simple name of the annotation
         * @return This module
         */
        public JavaModule annotationFactory(String annotation) {
            return export(annotation, "factory");
        }

        /**
         * Exports a Java class, so that the application can call its static members and construct it.
         *
         * @param simpleName The simple name of a class in the package this module is named after
         * @return This module
         */
        public JavaModule type(String simpleName) {
            return export(simpleName, "Java.type(" + quote(name + "." + simpleName) + ")");
        }

        /**
         * Gives an exported annotation a type it declares, as {@code Mapper} declares {@code Mapper.Mapping}: an
         * annotation, which is applied or called as one, or an enum or a class, whose constants are read. A Java
         * class has its nested types by itself. An annotation is a function to JavaScript and has none unless it is
         * given them.
         *
         * @param annotation The simple name of the annotation that declares the type
         * @param simpleName The simple name of the type
         * @param kind What the type is: {@code annotation}, {@code factory} for an annotation whose value is a
         *     class, or anything else for a Java type
         * @return This module
         */
        public synchronized JavaModule nested(String annotation, String simpleName, String kind) {
            String type = quote(name + "." + annotation + "$" + simpleName);
            String expression = switch (kind) {
                case "annotation", "factory" -> "named(" + kind + ", " + type + ")";
                default -> "Java.type(" + type + ")";
            };
            nested.computeIfAbsent(annotation, ignored -> new LinkedHashMap<>()).put(simpleName, expression);
            return this;
        }

        // Whether this module exports a type, or a type that an exported annotation declares, as Mapper$Mapping
        private synchronized boolean declares(String simpleName) {
            if (exports.containsKey(simpleName)) {
                return true;
            }
            int declaring = simpleName.indexOf('$');
            Map<String, String> declared = declaring < 0 ? null : nested.get(simpleName.substring(0, declaring));
            return declared != null && declared.containsKey(simpleName.substring(declaring + 1));
        }

        private synchronized JavaModule export(String exported, String expression) {
            exports.put(exported, expression);
            return this;
        }

        private synchronized String source() {
            StringBuilder source = new StringBuilder();
            // A decorator of the legacy dialect returns nothing to leave its target as it is
            source.append("const decorator = () => undefined;\n");
            source.append("const factory = () => decorator;\n");
            // Applied, it receives a class, or a target and a key; called, it receives a value or nothing
            source.append("const annotation = (...args) => args.length >= 2 || typeof args[0] === \"function\" ? undefined : decorator;\n");
            // An annotation is a function of its own that knows its Java type, which is what it is where a Java
            // method takes a class. The type is looked up when it is asked for: an annotation the compiler reads
            // need not be on the class path of the application.
            source.append("const named = (kind, type) => Object.defineProperty((...args) => kind(...args), ").append(quote(JAVA_TYPE_MEMBER))
                .append(", { get: () => Java.type(type) });\n");
            exports.forEach((exported, expression) -> {
                Map<String, String> declared = nested.get(exported);
                source.append("export const ").append(exported).append(" = ");
                if (!(expression.equals("annotation") || expression.equals("factory"))) {
                    source.append(expression);
                } else if (declared == null) {
                    source.append("named(").append(expression).append(", ").append(quote(name + "." + exported)).append(')');
                } else {
                    // and it has the types it declares, as Mapper has Mapper.Mapping
                    source.append("Object.assign(named(").append(expression).append(", ").append(quote(name + "." + exported)).append("), {");
                    declared.forEach((simpleName, member) -> source.append(' ').append(simpleName).append(": ").append(member).append(','));
                    source.append(" })");
                }
                source.append(";\n");
            });
            return source.toString();
        }
    }

    private static final class ReadOnlyChannel implements SeekableByteChannel {
        private final byte[] content;
        private int position;
        private boolean open = true;

        ReadOnlyChannel(byte[] content) {
            this.content = content;
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            ensureOpen();
            if (position >= content.length) {
                return -1;
            }
            int length = Math.min(dst.remaining(), content.length - position);
            dst.put(content, position, length);
            position += length;
            return length;
        }

        @Override
        public int write(ByteBuffer src) {
            throw new NonWritableChannelException();
        }

        @Override
        public long position() throws IOException {
            ensureOpen();
            return position;
        }

        @Override
        public SeekableByteChannel position(long newPosition) throws IOException {
            ensureOpen();
            position = (int) Math.max(0, Math.min(newPosition, content.length));
            return this;
        }

        @Override
        public long size() throws IOException {
            ensureOpen();
            return content.length;
        }

        @Override
        public SeekableByteChannel truncate(long size) {
            throw new NonWritableChannelException();
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
        }

        private void ensureOpen() throws ClosedChannelException {
            if (!open) {
                throw new ClosedChannelException();
            }
        }
    }
}
