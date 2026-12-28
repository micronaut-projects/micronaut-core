/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.core.io.scan;

import io.micronaut.core.io.ResourceLoader;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.NOPLogger;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.ProviderNotFoundException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Loads resources from the classpath.
 *
 * @author James Kleeh
 * @author graemerocher
 * @since 1.0
 */
@NullMarked
public class DefaultClassPathResourceLoader implements ClassPathResourceLoader {

    private final Logger log;
    private final boolean logEnabled;

    private final ClassLoader classLoader;
    @Nullable
    private final String basePath;
    @Nullable
    private final URL baseURL;
    private final Map<String, Boolean> isDirectoryCache = new ConcurrentLinkedHashMap.Builder<String, Boolean>()
        .maximumWeightedCapacity(50).build();
    private final boolean missingPath;
    private final boolean checkBase;

    /**
     * Default constructor.
     *
     * @param classLoader The class loader for loading resources
     */
    public DefaultClassPathResourceLoader(ClassLoader classLoader) {
        this(classLoader, null);
    }

    /**
     * Use when resources should have a standard base path.
     *
     * @param classLoader The class loader for loading resources
     * @param basePath    The path to look for resources under
     */
    public DefaultClassPathResourceLoader(ClassLoader classLoader, @Nullable String basePath) {
        this(classLoader, basePath, false);
    }

    /**
     * Use when resources should have a standard base path.
     *
     * @param classLoader The class loader for loading resources
     * @param basePath    The path to look for resources under
     * @param checkBase   If set to {@code true} an extended check for the base path is performed otherwise paths with relative URLs like {@code ../} are prohibited.
     */
    public DefaultClassPathResourceLoader(ClassLoader classLoader, @Nullable String basePath, boolean checkBase) {
        this(classLoader, basePath, checkBase, true);
    }

    /**
     * Use when resources should have a standard base path.
     *
     * @param classLoader The class loader for loading resources
     * @param basePath    The path to look for resources under
     * @param checkBase   If set to {@code true} an extended check for the base path is performed otherwise paths with relative URLs like {@code ../} are prohibited.
     * @param logEnabled  flag to enable or disable logger
     */
    public DefaultClassPathResourceLoader(ClassLoader classLoader, @Nullable String basePath, boolean checkBase, boolean logEnabled) {

        this.logEnabled = logEnabled;
        log = logEnabled ? LoggerFactory.getLogger(getClass()) : NOPLogger.NOP_LOGGER;

        this.classLoader = classLoader;
        this.basePath = normalize(basePath);
        this.baseURL = checkBase && basePath != null ? classLoader.getResource(normalize(basePath)) : null;
        this.missingPath = checkBase && basePath != null && baseURL == null;
        this.checkBase = checkBase;
    }

    @Override
    public void reportResourceDuplicates(String resourceName, URL chosen, List<URL> duplicates) {
        if (log.isWarnEnabled()) {
            log.warn("Duplicate resource '{}' found on the classpath. Using: {}. Duplicates: {}", resourceName, chosen, duplicates);
        }
    }

    /**
     * Obtains a resource as a stream.
     *
     * @param path The path
     * @return An optional resource
     */
    @Override
    public Optional<InputStream> getResourceAsStream(String path) {
        if (missingPath) {
            return Optional.empty();
        } else if (isProhibitedRelativePath(path)) {
            return Optional.empty();
        }

        URL url = classLoader.getResource(prefixPath(path));
        if (url == null) {
            // Nothing below can turn this into a hit: the fallback re-runs the identical
            // classLoader.getResource(prefixPath(path)), and so does the isDirectory() check inside
            // it, so a miss used to scan the whole classpath three times. Startup probes for
            // configuration files that are usually absent, so the miss is the common case.
            return Optional.empty();
        }
        if (!isWithinBaseDirectory(url, path)) {
            return Optional.empty();
        }
        if (startsWithBase(url)) {
            try {
                URI uri = url.toURI();
                if (uri.getScheme().equals("jar")) {
                    if (url.toExternalForm().endsWith("/")) {
                        // a directory, do not read it: the root of a nested jar can have the whole jar as content
                        return Optional.empty();
                    }
                    return readJarEntry(prefixPath(path), url);
                } else if (uri.getScheme().equals("file")) {
                    Path pathObject = Paths.get(uri);
                    if (Files.isDirectory(pathObject)) {
                        return Optional.empty();
                    }
                    return Optional.of(Files.newInputStream(pathObject));
                }
            } catch (URISyntaxException | IOException | ProviderNotFoundException e) {
                log.debug("Error establishing whether path is a directory: {}", e.getMessage(), e);
            }
        }
        // fallback to less sophisticated approach
        if (path.indexOf('.') == -1) {
            return Optional.empty();
        }
        final URL u = getResource(path).orElse(null);
        if (u != null) {
            try {
                return Optional.of(u.openStream());
            } catch (IOException e) {
                // fallback to empty
            }
        }
        return Optional.empty();
    }

    /**
     * Reads an entry of a jar through the connection of its URL. The protocol handler of the class loader finds an
     * entry of a nested jar, and closes the jar with the stream if it opened the jar for this connection. The jar is
     * not closed here, because a class loader can return the one that it reads its classes from.
     *
     * <p>Some class loaders name an entry below a directory of a jar
     * {@code jar:file:/app.war!/WEB-INF/classes!/entry}. If the protocol handler does not support that, this reads
     * {@code jar:file:/app.war!/WEB-INF/classes/entry}.</p>
     *
     * @param name The name of the resource, with the base path
     * @param url  The URL the class loader resolved for the name
     * @return The content of the entry, or empty if it is a directory
     * @throws IOException If the entry cannot be read
     */
    private Optional<InputStream> readJarEntry(String name, URL url) throws IOException {
        try {
            return readJarEntry(name, url, url);
        } catch (IOException e) {
            String location = url.toExternalForm();
            int entry = location.indexOf("!/") + 2;
            if (entry == 1 || location.indexOf("!/", entry) == -1) {
                throw e;
            }
            String entryName = location.substring(entry).replace("!/", "/").replaceAll("/{2,}", "/");
            return readJarEntry(name, url, URI.create(location.substring(0, entry) + entryName).toURL());
        }
    }

    private Optional<InputStream> readJarEntry(String name, URL resolved, URL readable) throws IOException {
        URLConnection connection = readable.openConnection();
        // do not keep the jar open in the cache of the jar protocol handler, closing the stream closes the jar
        connection.setUseCaches(false);
        byte[] content;
        try (InputStream input = connection.getInputStream()) {
            content = input.readAllBytes();
        }
        // a directory of a jar has no content, but another kind of connection can answer with a list of its files
        if ((content.length == 0 || !(connection instanceof JarURLConnection)) && isDirectoryOfJar(name, resolved)) {
            return Optional.empty();
        }
        return Optional.of(new ByteArrayInputStream(content));
    }

    /**
     * Whether an entry of a jar is a directory. A class loader finds a name with a trailing slash only if it is a
     * directory. It can find a directory in another jar than a file with the same name, so the URLs are compared.
     *
     * @param name The name of the resource, with the base path
     * @param url  The URL the class loader resolved for the name
     * @return True if the entry is a directory
     */
    private boolean isDirectoryOfJar(String name, URL url) {
        String location = url.toExternalForm();
        if (location.endsWith("/")) {
            // the name has the slash, or the class loader adds it, as the JDK does for a multi-release jar
            return true;
        }
        URL directory = classLoader.getResource(name + "/");
        return directory != null && directory.toExternalForm().equals(location + "/");
    }

    /**
     * Whether a resource of a directory on the class path stays, once symbolic links are followed, inside the base
     * directory of that class path entry. A loader with a base path, such as the one serving static resources,
     * must not reach files outside of it through a symbolic link.
     *
     * @param url  The URL the class loader resolved
     * @param path The requested path
     * @return True if the resource is within the base directory, or is not a file of a directory with a base path
     */
    private boolean isWithinBaseDirectory(URL url, String path) {
        if (StringUtils.isEmpty(basePath) || !"file".equals(url.getProtocol())) {
            return true;
        }
        try {
            Path file = Paths.get(url.toURI());
            Path root = file;
            int segments = file.getFileSystem().getPath(prefixPath(path)).normalize().getNameCount();
            for (int i = 0; i < segments && root != null; i++) {
                root = root.getParent();
            }
            if (root == null) {
                return false;
            }
            Path baseDirectory = root.resolve(basePath).toRealPath();
            return file.toRealPath().startsWith(baseDirectory);
        } catch (URISyntaxException | IOException | RuntimeException e) {
            return false;
        }
    }

    private boolean startsWithBase(URL url) {
        if (checkBase) {
            if (baseURL == null) {
                return true;
            } else {
                return url.toExternalForm().startsWith(baseURL.toExternalForm());
            }
        } else {
            return true;
        }
    }

    /**
     * Obtains a resource URL.
     *
     * @param path The path
     * @return An optional resource
     */
    @Override
    public Optional<URL> getResource(String path) {
        if (missingPath) {
            return Optional.empty();
        } else if (isProhibitedRelativePath(path)) {
            return Optional.empty();
        }

        boolean isDirectory = isDirectory(path);

        if (!isDirectory) {
            URL url = classLoader.getResource(prefixPath(path));
            if (url != null && startsWithBase(url) && isWithinBaseDirectory(url, path)) {
                return Optional.of(url);
            }
        }
        return Optional.empty();
    }

    private boolean isProhibitedRelativePath(String path) {
        return !checkBase && path.replace('\\', '/').contains("../");
    }

    /**
     * Obtains a stream of resource URLs.
     *
     * @param path The path
     * @return A resource stream
     */
    @Override
    public Stream<URL> getResources(String path) {
        if (missingPath) {
            return Stream.empty();
        } else if (isProhibitedRelativePath(path)) {
            return Stream.empty();
        }

        Enumeration<URL> all;
        try {
            all = classLoader.getResources(prefixPath(path));
        } catch (IOException e) {
            return Stream.empty();
        }
        Stream.Builder<URL> builder = Stream.builder();
        while (all.hasMoreElements()) {
            URL url = all.nextElement();
            if (startsWithBase(url) && isWithinBaseDirectory(url, path)) {
                builder.accept(url);
            }
        }
        return builder.build();
    }

    /**
     * @return The class loader used to retrieve resources
     */
    @Override
    public ClassLoader getClassLoader() {
        return classLoader;
    }

    /**
     * @param basePath The path to load resources
     * @return The resource loader
     */
    @Override
    public ResourceLoader forBase(String basePath) {
        return forBase(basePath, logEnabled);
    }

    /**
     * Need this method to ability disable Slf4J initizalization.
     *
     * @param basePath   The path to load resources
     * @param logEnabled flag to enable or disable logger
     * @return The resource loader
     */
    public ResourceLoader forBase(String basePath, boolean logEnabled) {
        return new DefaultClassPathResourceLoader(classLoader, basePath, false, logEnabled);
    }

    @SuppressWarnings("MagicNumber")
    private @Nullable String normalize(@Nullable String path) {
        if (path != null) {
            if (path.startsWith("classpath:")) {
                path = path.substring(10);
            }
            if (path.startsWith("/")) {
                path = path.substring(1);
            }
            if (!path.endsWith("/") && StringUtils.isNotEmpty(path)) {
                path = path + "/";
            }
        }
        return path;
    }

    @SuppressWarnings("ConstantConditions")
    private boolean isDirectory(String path) {
        return isDirectoryCache.computeIfAbsent(path, s -> {
            String name = prefixPath(path);
            URL url = classLoader.getResource(name);
            if (url != null) {
                try {
                    URI uri = url.toURI();
                    Path pathObject;
                    if (uri.getScheme().equals("jar")) {
                        return isDirectoryOfJar(name, url);
                    } else if ("jrt".equals(uri.getScheme())) {
                        FileSystem fileSystem = null;
                        try {
                            fileSystem = FileSystems.getFileSystem(URI.create("jrt:/"));
                        } catch (FileSystemNotFoundException e) {
                            //no-op
                        }
                        if (fileSystem == null || !fileSystem.isOpen()) {
                            fileSystem = FileSystems.newFileSystem(uri, Collections.emptyMap(), classLoader);
                        }

                        pathObject = fileSystem.getPath(path);
                        return pathObject == null || Files.isDirectory(pathObject);
                    } else if (uri.getScheme().equals("file")) {
                        pathObject = Paths.get(uri);
                        return pathObject == null || Files.isDirectory(pathObject);
                    }
                } catch (URISyntaxException | IOException | ProviderNotFoundException e) {
                    log.debug("Error establishing whether path is a directory: {}", e.getMessage(), e);
                }
            }
            return path.indexOf('.') == -1; // fallback to less sophisticated approach
        });
    }

    @SuppressWarnings("MagicNumber")
    private String prefixPath(String path) {
        if (path.startsWith("classpath:")) {
            path = path.substring(10);
        }
        if (basePath != null) {
            if (path.startsWith("/")) {
                return basePath + path.substring(1);
            }
            return basePath + path;
        }
        return path;
    }

}
