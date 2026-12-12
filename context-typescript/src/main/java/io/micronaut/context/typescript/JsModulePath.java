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

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileSystem;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.ProviderMismatchException;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.List;

/**
 * A path of the {@link JsModuleFileSystem}: names separated by a slash, on every platform. The modules are no files
 * of the machine, and a path of its file system would be read by the rules of that system: on Windows the separator
 * is a backslash, a path that starts with a slash is not absolute, and a colon, as in {@code node:events}, is
 * refused. A path of this class has the same text wherever it is made, which is the text the build wrote and the
 * engine keeps a module by.
 */
@Internal
final class JsModulePath implements Path {

    static final JsModulePath ROOT = new JsModulePath("/");

    private static final char SEPARATOR = '/';

    private final String text;

    private JsModulePath(String text) {
        this.text = text;
    }

    /**
     * @param text The path, with slashes. A slash that follows another and one at the end are dropped. A backslash is
     *     a character of a name, as it is in the URL a specifier of ECMAScript is: a path of the machine on Windows is
     *     given with its separator, see {@link #of(String, String)}.
     * @return The path
     * @throws InvalidPathException If the text holds a NUL character, which no file system takes in a name
     */
    static JsModulePath of(String text) {
        if (text.indexOf('\0') >= 0) {
            throw new InvalidPathException(text, "A path of a module holds no NUL character");
        }
        int length = text.length();
        if (!text.contains("//") && (length < 2 || text.charAt(length - 1) != SEPARATOR)) {
            return new JsModulePath(text);
        }
        StringBuilder cleaned = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c != SEPARATOR || cleaned.isEmpty() || cleaned.charAt(cleaned.length() - 1) != SEPARATOR) {
                cleaned.append(c);
            }
        }
        if (cleaned.length() > 1 && cleaned.charAt(cleaned.length() - 1) == SEPARATOR) {
            cleaned.setLength(cleaned.length() - 1);
        }
        return new JsModulePath(cleaned.toString());
    }

    /**
     * Gives the path of this class for any path. One of another file system is read as its text with the separator of
     * that system, which is how a path of the machine names a module on Windows.
     *
     * @param path A path
     * @return The path, with slashes
     */
    static JsModulePath of(Path path) {
        return path instanceof JsModulePath own ? own : of(path.toString(), path.getFileSystem().getSeparator());
    }

    /**
     * @param text The text of a path of another file system
     * @param separator The separator of that file system
     * @return The path, with slashes
     */
    static JsModulePath of(String text, String separator) {
        return of(separator.equals(String.valueOf(SEPARATOR)) ? text : text.replace(separator, String.valueOf(SEPARATOR)));
    }

    @Override
    public FileSystem getFileSystem() {
        throw new UnsupportedOperationException("A path of a module belongs to no file system of the JDK");
    }

    @Override
    public boolean isAbsolute() {
        return !text.isEmpty() && text.charAt(0) == SEPARATOR;
    }

    @Override
    public @Nullable Path getRoot() {
        return isAbsolute() ? ROOT : null;
    }

    @Override
    public @Nullable Path getFileName() {
        if (text.length() == 1 && isAbsolute()) {
            return null;
        }
        int last = text.lastIndexOf(SEPARATOR);
        return last < 0 ? this : new JsModulePath(text.substring(last + 1));
    }

    @Override
    public @Nullable Path getParent() {
        int last = text.lastIndexOf(SEPARATOR);
        if (last < 0 || text.length() == 1) {
            return null;
        }
        return last == 0 ? ROOT : new JsModulePath(text.substring(0, last));
    }

    @Override
    public int getNameCount() {
        return names().size();
    }

    @Override
    public Path getName(int index) {
        List<String> names = names();
        if (index < 0 || index >= names.size()) {
            throw new IllegalArgumentException("The path [" + text + "] has no name " + index);
        }
        return new JsModulePath(names.get(index));
    }

    @Override
    public Path subpath(int beginIndex, int endIndex) {
        List<String> names = names();
        if (beginIndex < 0 || endIndex > names.size() || beginIndex >= endIndex) {
            throw new IllegalArgumentException("The path [" + text + "] has no names " + beginIndex + " to " + endIndex);
        }
        return new JsModulePath(String.join("/", names.subList(beginIndex, endIndex)));
    }

    @Override
    public boolean startsWith(Path other) {
        if (!(other instanceof JsModulePath given) || given.isAbsolute() != isAbsolute()) {
            return false;
        }
        List<String> names = names();
        List<String> prefix = given.names();
        return prefix.size() <= names.size() && names.subList(0, prefix.size()).equals(prefix);
    }

    @Override
    public boolean startsWith(String other) {
        return startsWith(of(other));
    }

    @Override
    public boolean endsWith(Path other) {
        if (!(other instanceof JsModulePath given)) {
            return false;
        }
        if (given.isAbsolute()) {
            return equals(given);
        }
        List<String> names = names();
        List<String> suffix = given.names();
        return suffix.size() <= names.size() && names.subList(names.size() - suffix.size(), names.size()).equals(suffix);
    }

    @Override
    public boolean endsWith(String other) {
        return endsWith(of(other));
    }

    @Override
    public Path normalize() {
        List<String> kept = new ArrayList<>();
        boolean changed = false;
        for (String name : names()) {
            if (name.equals(".") || name.isEmpty()) {
                changed = changed || !text.isEmpty();
            } else if (!name.equals("..")) {
                kept.add(name);
            } else if (!kept.isEmpty() && !kept.get(kept.size() - 1).equals("..")) {
                kept.remove(kept.size() - 1);
                changed = true;
            } else if (isAbsolute()) {
                // the root has no parent
                changed = true;
            } else {
                kept.add(name);
            }
        }
        return changed ? new JsModulePath((isAbsolute() ? "/" : "") + String.join("/", kept)) : this;
    }

    @Override
    public Path resolve(Path other) {
        JsModulePath given = own(other);
        if (given.isAbsolute() || text.isEmpty()) {
            return given;
        }
        if (given.text.isEmpty()) {
            return this;
        }
        return new JsModulePath(text.length() == 1 && isAbsolute() ? text + given.text : text + SEPARATOR + given.text);
    }

    @Override
    public Path resolve(String other) {
        return resolve(of(other));
    }

    @Override
    public Path resolveSibling(Path other) {
        Path parent = getParent();
        return parent == null ? own(other) : parent.resolve(other);
    }

    @Override
    public Path resolveSibling(String other) {
        return resolveSibling(of(other));
    }

    @Override
    public Path relativize(Path other) {
        JsModulePath given = own(other);
        if (given.isAbsolute() != isAbsolute()) {
            throw new IllegalArgumentException("An absolute path and a relative one have no path between them: [" + text + "] and [" + given.text + "]");
        }
        List<String> from = text.isEmpty() ? List.of() : names();
        List<String> to = given.text.isEmpty() ? List.of() : given.names();
        int common = 0;
        while (common < from.size() && common < to.size() && from.get(common).equals(to.get(common))) {
            common++;
        }
        List<String> between = new ArrayList<>();
        for (int i = common; i < from.size(); i++) {
            between.add("..");
        }
        between.addAll(to.subList(common, to.size()));
        return new JsModulePath(String.join("/", between));
    }

    @Override
    public URI toUri() {
        try {
            // the path of a module of Node.js, which has a scheme and no root, is below the root as any other
            return new URI("file", "", toAbsolutePath().toString(), null);
        } catch (URISyntaxException e) {
            throw new IllegalStateException("The path [" + text + "] is no path of a URI", e);
        }
    }

    @Override
    public Path toAbsolutePath() {
        return isAbsolute() ? this : ROOT.resolve(this);
    }

    @Override
    public Path toRealPath(LinkOption... options) {
        throw new UnsupportedOperationException("The module file system says which module a path is");
    }

    @Override
    public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) {
        throw new UnsupportedOperationException("The modules are not watched as files are");
    }

    @Override
    public int compareTo(Path other) {
        return text.compareTo(((JsModulePath) other).text);
    }

    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof JsModulePath given && given.text.equals(text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @Override
    public String toString() {
        return text;
    }

    // The names between the slashes. The root has none, and the empty path has one, which is empty.
    private List<String> names() {
        if (text.length() == 1 && isAbsolute()) {
            return List.of();
        }
        return List.of((isAbsolute() ? text.substring(1) : text).split("/", -1));
    }

    private static JsModulePath own(Path path) {
        if (path instanceof JsModulePath own) {
            return own;
        }
        throw new ProviderMismatchException("Not a path of the module file system: " + path);
    }
}
