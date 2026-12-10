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

import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class InMemoryJavaFileManagerTest {

    @Test
    void inputLookupsPreserveWrittenBytesAndUpdateLastModified() throws Exception {
        try (StandardJavaFileManager delegate = ToolProvider.getSystemJavaCompiler()
                .getStandardFileManager(new DiagnosticCollector<>(), null, null);
             InMemoryJavaFileManager fileManager = new InMemoryJavaFileManager(delegate)) {
            byte[] classBytes = new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE};
            JavaFileObject classOutput = fileManager.getJavaFileForOutput(
                StandardLocation.CLASS_OUTPUT,
                "example.GeneratedBean",
                JavaFileObject.Kind.CLASS,
                null
            );
            try (OutputStream out = classOutput.openOutputStream()) {
                out.write(classBytes);
            }
            assertTrue(classOutput.getLastModified() > 0L);

            JavaFileObject classInput = fileManager.getJavaFileForInput(
                StandardLocation.CLASS_OUTPUT,
                "example.GeneratedBean",
                JavaFileObject.Kind.CLASS
            );
            assertNotNull(classInput);
            try (InputStream in = classInput.openInputStream()) {
                assertArrayEquals(classBytes, in.readAllBytes());
            }

            FileObject resourceOutput = fileManager.getFileForOutput(
                StandardLocation.CLASS_OUTPUT,
                "",
                "META-INF/example.txt",
                null
            );
            try (OutputStream out = resourceOutput.openOutputStream()) {
                out.write("hello".getBytes(StandardCharsets.UTF_8));
            }
            assertTrue(resourceOutput.getLastModified() > 0L);

            FileObject resourceInput = fileManager.getFileForInput(
                StandardLocation.CLASS_OUTPUT,
                "",
                "META-INF/example.txt"
            );
            assertNotNull(resourceInput);
            assertEquals("hello", resourceInput.getCharContent(false).toString());
        }
    }
}
