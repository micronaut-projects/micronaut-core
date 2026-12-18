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
package io.micronaut.python.compiler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class JavaFileObjectClassLoaderTest {

    @Test
    void synthesizedServiceDescriptorIsReturnedOnce() throws Exception {
        String serviceType = "example.GeneratedService";
        JavaFileObject entry = new SimpleJavaFileObject(
            URI.create("mem:///CLASS_OUTPUT/META-INF/micronaut/" + serviceType + "/example.Impl"),
            JavaFileObject.Kind.OTHER
        ) {
            @Override
            public InputStream openInputStream() {
                return new ByteArrayInputStream(new byte[0]);
            }
        };

        ClassLoader emptyParent = new ClassLoader(null) { };
        JavaFileObjectClassLoader classLoader = new JavaFileObjectClassLoader(List.of(entry), emptyParent);
        List<URL> resources = Collections.list(classLoader.getResources("META-INF/services/" + serviceType));

        assertEquals(1, resources.size());
        try (InputStream in = resources.getFirst().openStream()) {
            assertEquals("example.Impl\n", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void respectsPathBoundariesAndMergesParentResourcesAndCloses() throws Exception {
        JavaFileObject decoyClass = inMemoryFile(
            "mem:///CLASS_OUTPUT/example/OtherFoo.class",
            new byte[] {1}
        );
        JavaFileObject decoyResource = inMemoryFile(
            "mem:///CLASS_OUTPUT/otherconfig.txt",
            "other".getBytes(StandardCharsets.UTF_8)
        );
        JavaFileObject nestedResource = inMemoryFile(
            "mem:///CLASS_OUTPUT/nested/config.txt",
            "nested".getBytes(StandardCharsets.UTF_8)
        );
        JavaFileObject localResource = inMemoryFile(
            "mem:///CLASS_OUTPUT/config.txt",
            "local".getBytes(StandardCharsets.UTF_8)
        );
        JavaFileObject serviceEntry = inMemoryFile(
            "mem:///CLASS_OUTPUT/META-INF/micronaut/example.Service/example.Impl",
            new byte[0]
        );
        JavaFileObject otherServiceEntry = inMemoryFile(
            "mem:///CLASS_OUTPUT/META-INF/micronaut/example.ServiceOther/example.Other",
            new byte[0]
        );
        URL parentUrl = URI.create("https://example.test/config.txt").toURL();
        ClassLoader parent = new ClassLoader(null) {
            @Override
            public Enumeration<URL> getResources(String name) {
                return "config.txt".equals(name)
                    ? Collections.enumeration(List.of(parentUrl))
                    : Collections.emptyEnumeration();
            }
        };

        JavaFileObjectClassLoader classLoader = new JavaFileObjectClassLoader(
            List.of(decoyClass, decoyResource, nestedResource, localResource, serviceEntry, otherServiceEntry),
            parent
        );
        assertThrows(ClassNotFoundException.class, () -> classLoader.loadClass("example.Foo"));
        List<URL> resources = Collections.list(classLoader.getResources("config.txt"));
        assertEquals(2, resources.size());
        assertEquals("mem:/CLASS_OUTPUT/config.txt", resources.getFirst().toString());
        assertEquals(parentUrl, resources.get(1));

        List<URL> serviceEntries = Collections.list(classLoader.getResources("META-INF/micronaut/example.Service"));
        assertEquals(1, serviceEntries.size());
        assertEquals("mem:/CLASS_OUTPUT/META-INF/micronaut/example.Service/example.Impl", serviceEntries.getFirst().toString());

        classLoader.close();
        assertNull(classLoader.getResource("config.txt"));
    }

    @Test
    void closesTheParentItOwnsAndLeavesASuppliedParentOpen(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("runtime.txt"), "runtime");
        URL[] urls = {directory.toUri().toURL()};
        try (URLClassLoader supplied = new URLClassLoader(urls, null)) {
            new JavaFileObjectClassLoader(List.of(), supplied).close();
            assertNotNull(supplied.getResource("runtime.txt"), "a parent the caller supplied stays open");
        }
        URLClassLoader owned = new URLClassLoader(urls, null);
        new JavaFileObjectClassLoader(List.of(), owned, owned).close();
        assertNull(owned.getResource("runtime.txt"), "a parent created for the class loader is closed with it");
    }

    @Test
    void closingTheInMemoryClassLoaderClosesTheRuntimeClassLoaderTheCompilerCreated(@TempDir Path directory) throws Exception {
        Path runtime = Files.createDirectories(directory.resolve("runtime"));
        Files.writeString(runtime.resolve("runtime.txt"), "runtime");
        ClassLoader classLoader = PyronautCompiler.builder()
            .pythonCode("""
                class Plain:
                    pass
                """)
            .runtimeClasspath(List.of(runtime.toFile()))
            .build()
            .buildClassLoader();
        URLClassLoader runtimeClassLoader = assertInstanceOf(URLClassLoader.class, classLoader.getParent());
        assertNotNull(runtimeClassLoader.getResource("runtime.txt"));

        assertInstanceOf(AutoCloseable.class, classLoader).close();

        assertNull(runtimeClassLoader.getResource("runtime.txt"), "the JAR files and directories it opened are released");
    }

    private static JavaFileObject inMemoryFile(String uri, byte[] bytes) {
        return new SimpleJavaFileObject(URI.create(uri), JavaFileObject.Kind.OTHER) {
            @Override
            public InputStream openInputStream() {
                return new ByteArrayInputStream(bytes);
            }
        };
    }
}
