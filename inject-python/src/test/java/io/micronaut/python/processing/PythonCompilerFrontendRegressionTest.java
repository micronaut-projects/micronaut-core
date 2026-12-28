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

import io.micronaut.aop.InterceptorBinding;
import io.micronaut.aop.InterceptorKind;
import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.python.compiler.PyronautCompiler;
import io.micronaut.python.processing.element.PythonMethodElement;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.FunctionDef;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PythonCompilerFrontendRegressionTest {

    @Test
    void staticScriptsReturnsEmptyWhenPlannerIsInactive() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment env = parser.parse("""
            def helper() -> str:
                return "ok"
            """)) {
            assertNotNull(env);
            assertTrue(parser.staticScripts().isEmpty());
            parser.resetCompilationState();
            assertTrue(parser.staticScripts().isEmpty());
        }
    }

    @Test
    void exclusionsExcludeDollarSeparatedNestedClassesUnderPrivateHelper() {
        ClassDef outer = new ClassDef("_Internal", "demo", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, false, List.of(), null);
        ClassDef dollarInner = new ClassDef("_Internal$Inner", "demo", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, false, List.of(), null);
        ClassDef publicClass = new ClassDef("PublicService", "demo", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, false, List.of(), null);

        Map<String, ClassDef> classes = new LinkedHashMap<>();
        classes.put(outer.qualifiedName(), outer);
        classes.put(dollarInner.qualifiedName(), dollarInner);
        classes.put(publicClass.qualifiedName(), publicClass);

        Map<String, ClassDef> retained = PythonClassExclusions.retain(classes, null);
        assertFalse(retained.containsKey("demo._Internal"));
        assertFalse(retained.containsKey("demo._Internal$Inner"));
        assertTrue(retained.containsKey("demo.PublicService"));
    }

    @Test
    void exclusionsDoNotTreatNestedDollarClassAsPrivateHelperCandidate() {
        ClassDef outer = new ClassDef("Public", "demo", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, false, List.of(), null);
        ClassDef innerStartingWithUnderscore = new ClassDef("Public$_Nested", "demo", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, false, List.of(), null);

        Map<String, ClassDef> classes = new LinkedHashMap<>();
        classes.put(outer.qualifiedName(), outer);
        classes.put(innerStartingWithUnderscore.qualifiedName(), innerStartingWithUnderscore);

        Map<String, ClassDef> retained = PythonClassExclusions.retain(classes, null);
        assertTrue(retained.containsKey("demo.Public$_Nested"));
    }

    @Test
    void visitorContextFiltersClassElementsByStereotypeAndSupportsWildcard() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment env = parser.parse("""
                def micronaut_annotation(name):
                    return lambda func: func

                @micronaut_annotation("demo.CustomTag")
                def CustomTag(cls):
                    return cls

                @CustomTag
                class TaggedBean:
                    pass

                class PlainClass:
                    pass
                """, "demo");
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(env)) {

            ClassElement[] taggedOnly = processingEnvironment.visitorContext()
                .getClassElements("demo", "demo.CustomTag");
            assertEquals(1, taggedOnly.length);
            assertEquals("TaggedBean", taggedOnly[0].getSimpleName());

            ClassElement[] wildcard = processingEnvironment.visitorContext()
                .getClassElements("demo", "*");
            assertEquals(2, wildcard.length);

            assertEquals(0, processingEnvironment.visitorContext().getClassElements("demo", "demo.MissingTag").length);
        }
    }

    @Test
    void constructorCopyPreservesTypeAndAlignsInjectedArgumentsByName() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment env = parser.parse("""
                def micronaut_annotation(name):
                    return lambda func: func

                @micronaut_annotation("jakarta.inject.Inject")
                def Inject(*args, **kwargs):
                    return lambda func: func

                import dataclasses
                from dataclasses import dataclass as data

                @dataclasses.dataclass
                class DemoConfig:
                    name: str
                    count: int = 5

                @data
                class AliasedConfig:
                    name: str

                class MixedBean:
                    def __init__(self, ctx: str = Inject(), port: int = 8080, required: str = ""):
                        self.port = port
                        self.required = required
                """);
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(env)) {

            ClassElement config = processingEnvironment.classes().get("DemoConfig");
            config.annotate(ConfigurationReader.class);
            ConstructorElement configCtor = assertInstanceOf(
                ConstructorElement.class,
                config.getPrimaryConstructor().orElseThrow()
            );
            assertInstanceOf(ConstructorElement.class, configCtor.withAnnotationMetadata(AnnotationMetadata.EMPTY_METADATA));
            MethodElement withOwner = configCtor.withNewOwningType(config);
            assertInstanceOf(ConstructorElement.class, withOwner);
            // a data class read as configuration is injected through its constructor, however the decorator is spelled
            assertTrue(configCtor.hasDeclaredAnnotation(ConfigurationInject.class));
            assertTrue(withOwner.hasDeclaredAnnotation(ConfigurationInject.class));

            ClassElement aliased = processingEnvironment.classes().get("AliasedConfig");
            aliased.annotate(ConfigurationReader.class);
            assertTrue(aliased.getPrimaryConstructor().orElseThrow().hasDeclaredAnnotation(ConfigurationInject.class));

            ClassElement mixed = processingEnvironment.classes().get("MixedBean");
            ConstructorElement mixedCtor = assertInstanceOf(
                ConstructorElement.class,
                mixed.getPrimaryConstructor().orElseThrow()
            );
            ParameterElement[] params = mixedCtor.getParameters();
            assertEquals(2, params.length);
            assertEquals("port", params[0].getName());
            assertTrue(params[0].isNullable());
            assertEquals("required", params[1].getName());
            assertTrue(params[1].isNullable());
        }
    }

    @Test
    void compilesIntroductionDecoratorWithInterceptorType(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/demo"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Files.writeString(python.resolve("intro.py"), """
            from abc import ABC, abstractmethod
            from micronaut.aop import Introduction
            from micronaut.context.annotation import Type
            from jakarta.inject import Singleton

            class MyImpl:
                pass

            @Introduction
            @Type(MyImpl)
            def MyIntro(cls):
                return cls

            @MyIntro
            @Singleton
            class ClientService(ABC):
                @abstractmethod
                def ping(self) -> str:
                    pass
            """);

        PyronautCompiler.builder()
            .pythonSrc(directory.resolve("python").toString())
            .targetDir(output.toFile())
            .build()
            .compile();

        try (var cl = new java.net.URLClassLoader(new java.net.URL[] {output.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> clientClass = cl.loadClass("demo.ClientService");
            assertNotNull(clientClass);
            AnnotationMetadata metadata = new io.micronaut.context.DefaultBeanDefinitionsProvider()
                .provide(cl)
                .stream()
                .filter(ref -> clientClass.isAssignableFrom(ref.getBeanType()))
                .map(io.micronaut.inject.BeanDefinitionReference::getAnnotationMetadata)
                .findFirst()
                .orElseThrow();
            var binding = metadata.getAnnotationValuesByType(InterceptorBinding.class).stream()
                .filter(v -> "demo.MyIntro".equals(v.stringValue().orElse(null)))
                .findFirst()
                .orElseThrow();
            assertEquals(InterceptorKind.INTRODUCTION, binding.enumValue("kind", InterceptorKind.class).orElseThrow());
            assertEquals("demo.MyImpl", binding.annotationClassValue("interceptorType").orElseThrow().getName());
            assertNotNull(AnnotationUtil.ANN_INTERCEPTOR_BINDING);
        }
    }

    @Test
    void resetReleasesTheGlobalsOfACompilationAndKeepsRetainedTransformsRenderable() {
        PythonAstParser parser = new PythonAstParser();
        try {
            Value bindings = parser.context().getBindings(PythonAstParser.PYTHON);
            Set<String> parserGlobals = Set.copyOf(bindings.getMemberKeys());
            PythonAstParser.TransformResult transformed = parser.transform(null, """
                class Plain:
                    def greet(self) -> str:
                        return "hi"
                """);
            // the environment shares the parser's context, which closing it would close
            PythonEnvironment environment = parser.parse("""
                class Other:
                    pass
                """);
            assertNotNull(environment);
            for (String name : List.of("visitor", "transformer", "runtime_transformer", "callback", "callback_get_class_element")) {
                assertTrue(bindings.hasMember(name), name);
            }

            parser.resetCompilationState();

            assertEquals(parserGlobals, Set.copyOf(bindings.getMemberKeys()));
            // the transform of the finished compilation still renders, with what its functions bound
            assertTrue(transformed.runtimeCode().contains("class Plain"), transformed.runtimeCode());
            assertTrue(transformed.code().contains("class Plain"), transformed.code());
        } finally {
            parser.close();
        }
    }

    @Test
    void returnTypeAnnotationsOfModuleFunctionsOfTheSameNameStayInTheirModule(@TempDir Path directory) throws Exception {
        Path demo = Files.createDirectories(directory.resolve("demo"));
        Files.writeString(demo.resolve("pets.py"), """
            class Pet:
                pass
            """);
        String finder = """
            from demo.pets import Pet

            def Route(value):
                return lambda target: target

            @Route("/pets")
            def find() -> Pet:
                return Pet()
            """;
        Files.writeString(demo.resolve("first.py"), finder);
        Files.writeString(demo.resolve("second.py"), finder);
        List<Source> sources = List.of(
            Source.newBuilder(PythonAstParser.PYTHON, demo.resolve("pets.py").toFile()).build(),
            Source.newBuilder(PythonAstParser.PYTHON, demo.resolve("first.py").toFile()).build(),
            Source.newBuilder(PythonAstParser.PYTHON, demo.resolve("second.py").toFile()).build()
        );
        try (PythonEnvironment env = new PythonAstParser().parse(sources, List.of(directory.toString()), null);
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(env)) {
            ClassElement first = moduleFunctionReturnType(processingEnvironment, "demo.First", "find");
            ClassElement second = moduleFunctionReturnType(processingEnvironment, "demo.Second", "find");
            assertEquals(first.getName(), second.getName());

            first.annotate("demo.Marker");

            assertTrue(moduleFunctionReturnType(processingEnvironment, "demo.First", "find").hasAnnotation("demo.Marker"));
            assertFalse(second.hasAnnotation("demo.Marker"));
            assertFalse(moduleFunctionReturnType(processingEnvironment, "demo.Second", "find").hasAnnotation("demo.Marker"));
        }
    }

    @Test
    void parameterAnnotationsOfOverloadsStayWithTheirOverload() {
        PythonAstParser parser = new PythonAstParser();
        try (PythonEnvironment env = parser.parse("""
                class Finder:
                    def find(self, value: int) -> str:
                        return "int"

                    def find_text(self, value: str) -> str:
                        return "str"
                """);
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(env)) {
            ClassElement finder = processingEnvironment.classes().get("Finder");
            MethodElement byInt = finder.getEnclosedElements(ElementQuery.ALL_METHODS.named("find")).getFirst();
            FunctionDef text = (FunctionDef) finder.getEnclosedElements(ElementQuery.ALL_METHODS.named("find_text")).getFirst().getNativeType();
            // an overload of find taking a str: its parameter is equal to the int overload's, both being named
            // value and declared by functions named find of the same class
            FunctionDef byTextDef = new FunctionDef("find", text.arguments(), text.decorators(), text.returnType())
                .withClassDef(text.declaringClass());
            MethodElement byText = new PythonMethodElement(
                byTextDef,
                processingEnvironment,
                finder,
                finder,
                processingEnvironment.visitorContext().getElementAnnotationMetadataFactory()
            );
            ParameterElement intValue = byInt.getParameters()[0];
            ParameterElement textValue = byText.getParameters()[0];
            assertEquals(intValue.getNativeType(), textValue.getNativeType());

            intValue.annotate("demo.Marker");

            assertTrue(intValue.hasAnnotation("demo.Marker"));
            assertFalse(textValue.hasAnnotation("demo.Marker"));
        }
    }

    private static ClassElement moduleFunctionReturnType(PythonProcessingEnvironment processingEnvironment, String script, String name) {
        ClassElement scriptElement = processingEnvironment.scripts().get(script);
        assertNotNull(scriptElement, () -> script + " in " + processingEnvironment.scripts().keySet());
        return scriptElement.getEnclosedElements(ElementQuery.ALL_METHODS.named(name)).getFirst().getReturnType();
    }

    @Test
    void annotationStubGeneratorHandlesPrimitiveArrayDefaults() {
        assertArrayEquals(new Object[] {1, 2, 3}, PythonAnnotationStubGenerator.arrayElements(new int[] {1, 2, 3}));
        assertArrayEquals(new Object[] {true, false}, PythonAnnotationStubGenerator.arrayElements(new boolean[] {true, false}));
    }
}
