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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves npm package specifiers, {@code package.imports} and {@code java.imports} classpath manifests, module
 * extensions, classpath module loading, and read-only module channels for {@link JsModuleFileSystem}.
 */
@Internal
final class JsPackageResolver {

    // where the modules of the npm packages are
    static final String NPM_ROOT = "/node_modules/";

    // what the build writes: the emitted modules by their path, and a line for every name imported from Java
    private static final String MODULES = "META-INF/micronaut/typescript/modules";
    private static final String JAVA_IMPORTS = "META-INF/micronaut/typescript/java.imports";
    // and a line for every name a package is imported by, with the path of the module that answers it
    private static final String PACKAGE_IMPORTS = "META-INF/micronaut/typescript/package.imports";
    // an import of a relative path, as a compiler emits it: after from, and after import with or without a parenthesis
    private static final Pattern RELATIVE_IMPORT = Pattern.compile("(\\bfrom\\s*|\\bimport\\s*\\(?\\s*)([\"'])(\\.\\.?/[^\"'\\n]*)\\2");

    // the path of the module behind each name a package is imported by, such as "chai" or "@vitest/utils/error"
    private final Map<String, String> packageImports = new ConcurrentHashMap<>();

    void register(String name, String path) {
        packageImports.put(name, path);
    }

    Path resolveRealPath(JsModulePath given, Path real, Predicate<Path> exists, Path javaRoot, Path consoleRoot, Path actualRoot) {
        Path name = real.getFileName();
        Path node = null;
        if (!given.isAbsolute()) {
            // The loader hands over an import by the name of a package as the name, and a relative import resolved
            // against the importing module. So a name a package is imported by is the package, before a module of
            // the application that has the name as its path.
            String bareName = JsModuleFileSystem.key(real).substring(1);
            String bare = packageImports.get(bareName);
            if (bare != null) {
                return JsModulePath.of(bare);
            }
            // and then a module of Node.js, where no package of the name is installed
            node = JsNodeModules.bare(bareName);
            if (node != null && !JsNodeModules.isAbsent(bareName)) {
                return node;
            }
        }
        if (name == null || real.startsWith(javaRoot) || real.startsWith(consoleRoot) || real.startsWith(actualRoot) || exists.test(real)) {
            return real;
        }
        // TypeScript imports another source without its extension, and the compiler emits the import as written:
        // "./books" is the module books.js, or the index of a directory of that name
        Path module = real.resolveSibling(name + ".js");
        if (exists.test(module)) {
            return module;
        }
        Path index = real.resolve("index.js");
        if (exists.test(index)) {
            return index;
        }
        // A name a package is imported by that reaches here as a path: what the path ends with
        String wanted = JsModuleFileSystem.key(real);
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

    static void loadManifests(ClassLoader classLoader, JsModuleFileSystem fileSystem) {
        try {
            Enumeration<URL> manifests = classLoader.getResources(JAVA_IMPORTS);
            while (manifests.hasMoreElements()) {
                for (String line : new String(read(manifests.nextElement()), StandardCharsets.UTF_8).split("\n")) {
                    String[] imported = line.strip().split(" ");
                    if (imported.length != 3) {
                        continue;
                    }
                    JsModuleFileSystem.JavaModule module = fileSystem.javaModule(imported[1]);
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
    }

    static byte @Nullable [] load(ClassLoader classLoader, String path) {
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

    // Rewrites relative imports of a module read from under ACTUAL_ROOT as absolute paths
    static byte[] rewriteActualImports(Path module, byte[] content) {
        Path directory = module.getParent();
        Matcher imported = RELATIVE_IMPORT.matcher(new String(content, StandardCharsets.UTF_8));
        StringBuilder written = new StringBuilder(content.length + 64);
        while (imported.find()) {
            String absolute = JsModuleFileSystem.key(directory == null ? JsModulePath.of(imported.group(3)) : directory.resolve(imported.group(3)));
            imported.appendReplacement(written, Matcher.quoteReplacement(imported.group(1) + imported.group(2) + absolute + imported.group(2)));
        }
        imported.appendTail(written);
        return written.toString().getBytes(StandardCharsets.UTF_8);
    }

    // Appends the patch hook before any trailing sourceMappingURL comment so debuggers still recognize the source map
    static byte[] appendPatchHook(String key, byte[] content) {
        // on a line of its own after the last, so that no line of the module is another. The function takes
        // nothing: a parameter would be a name of the scope the script is evaluated in, before one of the module.
        byte[] hook = ("\n" + JsModuleFileSystem.MODULE_FUNCTION + "(" + JsModuleFileSystem.quote(key) + ", () => eval(" + JsModuleFileSystem.MODULE_FUNCTION + ".script));\n").getBytes(StandardCharsets.UTF_8);
        // before the comment that names the source map of the module, where it ends with one: a debugger
        // reads the comment only where nothing but a comment follows it
        int end = sourceMapComment(content);
        byte[] hooked = new byte[content.length + hook.length];
        System.arraycopy(content, 0, hooked, 0, end);
        System.arraycopy(hook, 0, hooked, end, hook.length);
        System.arraycopy(content, end, hooked, end + hook.length, content.length - end);
        return hooked;
    }

    static SeekableByteChannel readOnlyChannel(byte[] content) {
        return new ReadOnlyChannel(content);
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
