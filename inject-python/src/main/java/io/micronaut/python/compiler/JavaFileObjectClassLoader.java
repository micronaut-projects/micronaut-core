/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.python.compiler;

import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.tools.JavaFileObject;

/**
 * A custom classloader that loads from JavaFileObject instances.
 */
final class JavaFileObjectClassLoader extends ClassLoader implements Closeable {

    private static final String CLASS_OUTPUT_SEGMENT = "/CLASS_OUTPUT/";
    private static final String META_INF_SERVICES_PREFIX = "META-INF/services/";
    private static final String META_INF_MICRONAUT_PREFIX = "META-INF/micronaut/";

    private final List<JavaFileObject> files = new ArrayList<>();
    private final Map<String, List<JavaFileObject>> indexedFiles = new LinkedHashMap<>();
    private final @Nullable Closeable ownedParent;

    public JavaFileObjectClassLoader(Iterable<? extends JavaFileObject> files) {
        this(files, JavaFileObjectClassLoader.class.getClassLoader());
    }

    public JavaFileObjectClassLoader(Iterable<? extends JavaFileObject> files, ClassLoader parent) {
        this(files, parent, null);
    }

    /**
     * A class loader over the given files whose parent was created for it: closing this class loader closes the
     * parent too, releasing the JAR files of a runtime classpath the parent opened. A parent the caller supplied
     * is left open.
     *
     * @param files The files
     * @param parent The parent class loader
     * @param ownedParent The parent when this class loader owns it, otherwise {@code null}
     */
    JavaFileObjectClassLoader(Iterable<? extends JavaFileObject> files, ClassLoader parent, @Nullable Closeable ownedParent) {
        super(parent);
        this.ownedParent = ownedParent;
        for (JavaFileObject file : files) {
            this.files.add(file);
            String normalized = normalizedRelativePath(file);
            if (normalized != null) {
                indexedFiles.computeIfAbsent(normalized, ignored -> new ArrayList<>()).add(file);
            }
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String fileName = name.replace('.', '/') + ".class";
        JavaFileObject generated = findMatchingFile(fileName);
        if (generated != null) {
            try (InputStream io = generated.openInputStream()) {
                byte[] bytes = io.readAllBytes();
                return super.defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                return super.findClass(name);
            }
        }
        return super.findClass(name);
    }

    @Override
    public @Nullable URL getResource(String name) {
        try {
            Enumeration<URL> resources = findResources(name);
            if (resources.hasMoreElements()) {
                return resources.nextElement();
            } else {
                return super.getResource(name);
            }
        } catch (IOException e) {
            return super.getResource(name);
        }
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        Enumeration<URL> resources = findResources(name);
        List<URL> allResources = Collections.list(resources);
        ClassLoader parent = getParent();
        if (parent != null) {
            allResources.addAll(Collections.list(parent.getResources(name)));
        }
        return Collections.enumeration(allResources);
    }

    @Override
    public void close() throws IOException {
        files.clear();
        indexedFiles.clear();
        if (ownedParent != null) {
            ownedParent.close();
        }
    }

    @Override
    protected Enumeration<URL> findResources(String name) throws IOException {
        List<JavaFileObject> generated = new ArrayList<>();
        List<JavaFileObject> exactMatches = indexedFiles.get(name);
        if (exactMatches != null) {
            generated.addAll(exactMatches);
        }
        String serviceDirPrefix = serviceDirectoryPrefix(name);
        if (serviceDirPrefix != null) {
            for (Map.Entry<String, List<JavaFileObject>> entry : indexedFiles.entrySet()) {
                if (entry.getKey().startsWith(serviceDirPrefix)) {
                    generated.addAll(entry.getValue());
                }
            }
        }
        if (generated.isEmpty()) {
            for (JavaFileObject file : files) {
                if (matchesResourcePath(file, name)) {
                    generated.add(file);
                }
            }
        }
        List<URL> urls = new ArrayList<>();
        for (JavaFileObject javaFileObject : generated) {
            try {
                urls.add(URL.of(javaFileObject.toUri(), new URLStreamHandler() {
                    @Override
                    protected URLConnection openConnection(URL u) {
                        return new URLConnection(u) {
                            @Override
                            public void connect() {
                            }

                            @Override
                            public InputStream getInputStream() throws IOException {
                                return javaFileObject.openInputStream();
                            }
                        };
                    }
                }));
            } catch (MalformedURLException e) {
                throw new RuntimeException(e);
            }
        }
        if (name.startsWith(META_INF_SERVICES_PREFIX)) {
            URL synthesized = synthesizeMicronautServiceResource(name.substring(META_INF_SERVICES_PREFIX.length()));
            if (synthesized != null) {
                urls.add(synthesized);
            }
        }
        return Collections.enumeration(urls);
    }

    private @Nullable JavaFileObject findMatchingFile(String relativePath) {
        List<JavaFileObject> exactMatches = indexedFiles.get(relativePath);
        if (exactMatches != null && !exactMatches.isEmpty()) {
            return exactMatches.getFirst();
        }
        for (JavaFileObject file : files) {
            if (matchesResourcePath(file, relativePath)) {
                return file;
            }
        }
        return null;
    }

    private static @Nullable String normalizedRelativePath(JavaFileObject file) {
        String path = rawPath(file);
        if (path == null) {
            return null;
        }
        int idx = path.indexOf(CLASS_OUTPUT_SEGMENT);
        if (idx >= 0) {
            return path.substring(idx + CLASS_OUTPUT_SEGMENT.length());
        }
        return path.startsWith("/") ? path.substring(1) : path;
    }

    private static @Nullable String serviceDirectoryPrefix(String name) {
        if (!name.startsWith(META_INF_MICRONAUT_PREFIX)) {
            return null;
        }
        return name.endsWith("/") ? name : name + "/";
    }

    private static boolean matchesResourcePath(JavaFileObject file, String expectedRelativePath) {
        String path = rawPath(file);
        if (path == null) {
            return false;
        }
        int idx = path.indexOf(CLASS_OUTPUT_SEGMENT);
        if (idx >= 0) {
            String relative = path.substring(idx + CLASS_OUTPUT_SEGMENT.length());
            String prefix = serviceDirectoryPrefix(expectedRelativePath);
            return relative.equals(expectedRelativePath) || (prefix != null && relative.startsWith(prefix));
        }
        return path.equals(expectedRelativePath) || path.endsWith("/" + expectedRelativePath);
    }

    private static @Nullable String rawPath(JavaFileObject file) {
        String uriPath = file.toUri() != null ? file.toUri().getPath() : null;
        return uriPath != null ? uriPath : file.getName();
    }

    private @Nullable URL synthesizeMicronautServiceResource(String serviceType) {
        String marker = "/" + META_INF_MICRONAUT_PREFIX + serviceType + "/";
        Set<String> classNames = new LinkedHashSet<>();
        for (JavaFileObject file : files) {
            String path = file.toUri() != null ? file.toUri().getPath() : file.getName();
            if (path == null) {
                continue;
            }
            int idx = path.indexOf(marker);
            if (idx >= 0) {
                String entry = path.substring(idx + marker.length());
                if (!entry.isEmpty() && entry.indexOf('/') < 0) {
                    classNames.add(entry);
                }
            }
        }
        if (classNames.isEmpty()) {
            return null;
        }
        byte[] content = (String.join("\n", classNames) + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            return URL.of(URI.create("mem:///CLASS_OUTPUT/" + META_INF_SERVICES_PREFIX + serviceType), new URLStreamHandler() {
                @Override
                protected URLConnection openConnection(URL u) {
                    return new URLConnection(u) {
                        @Override
                        public void connect() {
                            // In-memory stream requires no connection setup
                        }

                        @Override
                        public InputStream getInputStream() {
                            return new ByteArrayInputStream(content);
                        }
                    };
                }
            });
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }
}
