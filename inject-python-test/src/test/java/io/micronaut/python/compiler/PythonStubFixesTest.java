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

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.python.processing.staticcompile.StaticCompilationMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PythonStubFixesTest {

    @Test
    void bridgePreservesConcreteAndWildcardClassParametersOnGenericMethods(@TempDir Path directory) throws Exception {
        Path output = Files.createDirectories(directory.resolve("output"));
        PyronautCompiler.builder()
            .pythonCode("""
                from typing import Any
                from jakarta.inject import Singleton
                from io.micronaut.python.compiler import GenericClassParamBridge

                @Singleton
                class BridgeImpl(GenericClassParamBridge):
                    def inspect(self, tag, any_type, item):
                        return f"{tag.getSimpleName()}:{any_type.getSimpleName()}:{item}"

                    def read(self, target_type) -> Any:
                        return None
                """)
            .targetDir(output.toFile())
            .build()
            .compile();

        String generated;
        try (var paths = Files.walk(output)) {
            generated = Files.readString(
                paths.filter(p -> p.getFileName().toString().equals("BridgeImpl.java")).findFirst().orElseThrow()
            );
        }
        assertTrue(generated.contains("public <M> String inspect(Class<String>"), generated);
        assertTrue(generated.contains("Class<?>"), generated);
        assertTrue(generated.contains("public <T> T read(Class<T>"), generated);
    }

    @Test
    void enumConverterUsesByNameMapAndPythonValueFallback(@TempDir Path directory) throws Exception {
        Path output = Files.createDirectories(directory.resolve("output"));
        PyronautCompiler.builder()
            .pythonCode("""
                from enum import Enum
                from jakarta.inject import Singleton

                class Priority(Enum):
                    LOW = "low-value"
                    HIGH = "high-value"

                @Singleton
                class Consumer:
                    def use(self, priority: Priority) -> str:
                        return priority.name
                """)
            .targetDir(output.toFile())
            .build()
            .compile();

        String converterSource;
        try (var paths = Files.walk(output)) {
            converterSource = Files.readString(
                paths.filter(p -> p.getFileName().toString().equals("PriorityTypeConverter.java")).findFirst().orElseThrow()
            );
        }
        assertTrue(converterSource.contains("private static final Map<String, Priority> BY_NAME = Map.ofEntries("), converterSource);
        assertTrue(converterSource.contains("BY_NAME.get(object.toString())"), converterSource);

        ClassLoader classLoader = new URLClassLoader(
            new URL[] {output.toUri().toURL()},
            Thread.currentThread().getContextClassLoader()
        );
        try (ApplicationContext context = ApplicationContext.run(classLoader)) {
            @SuppressWarnings("unchecked")
            Class<Enum> priorityClass = (Class<Enum>) classLoader.loadClass("python.Priority");
            ConversionService conversionService = context.getConversionService();

            assertEquals(Enum.valueOf(priorityClass, "HIGH"), conversionService.convertRequired("HIGH", priorityClass));
            assertEquals(Enum.valueOf(priorityClass, "HIGH"), conversionService.convertRequired("high-value", priorityClass));
            assertTrue(conversionService.convert("unknown", priorityClass).isEmpty());
        }
    }

    @Test
    void enumConverterMatchesNamesAndValuesInDeclarationOrder(@TempDir Path directory) throws Exception {
        Path output = Files.createDirectories(directory.resolve("output"));
        PyronautCompiler.builder()
            .pythonCode("""
                from enum import Enum
                from jakarta.inject import Singleton

                class Tricky(Enum):
                    FIRST = "SECOND"
                    SECOND = "other"
                    THIRD = "FIRST"

                @Singleton
                class Consumer:
                    def use(self, tricky: Tricky) -> str:
                        return tricky.name
                """)
            .targetDir(output.toFile())
            .build()
            .compile();

        ClassLoader classLoader = new URLClassLoader(
            new URL[] {output.toUri().toURL()},
            Thread.currentThread().getContextClassLoader()
        );
        try (ApplicationContext context = ApplicationContext.run(classLoader)) {
            @SuppressWarnings("unchecked")
            Class<Enum> trickyClass = (Class<Enum>) classLoader.loadClass("python.Tricky");
            ConversionService conversionService = context.getConversionService();

            // the value of FIRST is declared before the name SECOND, so it wins
            assertEquals("FIRST", conversionService.convertRequired("SECOND", trickyClass).name());
            // the name FIRST is declared before the value of THIRD, so it wins
            assertEquals("FIRST", conversionService.convertRequired("FIRST", trickyClass).name());
            assertEquals("SECOND", conversionService.convertRequired("other", trickyClass).name());
            assertEquals("THIRD", conversionService.convertRequired("THIRD", trickyClass).name());
        }
    }

    @Test
    void stubHoistsCtorMetadataArraysAndUsesVolatilePublicationFields(@TempDir Path directory) throws Exception {
        Path output = Files.createDirectories(directory.resolve("output"));
        PyronautCompiler.builder()
            .pythonCode("""
                from dataclasses import dataclass
                from jakarta.inject import Singleton
                from micronaut.core.annotation import Introspected
                from micronaut.context.annotation import Executable

                def default_factor() -> int:
                    return 7

                @Introspected
                @dataclass
                class Config:
                    name: str
                    factor: int = default_factor()

                @Singleton
                class Service:
                    factor: int

                    def __init__(self, factor: int):
                        self.factor = factor

                    @Executable
                    def scale(self, value: int) -> int:
                        return value * self.factor
                """)
            .staticCompilation(StaticCompilationMode.ALL)
            .targetDir(output.toFile())
            .build()
            .compile();

        String configSource;
        try (var paths = Files.walk(output)) {
            configSource = Files.readString(
                paths.filter(p -> p.getFileName().toString().equals("Config.java")).findFirst().orElseThrow()
            );
        }
        assertTrue(configSource.contains("__PYTHON_CTOR_PARAM_NAMES"), configSource);
        assertTrue(configSource.contains("__PYTHON_CTOR_DEFAULTED"), configSource);

        ClassLoader classLoader = new URLClassLoader(
            new URL[] {output.toUri().toURL()},
            Thread.currentThread().getContextClassLoader()
        );
        Class<?> serviceClass = classLoader.loadClass("python.Service");
        Field internalValue = serviceClass.getDeclaredField("graalpyInternalValue");
        assertTrue(Modifier.isVolatile(internalValue.getModifiers()), "Expected graalpyInternalValue to be volatile");
    }

    @Test
    void javaBaseMethodSwitchThrowsOnUnknownAndNullNames(@TempDir Path directory) throws Exception {
        Path output = Files.createDirectories(directory.resolve("output"));
        PyronautCompiler.builder()
            .pythonCode("""
                from jakarta.inject import Singleton
                from java.util import ArrayList

                @Singleton
                class CustomList(ArrayList):
                    def append_item(self, item: str) -> None:
                        super().add(item)
                """)
            .targetDir(output.toFile())
            .build()
            .compile();

        String customListSource;
        try (var paths = Files.walk(output)) {
            customListSource = Files.readString(
                paths.filter(p -> p.getFileName().toString().equals("CustomList.java")).findFirst().orElseThrow()
            );
        }
        assertTrue(customListSource.contains("switch (name)"), customListSource);

        ClassLoader classLoader = new URLClassLoader(
            new URL[] {output.toUri().toURL()},
            Thread.currentThread().getContextClassLoader()
        );
        try (ApplicationContext context = ApplicationContext.run(classLoader)) {
            Class<?> customListClass = classLoader.loadClass("python.CustomList");
            Object instance = context.getBean(customListClass);
            var invoker = customListClass.getMethod("micronautInvokeJavaBaseMethod", String.class, List.class);
            var nullEx = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> invoker.invoke(instance, new Object[] {null, List.of()}));
            assertEquals(IllegalArgumentException.class, nullEx.getCause().getClass());
            var missingEx = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> invoker.invoke(instance, "doesNotExist", List.of()));
            assertEquals(IllegalArgumentException.class, missingEx.getCause().getClass());
        }
    }
}
