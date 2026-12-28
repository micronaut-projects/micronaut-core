package io.micronaut.core.io.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reading resources out of a jar, which is served by the connection of the entry rather than by a zip file system.
 */
class DefaultClassPathResourceLoaderJarTest {

    @TempDir
    Path tempDir;

    @Test
    void readsAnEntryOfAJar() throws IOException {
        try (URLClassLoader classLoader = jarClassLoader()) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader);

            Optional<InputStream> stream = loader.getResourceAsStream("conf/app.properties");

            assertTrue(stream.isPresent());
            try (InputStream input = stream.get()) {
                assertEquals("name=test", new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertTrue(loader.getResource("conf/app.properties").isPresent());
        }
    }

    @Test
    void readsAnEntryOfAJarUnderABasePath() throws IOException {
        try (URLClassLoader classLoader = jarClassLoader()) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader, "conf");

            Optional<InputStream> stream = loader.getResourceAsStream("app.properties");

            assertTrue(stream.isPresent());
            try (InputStream input = stream.get()) {
                assertEquals("name=test", new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    void doesNotReadADirectoryOfAJarAsAStream() throws IOException {
        try (URLClassLoader classLoader = jarClassLoader()) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader);

            assertFalse(loader.getResourceAsStream("conf").isPresent());
        }
    }

    @Test
    void doesNotResolveADirectoryOfAJarUnderABasePath() throws IOException {
        try (URLClassLoader classLoader = staticJarClassLoader()) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader, "public");

            assertFalse(loader.getResource("docs").isPresent());
            assertFalse(loader.getResource("docs/").isPresent());
            assertTrue(loader.getResource("docs/index.html").isPresent());
            assertTrue(loader.getResource("site.css").isPresent());
        }
    }

    @Test
    void doesNotResolveADirectoryOfAJar() throws IOException {
        try (URLClassLoader classLoader = staticJarClassLoader()) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader);

            assertFalse(loader.getResource("conf").isPresent());
            assertFalse(loader.getResource("public/docs").isPresent());
            assertTrue(loader.getResource("public/docs/index.html").isPresent());
        }
    }

    @Test
    void answersEmptyForAMissingEntry() throws IOException {
        try (URLClassLoader classLoader = jarClassLoader()) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader);

            assertFalse(loader.getResourceAsStream("conf/missing.properties").isPresent());
        }
    }

    @Test
    void readsTheEntryUnderTheBasePathBelowADirectoryOfAJar() throws IOException {
        try (URLClassLoader classLoader = nestedClassLoader("BOOT-INF/classes")) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader, "public");

            try (InputStream input = loader.getResourceAsStream("index.html").orElseThrow()) {
                assertEquals("nested public", new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertTrue(loader.getResource("index.html").isPresent());
            assertFalse(loader.getResource("docs").isPresent());
            assertFalse(loader.getResourceAsStream("docs").isPresent());
        }
    }

    @Test
    void doesNotCloseAFileSystemOfOtherCode() throws IOException {
        try (URLClassLoader classLoader = nestedClassLoader("BOOT-INF/classes")) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader, "public");

            URI jar = URI.create("jar:" + tempDir.resolve("nested.jar").toUri());
            try (FileSystem fileSystem = FileSystems.newFileSystem(jar, Map.of())) {
                assertTrue(loader.getResourceAsStream("index.html").isPresent());
                assertTrue(loader.getResource("index.html").isPresent());

                assertTrue(fileSystem.isOpen());
            }
        }
    }

    @Test
    void readsAnEntryBelowADirectoryOfAJarThatEndsInASlash() throws IOException {
        try (URLClassLoader classLoader = nestedClassLoader("BOOT-INF/classes/")) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader, "public");

            try (InputStream input = loader.getResourceAsStream("index.html").orElseThrow()) {
                assertEquals("nested public", new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    void readsThroughAConnectionThatIsNotAJarConnection() throws IOException {
        URLStreamHandler handler = new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
                return new URLConnection(url) {
                    @Override
                    public void connect() {
                        // nothing to connect to
                    }

                    @Override
                    public InputStream getInputStream() {
                        return new ByteArrayInputStream("license".getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        };
        DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(
            classLoader(handler, "jar:file:/app.jar!/lib/x.jar!/", Set.of("LICENSE", "docs", "docs/")));

        assertTrue(loader.getResource("LICENSE").isPresent());
        assertFalse(loader.getResource("docs").isPresent());
        try (InputStream input = loader.getResourceAsStream("LICENSE").orElseThrow()) {
            assertEquals("license", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertFalse(loader.getResourceAsStream("docs").isPresent());
    }

    @Test
    void doesNotResolveADirectoryOfAMultiReleaseJar() throws IOException {
        Path jar = tempDir.resolve("multi-release.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MULTI_RELEASE, "true");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            out.putNextEntry(new ZipEntry("public/docs/"));
            out.closeEntry();
        }
        try (URLClassLoader classLoader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader, "public");

            assertFalse(loader.getResource("docs").isPresent());
            assertFalse(loader.getResourceAsStream("docs").isPresent());
        }
    }

    @Test
    void doesNotReadTheRootOfAJar() throws IOException {
        URLStreamHandler handler = new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
                throw new AssertionError("Opened " + url);
            }
        };
        DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(
            classLoader(handler, "jar:file:/app.jar!/lib/x.jar!/", Set.of("")));

        assertFalse(loader.getResourceAsStream("").isPresent());
        assertFalse(loader.getResource("").isPresent());
    }

    @Test
    void doesNotCloseAJarThatTheClassLoaderKeepsOpen() throws IOException {
        jarClassLoader().close();
        try (JarFile shared = new JarFile(tempDir.resolve("resources.jar").toFile())) {
            URLStreamHandler handler = new URLStreamHandler() {
                @Override
                protected URLConnection openConnection(URL url) throws IOException {
                    return new JarURLConnection(url) {
                        @Override
                        public void connect() {
                            // the jar is already open
                        }

                        @Override
                        public JarFile getJarFile() {
                            return shared;
                        }

                        @Override
                        public InputStream getInputStream() throws IOException {
                            return shared.getInputStream(getJarEntry());
                        }
                    };
                }
            };
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(
                classLoader(handler, "jar:file:/resources.jar!/", Set.of("conf", "conf/", "conf/app.properties")));

            assertTrue(loader.getResourceAsStream("conf/app.properties").isPresent());
            assertTrue(loader.getResource("conf/app.properties").isPresent());
            assertFalse(loader.getResourceAsStream("conf").isPresent());
            assertFalse(loader.getResource("conf").isPresent());

            // throws an exception if the jar is closed
            assertNotNull(shared.getEntry("conf/app.properties"));
        }
    }

    @Test
    void resolvesAFileWithTheNameOfADirectoryInALaterJar() throws IOException {
        Path first = tempDir.resolve("first.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(first))) {
            zip.putNextEntry(new ZipEntry("conf"));
            zip.closeEntry();
        }
        jarClassLoader().close();
        URL[] urls = {first.toUri().toURL(), tempDir.resolve("resources.jar").toUri().toURL()};
        try (URLClassLoader classLoader = new URLClassLoader(urls, null)) {
            DefaultClassPathResourceLoader loader = new DefaultClassPathResourceLoader(classLoader);

            assertTrue(loader.getResource("conf").isPresent());
            assertTrue(loader.getResourceAsStream("conf").isPresent());
        }
    }

    private static ClassLoader classLoader(URLStreamHandler handler, String location, Set<String> names) {
        return new ClassLoader(null) {
            @Override
            protected URL findResource(String name) {
                if (!names.contains(name)) {
                    return null;
                }
                try {
                    return URL.of(URI.create(location + name), handler);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }

    /**
     * @param prefix The directory of the jar that has the resources, as the class loader names it
     * @return A class loader that names its resources {@code jar:file:/nested.jar!/prefix!/entry}
     */
    private URLClassLoader nestedClassLoader(String prefix) throws IOException {
        Path jar = tempDir.resolve("nested.jar");
        Map<String, String> files = Map.of(
            "index.html", "root",
            "BOOT-INF/classes/index.html", "nested root",
            "BOOT-INF/classes/public/index.html", "nested public");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String directory : List.of("BOOT-INF/classes/public/", "BOOT-INF/classes/public/docs/")) {
                zip.putNextEntry(new ZipEntry(directory));
                zip.closeEntry();
            }
            for (Map.Entry<String, String> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return new URLClassLoader(new URL[]{jar.toUri().toURL()}, null) {
            @Override
            public URL getResource(String name) {
                if (super.getResource("BOOT-INF/classes/" + name) == null) {
                    return null;
                }
                try {
                    return URI.create("jar:" + jar.toUri() + "!/" + prefix + "!/" + name).toURL();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }

    private URLClassLoader jarClassLoader() throws IOException {
        Path jar = tempDir.resolve("resources.jar");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String directory : List.of("META-INF/", "conf/")) {
                zip.putNextEntry(new ZipEntry(directory));
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("conf/app.properties"));
            zip.write("name=test".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return new URLClassLoader(new URL[]{jar.toUri().toURL()}, null);
    }

    private URLClassLoader staticJarClassLoader() throws IOException {
        Path jar = tempDir.resolve("static.jar");
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String directory : List.of("META-INF/", "conf/", "public/", "public/docs/")) {
                zip.putNextEntry(new ZipEntry(directory));
                zip.closeEntry();
            }
            for (String file : List.of("public/site.css", "public/docs/index.html")) {
                zip.putNextEntry(new ZipEntry(file));
                zip.write(file.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return new URLClassLoader(new URL[]{jar.toUri().toURL()}, null);
    }
}
