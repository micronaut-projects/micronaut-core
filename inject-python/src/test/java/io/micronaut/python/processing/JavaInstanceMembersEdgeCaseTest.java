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

import io.micronaut.python.compiler.PyronautCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class JavaInstanceMembersEdgeCaseTest {

    @Test
    void suspendReturnTypeBoundedBooleanGetterAndLoggingPackageJavaTypeAreHonored(@TempDir Path tempDir) throws Exception {
        Path javaSrc = tempDir.resolve("java");
        Path pythonSrc = tempDir.resolve("python");
        Path outDir = tempDir.resolve("out");
        Files.createDirectories(javaSrc.resolve("kotlin/coroutines"));
        Files.createDirectories(javaSrc.resolve("logging/api"));
        Files.createDirectories(javaSrc.resolve("example"));
        Files.createDirectories(pythonSrc);
        Files.createDirectories(outDir);

        Files.writeString(javaSrc.resolve("kotlin/coroutines/Continuation.java"), """
            package kotlin.coroutines;
            public interface Continuation<T> {}
            """);
        Files.writeString(javaSrc.resolve("logging/api/Marker.java"), """
            package logging.api;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            @Retention(RetentionPolicy.RUNTIME)
            public @interface Marker {}
            """);
        Files.writeString(javaSrc.resolve("example/ResultDto.java"), """
            package example;
            public class ResultDto {
                public String getDisplayName() { return "ok"; }
            }
            """);
        Files.writeString(javaSrc.resolve("example/SuspendService.java"), """
            package example;
            import kotlin.coroutines.Continuation;
            public interface SuspendService {
                Object load(Continuation<? super ResultDto> cont);
                <T extends Boolean> T isReady();
            }
            """);
        Files.writeString(pythonSrc.resolve("app.py"), """
            import java
            from example import SuspendService

            Marker = java.type("logging.api.Marker")


            @Marker
            class Consumer:
                def use(self, service: SuspendService) -> None:
                    pass
            """);

        PyronautCompiler.builder()
            .javaSrc(javaSrc.toString())
            .pythonSrc(pythonSrc.toString())
            .targetDir(outDir.toFile())
            .build()
            .compile();

        String membersTsv = Files.readString(outDir.resolve("META-INF/pyronaut/java-instance-members.tsv"));
        assertTrue(membersTsv.contains("example.SuspendService\tready\tisReady\tproperty"),
            "Expected bounded Boolean getter property in:\n" + membersTsv);
        assertTrue(membersTsv.contains("example.ResultDto\tdisplay_name\tgetDisplayName\tproperty"),
            "Expected suspend method logical return type ResultDto in:\n" + membersTsv);

        Path consumerClass = outDir.resolve("python/Consumer.class");
        assertTrue(Files.isRegularFile(consumerClass), "Expected generated Consumer.class");
        Path manifest;
        try (var stream = Files.list(outDir.resolve("META-INF/GRAALPY-VFS/micronaut-application/src"))) {
            manifest = stream
                .filter(p -> p.getFileName().toString().startsWith("__micronaut_java_imports_"))
                .findFirst()
                .orElseThrow();
        }
        String manifestContent = Files.readString(manifest);
        assertTrue(manifestContent.contains("logging.api.Marker"),
            "Expected explicit java.type(\"logging.api.Marker\") annotation in manifest:\n" + manifestContent);
    }
}
