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

import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
