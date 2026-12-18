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
package io.micronaut.typescript.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Filer;
import javax.annotation.processing.FilerException;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.FileObject;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The processors that write their class files to the class output themselves, and what they are refused as the
 * Java compiler refuses it.
 */
class DirectOutputTest {

    private static final String CORE = "io.micronaut.annotation.processing.BeanDefinitionInjectProcessor";

    @TempDir
    Path output;

    @Test
    void theProcessorsOfMicronautsAnnotationProcessingWriteThemselvesAndNoOther() {
        Recording processor = new Recording();
        Set<Path> created = new HashSet<>();

        // a processor of another module of Micronaut, or of anybody else, may count on the round that follows
        assertSame(processor, DirectOutput.of(processor, "io.micronaut.data.processor.SomeProcessor", output, created));
        assertSame(processor, DirectOutput.of(processor, "org.example.Processor", output, created));
        for (String name : List.of("TypeElementVisitorProcessor", "AggregatingTypeElementVisitorProcessor", "PackageElementVisitorProcessor",
            "AggregatingPackageElementVisitorProcessor", "BeanDefinitionInjectProcessor", "MixinVisitorProcessor")) {
            assertFalse(processor == DirectOutput.of(processor, "io.micronaut.annotation.processing." + name, output, created), name);
        }
    }

    @Test
    void aClassAndAResourceAreWrittenToTheOutputAndASourceIsHandedToTheCompiler() throws IOException {
        CompilerFiler compiler = new CompilerFiler();
        Filer filer = filer(compiler, new HashSet<>());

        try (OutputStream out = filer.createClassFile("shop.$Book$Definition").openOutputStream()) {
            out.write(new byte[] {1, 2});
        }
        try (OutputStream out = filer.createResource(StandardLocation.CLASS_OUTPUT, "", "META-INF/micronaut/shop.Book").openOutputStream()) {
            out.write("book".getBytes(StandardCharsets.UTF_8));
        }
        filer.createSourceFile("shop.Generated");
        filer.createResource(StandardLocation.SOURCE_OUTPUT, "", "notes.txt");

        assertEquals(2, Files.size(output.resolve("shop/$Book$Definition.class")));
        assertEquals("book", Files.readString(output.resolve("META-INF/micronaut/shop.Book")));
        assertEquals(List.of("source shop.Generated", "resource SOURCE_OUTPUT notes.txt"), compiler.asked);
    }

    @Test
    void whatTheCompilerRefusesIsRefused() throws IOException {
        Set<Path> created = new HashSet<>();
        Filer filer = filer(new CompilerFiler(), created);
        // the processors of a compilation share what was created: a second one is given another filer
        Filer other = filer(new CompilerFiler(), created);

        filer.createClassFile("shop.Book");
        assertTrue(assertThrows(FilerException.class, () -> filer.createClassFile("shop.Book")).getMessage().contains("shop.Book"));
        assertThrows(FilerException.class, () -> other.createClassFile("shop.Book"));

        filer.createResource(StandardLocation.CLASS_OUTPUT, "", "META-INF/services/shop.Service");
        assertThrows(FilerException.class, () -> other.createResource(StandardLocation.CLASS_OUTPUT, "", "META-INF/services/shop.Service"));
        // a resource of the compilation is not read in it
        assertThrows(FilerException.class, () -> other.getResource(StandardLocation.CLASS_OUTPUT, "", "META-INF/services/shop.Service"));

        // one that an earlier compilation left is read
        Files.createDirectories(output.resolve("META-INF"));
        Files.writeString(output.resolve("META-INF/kept.txt"), "kept");
        assertEquals("kept", filer.getResource(StandardLocation.CLASS_OUTPUT, "", "META-INF/kept.txt").getCharContent(true).toString());

        // and a name that leaves the class output is none of it
        assertThrows(IllegalArgumentException.class, () -> filer.createResource(StandardLocation.CLASS_OUTPUT, "", "../outside.txt"));
        assertThrows(IllegalArgumentException.class, () -> filer.createResource(StandardLocation.CLASS_OUTPUT, "", "META-INF/../../outside.txt"));
        assertThrows(IllegalArgumentException.class, () -> filer.getResource(StandardLocation.CLASS_OUTPUT, "", "../outside.txt"));
        assertFalse(Files.exists(output.resolveSibling("outside.txt")));
    }

    // The filer a processor of Micronaut's annotation processing is given
    private Filer filer(CompilerFiler compiler, Set<Path> created) {
        Recording processor = new Recording();
        DirectOutput.of(processor, CORE, output, created).init(new Environment(compiler));
        return processor.environment().getFiler();
    }

    private static final class Recording extends AbstractProcessor {

        ProcessingEnvironment environment() {
            return processingEnv;
        }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
            return false;
        }
    }

    // The filer of the compiler, which says what it was asked for
    private static final class CompilerFiler implements Filer {
        final List<String> asked = new ArrayList<>();

        @Override
        public JavaFileObject createSourceFile(CharSequence name, Element... originatingElements) {
            asked.add("source " + name);
            return null;
        }

        @Override
        public JavaFileObject createClassFile(CharSequence name, Element... originatingElements) {
            asked.add("class " + name);
            return null;
        }

        @Override
        public FileObject createResource(JavaFileManager.Location location, CharSequence moduleAndPackage, CharSequence relativeName, Element... originatingElements) {
            asked.add("resource " + location + " " + relativeName);
            return null;
        }

        @Override
        public FileObject getResource(JavaFileManager.Location location, CharSequence moduleAndPackage, CharSequence relativeName) throws IOException {
            throw new IOException("no such resource");
        }
    }

    private record Environment(Filer filer) implements ProcessingEnvironment {

        @Override
        public Map<String, String> getOptions() {
            return Map.of();
        }

        @Override
        public Messager getMessager() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Filer getFiler() {
            return filer;
        }

        @Override
        public Elements getElementUtils() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Types getTypeUtils() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SourceVersion getSourceVersion() {
            return SourceVersion.latestSupported();
        }

        @Override
        public Locale getLocale() {
            return Locale.ENGLISH;
        }
    }
}
