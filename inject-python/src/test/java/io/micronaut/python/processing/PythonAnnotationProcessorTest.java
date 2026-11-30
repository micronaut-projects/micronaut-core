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
package io.micronaut.python.processing;

import io.micronaut.python.processing.model.ClassDef;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.io.IOAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PythonAnnotationProcessorTest {

    @Test
    void generatedLauncherLoadsMembersFromItsOwnDirectory(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("__micronaut_members_test.py"), "answer = 42\n__all__ = ['answer']\n");
        try (Context context = Context.newBuilder("python").allowIO(IOAccess.ALL).build()) {
            context.getBindings("python").putMember("launcher_source", PythonAnnotationProcessor.LAUNCHER_SOURCE);
            context.getBindings("python").putMember("launcher_path", directory.resolve("__main__.py").toString());
            assertEquals(42, context.eval("python", """
                namespace = {'__file__': launcher_path}
                exec(launcher_source, namespace)
                namespace['answer']
                """).asInt());
        }
    }

    @Test
    void normalizesWindowsResourcePathSeparators() {
        assertEquals(
            "example/micronaut/forecast_controller.py",
            PythonAnnotationProcessor.normalizeResourcePath("example\\micronaut\\forecast_controller.py")
        );
    }

    @Test
    void normalizesWindowsBytecodeCachePathSeparators() {
        assertEquals(
            "GRAALPY-VFS/micronaut-application/src/example/micronaut/__pycache__/forecast_controller.graalpy253-313.pyc",
            PythonAnnotationProcessor.cacheFilePath(
                "GRAALPY-VFS/micronaut-application/src/example/micronaut/forecast_controller.py",
                "micronaut\\__pycache__\\forecast_controller.graalpy253-313.pyc"
            )
        );
    }

    @Test
    void generatedTypesAreOwnedByTheFileOfTheirSourceAndExcludeClassesLeftOut(@TempDir Path directory) throws IOException {
        Path srcDir = directory.resolve("src");
        Path file = srcDir.resolve("bookshelf").resolve("\u00E9clair.py");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
            class \u00C9clair:
                pass


            class Internal:
                pass


            LIMIT: int = 1
            """);
        PythonAstParser parser = new PythonAstParser();
        List<PythonAstParser.TransformResult> transformed = parser.transform(
            null,
            Source.newBuilder(PythonAstParser.PYTHON, file.toFile()).build()
        );
        PythonAstParser.ParsedModel model = parser.parseModel(
            transformed.stream().map(PythonAstParser.TransformResult::transformedSource).toList(),
            List.of(srcDir.toString()),
            null
        );
        try (PythonEnvironment environment = model.environment()) {
            Map<String, ClassDef> retained = PythonClassExclusions.retain(environment.classes(), "bookshelf.Internal");
            Set<String> excluded = new HashSet<>(environment.classes().keySet());
            excluded.removeAll(retained.keySet());

            Map<String, String> typeSources = PythonAnnotationProcessor.generatedTypeSources(
                transformed,
                model.typeSources(),
                excluded
            );

            // the file as the original source reads it, which is the path incremental compilation keys it by
            String original = transformed.get(0).originalSource().getPath();
            assertEquals(file.toRealPath(), Path.of(original).toRealPath());
            // the parser reports the encoded name: take it after the reported path's own last separator
            String reported = model.typeSources().get("bookshelf.\u00C9clair");
            int separator = Math.max(reported.lastIndexOf('/'), reported.lastIndexOf('\\'));
            assertEquals("%C3%A9clair.py", reported.substring(separator + 1));
            assertEquals(Set.of("bookshelf.Internal"), excluded);
            assertEquals(
                Map.of(
                    "bookshelf.\u00C9clair", original,
                    "bookshelf.\u00C9clairModule", original
                ),
                typeSources
            );
            assertFalse(typeSources.containsKey("bookshelf.Internal"));
        }
    }
}
