package io.micronaut.python.processing;

import java.io.IOException;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Name;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.micronaut.annotation.processing.visitor.JavaNativeElement;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.context.annotation.BeanProperties;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.PropertyElementQuery;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.python.processing.diagnostic.PythonDiagnostic;
import io.micronaut.python.processing.model.ArgumentDef;
import io.micronaut.python.processing.model.ArgumentsDef;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.DecoratorDef;
import io.micronaut.python.processing.model.FunctionDef;
import io.micronaut.python.processing.element.PythonClassElement;
import io.micronaut.python.processing.element.PythonConstructorElement;
import io.micronaut.python.processing.element.PythonEnumElement;
import io.micronaut.python.processing.element.PythonFieldElement;
import io.micronaut.python.processing.element.PythonMethodElement;
import io.micronaut.python.processing.element.PythonParameterElement;
import io.micronaut.python.processing.model.ScriptDef;
import io.micronaut.python.processing.model.SourceSpan;
import io.micronaut.python.processing.model.AttributeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.sourcegen.model.MethodDef;
import jakarta.inject.Named;
import jakarta.inject.Scope;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Source;

public class PythonAstParserTest {

    @Test
    void recognizesWindowsSourceUriWithinWindowsSourceDirectory() {
        assertTrue(PythonAstParser.isWithinSourceDir(
            "C:\\builds\\project\\src\\main\\python",
            "/C:/builds/project/src/main/python/example/micronaut/forecast_controller.py"
        ));
    }

    @Test
    void incrementalProcessorTransformsOnlyAffectedSourcesUnlessAggregationIsRequired(
        @TempDir Path directory
    ) throws Exception {
        Path alphaPath = Files.writeString(directory.resolve("alpha.py"), "answer = 1\n");
        Path betaPath = Files.writeString(directory.resolve("beta.py"), "answer = 2\n");
        Source alpha = Source.newBuilder("python", alphaPath.toFile()).build();
        Source beta = Source.newBuilder("python", betaPath.toFile()).build();
        var processor = new PythonAnnotationProcessor();
        processor.setIncrementalSources(Set.of(alphaPath.toAbsolutePath().normalize().toString()));
        processor.setProcessAggregatingVisitors(false);

        assertEquals(List.of(alpha), processor.selectTransformSources(List.of(alpha, beta)));

        processor.setProcessAggregatingVisitors(true);
        assertEquals(List.of(alpha, beta), processor.selectTransformSources(List.of(alpha, beta)));
    }

    @Test
    void bytecodeCompilerReusesParserContextWithoutOwningIt() {
        PythonAstParser parser = new PythonAstParser();
        try {
            try (var compiler = parser.bytecodeCompiler()) {
                assertTrue(compiler.compile("answer = 42", "/graalpy_vfs/src/example.py").bytes().length > 0);
            }

            try (PythonEnvironment environment = parser.parse("answer = 42")) {
                assertNotNull(environment);
            }
        } finally {
            parser.close();
        }
    }

    @Test
    void processingSessionReusesInitializedContextAcrossCompilations() {
        PythonProcessingSession session = new PythonProcessingSession();
        PythonAstParser first = session.parser(getClass().getClassLoader(), true);
        assertTrue(session.initialized());
        assertNotNull(first.parse("answer = 1"));
        PythonAstParser second = session.parser(getClass().getClassLoader(), true);
        assertSame(first, second);
        assertNotNull(second.parse("answer = 2"));

        session.close();
        assertThrows(
            IllegalStateException.class,
            () -> session.parser(getClass().getClassLoader(), true)
        );
    }

    @Test
    void extractsCallsWithoutEvaluatingSource() {
        PythonAstParser parser = new PythonAstParser();
        try {
            List<PythonCall> calls = parser.extractCalls(Source.create("python", """
                from pyronaut.build import Dependency
                Dependency(group="org.apache.commons", module="commons-lang3", version="3.20.0")
                """));

            PythonCall dependency = calls.stream().filter(call -> call.name().equals("Dependency")).findFirst().orElseThrow();
            assertEquals("org.apache.commons", dependency.keywordArguments().get("group"));
            assertEquals("commons-lang3", dependency.keywordArguments().get("module"));
        } finally {
            parser.close();
        }
    }

    @Test
    void parseFailsOnAnErrorOfTheSourceWhileParseTransformedReportsIt() {
        // an annotation declared in the source, as the processor reads it without a Java visitor context
        String source = """
            @micronaut_annotation("jakarta.inject.Inject")
            def Inject(*args, **kwargs):
                def decorator(func):
                    return func
                return decorator

            def micronaut_annotation(name):
                return lambda func: func

            class Service:
                @staticmethod
                def make(ctx: str = Inject()) -> str:
                    return "x"
            """;
        PythonAstParser parser = new PythonAstParser();
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> parseAndClose(parser, source));
        assertTrue(error.getMessage().contains("[python:injected-parameter]"), error.getMessage());
        assertTrue(error.getMessage().contains("-->"), error.getMessage());
    }

    private static void parseAndClose(PythonAstParser parser, String source) {
        parser.parse(source).close();
    }

    @Test
    void testParse() {
        try (PythonEnvironment environment = buildEnv()) {
            ClassDef myClass = environment.classes().get("MyClass");

            assertNotNull(myClass);
            assertEquals(1, myClass.functions().size());
            assertEquals("f", myClass.functions().get(0).name());

            assertEquals(3, environment.decorators().size());

            assertTrue(environment.decorators().containsKey(Singleton.class.getName()));
            assertTrue(environment.decorators().containsKey(Scope.class.getName()));
            assertTrue(environment.decorators().containsKey(Named.class.getName()));
        }
    }

    @Test
    void parsesModuleLevelAnnotationInvocationsIntoScriptMetadata() {
        try (PythonEnvironment environment = new PythonAstParser().parse("""
            def micronaut_annotation(name):
                return lambda func: func

            @micronaut_annotation("ModuleMarker")
            def ModuleMarker(value):
                return lambda target: target

            @micronaut_annotation("Get")
            def Get(value):
                return lambda target: target

            ModuleMarker("/module")

            @Get("/")
            def root() -> str:
                ModuleMarker("/inside-function")
                return "ok"
            """, "example")) {
            ScriptDef script = environment.scripts().get("example.Unknown");
            assertNotNull(script);
            assertEquals(1, script.decorators().size());
            assertEquals("example.ModuleMarker", script.decorators().getFirst().annotationName());
            assertEquals("/module", script.decorators().getFirst().members().get("value"));
            assertEquals(1, script.functions().size());

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                ClassElement scriptElement = processingEnvironment.scripts().get("example.Unknown");
                assertNotNull(scriptElement);
                assertTrue(scriptElement.hasAnnotation("example.ModuleMarker"));
                assertEquals("/module", scriptElement.stringValue("example.ModuleMarker", "value").orElseThrow());
            }
        }
    }

    @Test
    void parsesImportedMicronautAnnotationsAtModuleLevel() {
        try (PythonEnvironment environment = new PythonAstParser().parse("""
            from micronaut.test.extensions.junit5.annotation import MicronautTest

            MicronautTest()

            value: int = 1

            def test_root(self) -> None:
                pass
            """, "example")) {
            ScriptDef script = environment.scripts().get("example.Unknown");
            assertNotNull(script);
            assertEquals("io.micronaut.test.extensions.junit5.annotation.MicronautTest", script.decorators().getFirst().annotationName());
            assertEquals("test_root", script.functions().getFirst().name());
        }
    }

    @Test
    void testParseIgnoresLocalClassesDeclaredInsideFunctions() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        String sources = """
            class DemoPropertySourceImporterTest:
                def imports_demo_defaults(self):
                    class DemoImportContext:
                        def environment(self):
                            pass
                    return DemoImportContext()
            """;
        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(null, sources);

        try (PythonEnvironment environment = pythonProcessor.parse(sources, "micronaut.docs.config.importer")) {
            assertTrue(environment.classes().containsKey("micronaut.docs.config.importer.DemoPropertySourceImporterTest"));
            assertFalse(environment.classes().containsKey("micronaut.docs.config.importer.DemoImportContext"));
            assertEquals(1, environment.classes().size());
            assertEquals(List.of("DemoPropertySourceImporterTest"), transformResult.allClassNames());
        }
    }

    /**
     * A visitor context resolving the given Java class and nothing else.
     */
    private static VisitorContext visitorContextResolving(Class<?> resolvable) {
        return (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName())
                    && args != null
                    && args.length == 1
                    && resolvable.getName().equals(args[0])) {
                    return Optional.of(ClassElement.of(resolvable));
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );
    }

    @Test
    void testRuntimeTransformKeepsJavaInterfaceBaseOfClassesDefinedInsideFunctions() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContextResolving(java.security.Principal.class), """
            from dataclasses import dataclass
            from java.security import Principal

            class ModulePrincipal(Principal):
                def getName(self) -> str:
                    return "module"

            def adapter():
                class LocalPrincipal(Principal):
                    def getName(self) -> str:
                        return "local"
                return LocalPrincipal()

            def with_parameters(name):
                class NamedPrincipal(Principal):
                    def __init__(self, name):
                        self.name = name

                    def getName(self) -> str:
                        return self.name
                return NamedPrincipal(name)

            class Outer:
                def method(self):
                    class MethodPrincipal(Principal):
                        def getName(self) -> str:
                            return "method"
                    return MethodPrincipal()

            def parameterized():
                class TypedPrincipal(Principal[str]):
                    def getName(self) -> str:
                        return "typed"
                return TypedPrincipal()

            def decorated():
                @dataclass
                class DataPrincipal(Principal):
                    name: str

                    def getName(self) -> str:
                        return self.name
                return DataPrincipal("data")
            """);

        String runtimeCode = transformResult.runtimeCode();
        // a module-level class is stripped of the interface: its generated Java class implements it
        assertTrue(runtimeCode.contains("@_micronaut_java_interface_defaults('java.security.Principal')\nclass ModulePrincipal:"));
        // a class defined inside a function keeps the interface: GraalPy's host adapter implements it
        assertTrue(runtimeCode.contains("    class LocalPrincipal(Principal):"));
        assertTrue(runtimeCode.contains("        class MethodPrincipal(Principal):"));
        assertFalse(runtimeCode.contains("_micronaut_java_interface_defaults('java.security.Principal')\n    class LocalPrincipal"));
        // a class with constructor parameters cannot be an adapter (the adapter constructor takes none): stripped
        assertTrue(runtimeCode.contains("    @_micronaut_java_interface_defaults('java.security.Principal')\n    class NamedPrincipal:"));
        // a type argument has no run time meaning: the raw interface is the base of the adapter
        assertTrue(runtimeCode.contains("    class TypedPrincipal(Principal):"));
        // a decorator may generate the constructor (@dataclass): stripped as before
        assertTrue(runtimeCode.contains("    @_micronaut_java_interface_defaults('java.security.Principal')\n    @dataclass\n    class DataPrincipal:"));
    }

    @Test
    void testRuntimeTransformAddsFutureAnnotationsBeforeGeneratedCode() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        VisitorContext visitorContext = visitorContextResolving(java.security.Principal.class);
        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContext, """
            "module docs"
            from java.security import Principal

            class Demo:
                def index(self, principal: Principal | None = None) -> dict:
                    return {}
            """);

        String runtimeCode = transformResult.runtimeCode();
        int docstring = runtimeCode.indexOf("module docs");
        int futureImport = runtimeCode.indexOf("from __future__ import annotations");
        int javaImport = runtimeCode.indexOf("import java");
        int javaTypeAssignment = runtimeCode.indexOf("Principal = java.type('java.security.Principal')");
        assertTrue(docstring > -1);
        assertTrue(futureImport > docstring);
        assertTrue(javaImport > futureImport);
        assertTrue(javaTypeAssignment > javaImport);
    }

    @Test
    void testTryBlockImportOfJavaClassKeepsTransformedCodeParseable() {
        PythonAstParser parser = new PythonAstParser();
        VisitorContext visitorContext = (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1
                    && "java.security.Principal".equals(args[0])) {
                    return Optional.of(ClassElement.of(java.security.Principal.class));
                }
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1
                    && "jakarta.inject.Singleton".equals(args[0])) {
                    return Optional.of(ClassElement.of(jakarta.inject.Singleton.class));
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );

        PythonAstParser.TransformResult result = parser.transform(visitorContext, """
            try:
                from java.security import Principal
            except ImportError:
                Principal = None

            class Demo(Principal):
                def getName(self) -> str:
                    return "demo"
            """);

        // the import became a generated binding in its place, so the try/except guard is kept
        assertTrue(result.code().contains("try:\n    Principal = java.type('java.security.Principal')\nexcept ImportError:\n    Principal = None\n"));
        assertTrue(result.javaClassImports().containsKey("java.security"));
        assertEquals("java.security.Principal", result.javaClassImports().get("java.security").get(0).get("class_name"));
        // the runtime code strips the interface base
        assertTrue(result.runtimeCode().contains("try:\n    Principal = java.type('java.security.Principal')\nexcept ImportError:"));
        assertTrue(result.runtimeCode().contains("class Demo:"));
        assertTrue(parser.requiresRuntimeBytecode(result));

        PythonAstParser.TransformResult finallyResult = parser.transform(visitorContext, """
            try:
                from java.security import Principal
            finally:
                from jakarta.inject import Singleton
            """);

        // a class binding replaces the import in place; an annotation import becomes a hoisted decorator, and
        // the final body it leaves empty is filled (a try needs a handler or a final body)
        assertTrue(finallyResult.code().endsWith("try:\n    Principal = java.type('java.security.Principal')\nfinally:\n    pass"));
        assertTrue(finallyResult.code().contains("def Singleton("));
    }

    @Test
    void testRuntimeTransformStripsConcreteJavaThrowableBases() {
        PythonAstParser parser = new PythonAstParser();
        VisitorContext visitorContext = (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1
                    && "java.lang.RuntimeException".equals(args[0])) {
                    return Optional.of(ClassElement.of(java.lang.RuntimeException.class));
                }
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1
                    && "java.lang.Exception".equals(args[0])) {
                    return Optional.of(ClassElement.of(Exception.class));
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );

        PythonAstParser.TransformResult result = parser.transform(visitorContext, """
            from java.lang import RuntimeException

            class OutOfStockException(RuntimeException):
                pass
            """);

        assertTrue(result.code().contains("class OutOfStockException(RuntimeException)"));
        assertTrue(result.runtimeCode().contains("class OutOfStockException(builtins.Exception)"));
        assertFalse(result.runtimeCode().contains("class OutOfStockException(RuntimeException)"));
        assertTrue(parser.requiresRuntimeBytecode(result));

        PythonAstParser.TransformResult javaTypeResult = parser.transform(visitorContext, """
            import java

            RuntimeException = java.type("java.lang.RuntimeException")

            class OutOfStockException(RuntimeException):
                pass
            """);

        assertTrue(javaTypeResult.code().contains("class OutOfStockException(RuntimeException)"));
        assertTrue(javaTypeResult.runtimeCode().contains("class OutOfStockException(builtins.Exception)"));
        assertFalse(javaTypeResult.runtimeCode().contains("class OutOfStockException(RuntimeException)"));
        assertTrue(parser.requiresRuntimeBytecode(javaTypeResult));

        PythonAstParser.TransformResult duplicateExceptionResult = parser.transform(visitorContext, """
            from java.lang import RuntimeException

            class OutOfStockException(Exception, RuntimeException):
                pass
            """);

        assertTrue(duplicateExceptionResult.runtimeCode().contains("class OutOfStockException(Exception)"));
        assertFalse(duplicateExceptionResult.runtimeCode().contains("class OutOfStockException(Exception, Exception)"));
        assertTrue(parser.requiresRuntimeBytecode(duplicateExceptionResult));

        PythonAstParser.TransformResult shadowedExceptionResult = parser.transform(visitorContext, """
            from java.lang import Exception

            class OutOfStockException(Exception):
                pass
            """);

        assertTrue(shadowedExceptionResult.runtimeCode().contains("import builtins"));
        assertTrue(shadowedExceptionResult.runtimeCode().contains("class OutOfStockException(builtins.Exception)"));
        assertTrue(parser.requiresRuntimeBytecode(shadowedExceptionResult));
    }

    @Test
    void testRuntimeTransformDiagnosesConcreteJavaClassInheritance() {
        PythonAstParser parser = new PythonAstParser();
        VisitorContext visitorContext = (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1) {
                    return switch ((String) args[0]) {
                        case "java.lang.Thread" -> Optional.of(ClassElement.of(Thread.class));
                        case "java.lang.Runnable" -> Optional.of(ClassElement.of(Runnable.class));
                        default -> Optional.empty();
                    };
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );

        PythonAstParser.TransformResult result = parser.transform(visitorContext, """
            from java.lang import Thread

            class Worker(Thread):
                pass
            """);

        assertTrue(result.code().contains("class Worker(Thread)"));
        // the runtime class extends the Python base standing in for the Java class
        assertTrue(result.runtimeCode().contains("class Worker(_micronaut_java_base('java.lang.Thread'))"));
        assertTrue(result.runtimeCode().contains("def _micronaut_java_base(name):"));
        assertTrue(result.runtimeCode().contains("PythonJavaBases').baseClass(java.type(name))"));
        assertFalse(result.runtimeCode().contains("does not support Python class"));
        assertTrue(parser.requiresRuntimeBytecode(result));

        PythonAstParser.TransformResult interfaceResult = parser.transform(visitorContext, """
            from java.lang import Runnable

            class Worker(Runnable):
                pass
            """);

        assertFalse(interfaceResult.runtimeCode().contains("__micronaut_java_base"));
        assertTrue(interfaceResult.runtimeCode().contains("class Worker:"));
        assertTrue(interfaceResult.runtimeCode().contains("def _micronaut_java_interface_defaults(*interface_names):"));
        assertTrue(interfaceResult.runtimeCode().contains("@_micronaut_java_interface_defaults('java.lang.Runnable')\nclass Worker:"));
        assertTrue(parser.requiresRuntimeBytecode(interfaceResult));
        assertTrue(result.validationErrors().isEmpty(), result.validationErrors().toString());
        assertTrue(interfaceResult.validationErrors().isEmpty(), interfaceResult.validationErrors().toString());

        // a class defined inside a function has no generated Java class: GraalPy adapts it, which
        // only a JVM supports, so the compilation warns (micronaut-projects/pyronaut#125)
        PythonAstParser.TransformResult localResult = parser.transform(visitorContext, """
            from java.lang import Runnable, Thread

            def start():
                class LocalWorker(Thread):
                    pass

                class LocalTask(Runnable):
                    def run(self):
                        pass

                class StrippedTask(Runnable):
                    def __init__(self, name):
                        self.name = name

                    def run(self):
                        pass

                return LocalWorker(), LocalTask(), StrippedTask("x")
            """);

        List<PythonDiagnostic> localWarnings = localResult.validationErrors();
        assertEquals(2, localWarnings.size(), localWarnings.toString());
        assertTrue(localWarnings.stream().noneMatch(PythonDiagnostic::isError), localWarnings.toString());
        assertTrue(localWarnings.stream().allMatch(diagnostic -> diagnostic.rule().equals("function-local-java-base")));
        assertTrue(localWarnings.get(0).message().startsWith(
            "Python class [LocalWorker] (line 4) is defined inside a function and extends the Java class [java.lang.Thread]"));
        assertTrue(localWarnings.get(0).message().contains("Java Class can be extended only in JVM mode"));
        // an interface adapter is a host adapter too; the class with constructor parameters is stripped of the interface
        assertTrue(localWarnings.get(1).message().startsWith(
            "Python class [LocalTask] (line 7) is defined inside a function and implements the Java interface [java.lang.Runnable]"));
    }

    @Test
    void testTransformKeepsFutureImportsBeforeGeneratedCode() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        VisitorContext visitorContext = (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName())
                    && args != null
                    && args.length == 1
                    && "java.lang.String".equals(args[0])) {
                    return Optional.of(ClassElement.of(String.class));
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );
        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContext, """
            "module docs"
            from __future__ import annotations
            from java.lang import String

            class Demo:
                value: String
            """);

        String runtimeCode = transformResult.runtimeCode();
        int docstring = runtimeCode.indexOf("module docs");
        int futureImport = runtimeCode.indexOf("from __future__ import annotations");
        int javaImport = runtimeCode.indexOf("import java");
        int javaTypeAssignment = runtimeCode.indexOf("String = java.type('java.lang.String')");
        assertTrue(docstring > -1);
        assertTrue(futureImport > docstring);
        assertTrue(javaImport > futureImport);
        assertTrue(javaTypeAssignment > javaImport);
    }

    @Test
    void testAnnotationDecoratorExposesNestedEnumTypes() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        ClassElement annotationElement = fakeAnnotationElement(
            "example.BeanProperties",
            "BeanProperties",
            fakeNativeAnnotationType(fakeEnclosedType(ElementKind.ENUM, "AccessKind"))
        );
        ClassElement nestedEnumElement = fakeClassElement(
            "example.BeanProperties$AccessKind",
            "AccessKind",
            null
        );
        VisitorContext visitorContext = (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1) {
                    return switch ((String) args[0]) {
                        case "example.BeanProperties" -> Optional.of(annotationElement);
                        case "example.BeanProperties.AccessKind", "example.BeanProperties$AccessKind" -> Optional.of(nestedEnumElement);
                        default -> Optional.empty();
                    };
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );
        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContext, """
            from example import BeanProperties

            @BeanProperties(accessKind=BeanProperties.AccessKind.FIELD)
            class Demo:
                pass
            """);

        String runtimeCode = transformResult.runtimeCode();
        int enumAssignment = runtimeCode.indexOf("BeanProperties.AccessKind = AccessKind");
        int decoratorUsage = runtimeCode.indexOf("@BeanProperties(accessKind=BeanProperties.AccessKind.FIELD)");
        assertTrue(runtimeCode.contains("AccessKind = java.type("));
        assertTrue(enumAssignment > -1);
        assertTrue(decoratorUsage > enumAssignment);
    }

    @Test
    void testJavaTypeAnnotationAliasIncludesGeneratedNestedAnnotationDecorator() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        ClassElement parentAnnotation = fakeAnnotationElement(
            "example.Parent",
            "Parent",
            fakeNativeAnnotationType(fakeMemberMethod("example.Nested"))
        );
        ClassElement nestedAnnotation = fakeAnnotationElement(
            "example.Nested",
            "Nested",
            fakeNativeAnnotationType()
        );
        VisitorContext visitorContext = (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1) {
                    return switch ((String) args[0]) {
                        case "example.Parent" -> Optional.of(parentAnnotation);
                        case "example.Nested" -> Optional.of(nestedAnnotation);
                        default -> Optional.empty();
                    };
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );

        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContext, """
            import java

            Parent = java.type("example.Parent")
            Nested = java.type("example.Nested")

            @Parent(member=Nested(value="one"))
            class Demo:
                pass
            """);

        String runtimeCode = transformResult.runtimeCode();
        int nestedDefinition = runtimeCode.indexOf("def Nested(");
        int decoratorUsage = runtimeCode.indexOf("@Parent(member=Nested(value='one'))");
        assertTrue(nestedDefinition > -1);
        assertTrue(decoratorUsage > nestedDefinition);
        assertFalse(runtimeCode.contains("Nested = java.type"));
    }

    @Test
    void testTransformSkipsJavaLangMetaAnnotationsInGeneratedSource() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        MutableAnnotationMetadata annotationMetadata = new MutableAnnotationMetadata();
        annotationMetadata.addDeclaredAnnotation("java.lang.Deprecated", Map.of());
        ClassElement xmlProperty = fakeAnnotationElement(
            "example.XmlProperty",
            "XmlProperty",
            fakeNativeAnnotationType(),
            annotationMetadata
        );
        ClassElement deprecated = fakeAnnotationElement(
            "java.lang.Deprecated",
            "Deprecated",
            fakeNativeAnnotationType()
        );
        VisitorContext visitorContext = (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName()) && args != null && args.length == 1) {
                    return switch ((String) args[0]) {
                        case "example.XmlProperty" -> Optional.of(xmlProperty);
                        case "java.lang.Deprecated" -> Optional.of(deprecated);
                        default -> Optional.empty();
                    };
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );

        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContext, """
            from example import XmlProperty

            @XmlProperty()
            class Demo:
                pass
            """);

        String runtimeCode = transformResult.runtimeCode();
        assertTrue(runtimeCode.contains("@micronaut_annotation('example.XmlProperty'"));
        assertFalse(runtimeCode.contains("from java.lang.Deprecated import Deprecated"));
        assertFalse(runtimeCode.contains("@Deprecated()"));
    }

    private static ClassElement fakeAnnotationElement(String name, String simpleName, Object nativeType) {
        return fakeAnnotationElement(name, simpleName, nativeType, AnnotationMetadata.EMPTY_METADATA);
    }

    private static ClassElement fakeAnnotationElement(String name, String simpleName, Object nativeType, AnnotationMetadata annotationMetadata) {
        return fakeClassElement(name, simpleName, nativeType, annotationMetadata);
    }

    private static ClassElement fakeClassElement(String name, String simpleName, Object nativeType) {
        return fakeClassElement(name, simpleName, nativeType, AnnotationMetadata.EMPTY_METADATA);
    }

    private static ClassElement fakeClassElement(String name, String simpleName, Object nativeType, AnnotationMetadata annotationMetadata) {
        return (ClassElement) Proxy.newProxyInstance(
            ClassElement.class.getClassLoader(),
            new Class<?>[] { ClassElement.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> name;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                return switch (method.getName()) {
                    case "getName" -> name;
                    case "getSimpleName" -> simpleName;
                    case "getPackageName" -> name.substring(0, name.lastIndexOf('.'));
                    case "getAnnotationMetadata" -> annotationMetadata;
                    case "getNativeType" -> nativeType;
                    case "getMethods", "getBeanProperties", "getEnclosedElements" -> List.of();
                    case "getTypeArguments" -> Map.of();
                    case "getDeclaredGenericPlaceholders" -> Map.of();
                    case "getBoundGenericTypes" -> List.of();
                    case "getAllTypeArguments" -> Map.of();
                    default -> {
                        if (Optional.class.equals(method.getReturnType())) {
                            yield Optional.empty();
                        }
                        if (method.getReturnType().equals(boolean.class)) {
                            yield false;
                        }
                        if (method.getReturnType().equals(int.class)) {
                            yield 0;
                        }
                        yield null;
                    }
                };
            }
        );
    }

    /**
     * A native annotation type backed by a {@link TypeElement} proxy, the shape the Java annotation
     * processor hands the Python transformer.
     */
    private static JavaNativeElement.Class fakeNativeAnnotationType(Element... enclosed) {
        return new JavaNativeElement.Class(fakeTypeElement(ElementKind.ANNOTATION_TYPE, "Fake", List.of(enclosed)), null, null);
    }

    private static TypeElement fakeTypeElement(ElementKind kind, String simpleName, List<Element> enclosed) {
        return (TypeElement) Proxy.newProxyInstance(
            TypeElement.class.getClassLoader(),
            new Class<?>[] { TypeElement.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "getKind" -> kind;
                case "getSimpleName" -> fakeName(simpleName);
                case "getQualifiedName" -> fakeName("example." + simpleName);
                case "getEnclosedElements" -> enclosed;
                case "getAnnotationMirrors" -> List.of();
                case "getAnnotation", "getAnnotationsByType" -> null;
                case "toString" -> simpleName;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> null;
            }
        );
    }

    private static Element fakeEnclosedType(ElementKind kind, String simpleName) {
        return fakeTypeElement(kind, simpleName, List.of());
    }

    private static Element fakeMemberMethod(String returnTypeName) {
        TypeMirror returnType = (TypeMirror) Proxy.newProxyInstance(
            TypeMirror.class.getClassLoader(),
            new Class<?>[] { TypeMirror.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "toString" -> returnTypeName;
                case "getKind" -> TypeKind.DECLARED;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> null;
            }
        );
        return (ExecutableElement) Proxy.newProxyInstance(
            ExecutableElement.class.getClassLoader(),
            new Class<?>[] { ExecutableElement.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "getKind" -> ElementKind.METHOD;
                case "getReturnType" -> returnType;
                case "getSimpleName" -> fakeName("member");
                case "getEnclosedElements", "getAnnotationMirrors", "getParameters" -> List.of();
                case "toString" -> "member()";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> null;
            }
        );
    }

    private static Name fakeName(String value) {
        return (Name) Proxy.newProxyInstance(
            Name.class.getClassLoader(),
            new Class<?>[] { Name.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "toString" -> value;
                case "contentEquals" -> value.contentEquals((CharSequence) args[0]);
                case "length" -> value.length();
                case "charAt" -> value.charAt((int) args[0]);
                case "subSequence" -> value.subSequence((int) args[0], (int) args[1]);
                case "hashCode" -> value.hashCode();
                case "equals" -> proxy == args[0];
                default -> null;
            }
        );
    }

    @Test
    void testParseNestedPythonClassConstructorParameterType() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from typing import Annotated

            from micronaut.context.annotation import ConfigurationInject
            from micronaut.context.annotation import ConfigurationProperties
            from jakarta.validation.constraints import NotNull

            @ConfigurationProperties("my.engine")
            class EngineConfig:
                @ConfigurationProperties("crank-shaft")
                class CrankShaft:
                    @ConfigurationInject
                    def __init__(self, rod_length: float | None = None):
                        self.rod_length = rod_length

                @ConfigurationInject
                def __init__(
                    self,
                    manufacturer: str,
                    cylinders: int,
                    crank_shaft: Annotated[CrankShaft, NotNull],
                ):
                    self.manufacturer = manufacturer
                    self.cylinders = cylinders
                    self.crank_shaft = crank_shaft
            """, "micronaut.docs.config.immutable")) {
            assertTrue(environment.classes().containsKey("micronaut.docs.config.immutable.EngineConfig"));
            assertTrue(environment.classes().containsKey("micronaut.docs.config.immutable.EngineConfig$CrankShaft"));

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                ClassElement engineConfig = processingEnvironment.classes().get("micronaut.docs.config.immutable.EngineConfig");
                assertNotNull(engineConfig);

                ClassElement crankShaft = processingEnvironment.classes().get("micronaut.docs.config.immutable.EngineConfig$CrankShaft");
                assertNotNull(crankShaft);
                assertTrue(crankShaft.isInner());
                assertEquals(engineConfig, crankShaft.getEnclosingType().orElseThrow());

                MethodElement constructor = engineConfig.getPrimaryConstructor().orElseThrow();
                ParameterElement crankShaftParameter = constructor.getParameters()[2];
                assertEquals(
                    "micronaut.docs.config.immutable.EngineConfig$CrankShaft",
                    crankShaftParameter.getType().getName()
                );
            }
        }
    }

    @Test
    void testParseDecorators() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
from jakarta.inject import Singleton

def micronaut_annotation(name, repeated=None):
    def decorator(func):
        func._micronaut_annotation_name = name
        if repeated:
            func._micronaut_repeatable_container = repeated
        return func
    return decorator

@micronaut_annotation('jakarta.inject.Scope')
def Scope(*args, **kwargs):
    def decorator(func):
        if not hasattr(func, '_micronaut_annotations'):
            func._micronaut_annotations = []
        annotation_data = {'name': 'jakarta.inject.Scope'}
        annotation_data['args'] = args
        annotation_data['kwargs'] = kwargs
        func._micronaut_annotations.append(annotation_data)
        return func
    return decorator

@micronaut_annotation('jakarta.inject.Singleton')
def Singleton(*args, **kwargs):
    def decorator(func):
        if not hasattr(func, '_micronaut_annotations'):
            func._micronaut_annotations = []
        annotation_data = {'name': 'jakarta.inject.Singleton'}
        annotation_data['args'] = args
        annotation_data['kwargs'] = kwargs
        func._micronaut_annotations.append(annotation_data)
        return func
    return decorator

@Singleton
class MySingletonService:
    pass


            """)) {
            ClassDef myClass = environment.classes().get("MySingletonService");

            assertNotNull(myClass);
            assertEquals(1, myClass.decorators().size());

            assertEquals(2, environment.decorators().size());

            assertTrue(environment.decorators().containsKey(Singleton.class.getName()));
            assertTrue(environment.decorators().containsKey(Scope.class.getName()));
        }
    }

    @Test
    void testDecoratorDictionaryExpansionAndNestedAnnotationValues() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
def micronaut_annotation(name, repeated=None):
    def decorator(func):
        return func
    return decorator

@micronaut_annotation("io.micronaut.context.annotation.Mapper")
def Mapper(*args, **kwargs):
    def decorator(func):
        return func
    return decorator

@micronaut_annotation(
    "io.micronaut.context.annotation.Mapper$Mapping",
    repeated="io.micronaut.context.annotation.Mapper",
)
def Mapping(*args, **kwargs):
    def decorator(func):
        return func
    return decorator

Mapper.Mapping = Mapping

class ProductMappers:
    @Mapper.Mapping(
        to="price",
        **{"from": "#{product.price * 2}", "format": "$#.00"},
    )
    def to_product_dto(self, product):
        pass

    @Mapper(
        value=[Mapper.Mapping(**{"from": "product.manufacturer", "to": "distributor"})],
    )
    def to_manufacturer_dto(self, product):
        pass
            """)) {
            ClassDef productMappers = environment.classes().get("ProductMappers");
            assertNotNull(productMappers);

            FunctionDef productDto = productMappers.functions()
                .stream()
                .filter(function -> "to_product_dto".equals(function.name()))
                .findFirst()
                .orElseThrow();
            DecoratorDef directMapping = productDto.decorators()
                .stream()
                .filter(decorator -> "io.micronaut.context.annotation.Mapper$Mapping".equals(decorator.annotationName()))
                .findFirst()
                .orElseThrow();

            assertEquals("price", directMapping.members().get("to"));
            assertEquals("#{product.price * 2}", directMapping.members().get("from"));
            assertEquals("$#.00", directMapping.members().get("format"));

            FunctionDef manufacturerDto = productMappers.functions()
                .stream()
                .filter(function -> "to_manufacturer_dto".equals(function.name()))
                .findFirst()
                .orElseThrow();
            DecoratorDef mapper = manufacturerDto.decorators()
                .stream()
                .filter(decorator -> "io.micronaut.context.annotation.Mapper".equals(decorator.annotationName()))
                .findFirst()
                .orElseThrow();

            Object value = mapper.members().get("value");
            assertInstanceOf(List.class, value);
            Object nested = ((List<?>) value).getFirst();
            assertInstanceOf(DecoratorDef.class, nested);
            DecoratorDef nestedMapping = (DecoratorDef) nested;
            assertEquals("io.micronaut.context.annotation.Mapper$Mapping", nestedMapping.annotationName());
            assertEquals("product.manufacturer", nestedMapping.members().get("from"));
            assertEquals("distributor", nestedMapping.members().get("to"));
        }
    }

    @Test
    void testProcessingEnvironment() {
        try (PythonEnvironment environment = buildEnv();
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {

            Map<String, ClassElement> classes = processingEnvironment.classes();
            assertNotNull(classes);
            assertEquals(1, classes.size());

            ClassElement myClass = classes.get("MyClass");

            assertNotNull(myClass);
            assertEquals("MyClass", myClass.getSimpleName());
        }
    }

    @Test
    void testAttributeParsing() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from typing import Final, Annotated

            class TestClass:
                # Simple attribute
                simple_attr = 42

                # String attribute
                name = "test"

                # Annotated attribute
                annotated_attr: int = 100

                # Attribute with typing
                final_attr: Final[int] = 200

                # Attribute with complex type annotation
                complex_attr: Annotated[str, "metadata"] = "value"

                # Instance attribute (not parsed as field)
                def __init__(self):
                    self.instance_attr = "not a field"

                # Property (should be ignored for fields)
                @property
                def computed_prop(self):
                    return self.instance_attr

                def regular_method(self):
                    pass
            """)) {

            // Verify parsing completes successfully
            assertNotNull(environment);
            assertEquals(1, environment.classes().size());

            ClassDef testClass = environment.classes().get("TestClass");
            assertNotNull(testClass);
            assertEquals("TestClass", testClass.name());

            // Verify attributes are parsed and stored
            assertEquals(5, testClass.attributes().size(), "Should parse 5 class attributes");

            // Check specific attributes
            var simpleAttr = testClass.attributes().stream()
                .filter(attr -> "simple_attr".equals(attr.name()))
                .findFirst();
            assertTrue(simpleAttr.isPresent(), "simple_attr should be parsed");
            assertEquals(42, simpleAttr.get().value(), "simple_attr should have value 42");
            assertNull(simpleAttr.get().annotation(), "simple_attr should have no annotation");

            var nameAttr = testClass.attributes().stream()
                .filter(attr -> "name".equals(attr.name()))
                .findFirst();
            assertTrue(nameAttr.isPresent(), "name attribute should be parsed");
            assertEquals("test", nameAttr.get().value(), "name should have value 'test'");

            var annotatedAttr = testClass.attributes().stream()
                .filter(attr -> "annotated_attr".equals(attr.name()))
                .findFirst();
            assertTrue(annotatedAttr.isPresent(), "annotated_attr should be parsed");
            assertEquals("int", annotatedAttr.get().annotation(), "annotated_attr should have int annotation");
            assertEquals(100, annotatedAttr.get().value(), "annotated_attr should have value 100");

            var finalAttr = testClass.attributes().stream()
                .filter(attr -> "final_attr".equals(attr.name()))
                .findFirst();
            assertTrue(finalAttr.isPresent(), "final_attr should be parsed");
            assertTrue(finalAttr.get().annotation().contains("Final"), "final_attr should have Final annotation");
            assertEquals(200, finalAttr.get().value(), "final_attr should have value 200");

            var complexAttr = testClass.attributes().stream()
                .filter(attr -> "complex_attr".equals(attr.name()))
                .findFirst();
            assertTrue(complexAttr.isPresent(), "complex_attr should be parsed");
            assertTrue(complexAttr.get().annotation().contains("Annotated"), "complex_attr should have Annotated annotation");
            assertEquals("value", complexAttr.get().value(), "complex_attr should have value 'value'");

            // Should still parse the regular method (properties are ignored)
            assertEquals(1, testClass.functions().size());
            assertEquals("regular_method", testClass.functions().get(0).name());
        }
    }

    @Test
    void testPrimitiveTypeResolution() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestPrimitives:
                int_field: int = 42
                float_field: float = 3.14
                str_field: str = "hello"
                bool_field: bool = True
                complex_field: list = []
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                // Get the class definition
                ClassDef testClassDef = environment.classes().get("TestPrimitives");
                assertNotNull(testClassDef);

                // Get the class element
                ClassElement testClassElement = processingEnvironment.classes().get("TestPrimitives");
                assertNotNull(testClassElement);
                assertTrue(testClassElement instanceof PythonClassElement, "TestPrimitives should be a PythonClassElement");
                PythonClassElement testClass = (PythonClassElement) testClassElement;

                // First verify the attributes are parsed with correct annotations
                var intAttr = testClassDef.attributes().stream()
                    .filter(attr -> "int_field".equals(attr.name()))
                    .findFirst();
                assertTrue(intAttr.isPresent(), "int_field should be present");
                assertEquals("int", intAttr.get().annotation(), "int_field should have int annotation");

                var floatAttr = testClassDef.attributes().stream()
                    .filter(attr -> "float_field".equals(attr.name()))
                    .findFirst();
                assertTrue(floatAttr.isPresent(), "float_field should be present");
                assertEquals("float", floatAttr.get().annotation(), "float_field should have float annotation");

                var strAttr = testClassDef.attributes().stream()
                    .filter(attr -> "str_field".equals(attr.name()))
                    .findFirst();
                assertTrue(strAttr.isPresent(), "str_field should be present");
                assertEquals("str", strAttr.get().annotation(), "str_field should have str annotation");

                var boolAttr = testClassDef.attributes().stream()
                    .filter(attr -> "bool_field".equals(attr.name()))
                    .findFirst();
                assertTrue(boolAttr.isPresent(), "bool_field should be present");
                assertEquals("bool", boolAttr.get().annotation(), "bool_field should have bool annotation");

                var complexAttr = testClassDef.attributes().stream()
                    .filter(attr -> "complex_field".equals(attr.name()))
                    .findFirst();
                assertTrue(complexAttr.isPresent(), "complex_field should be present");
                assertEquals("list", complexAttr.get().annotation(), "complex_field should have list annotation");

                // Now test that PythonFieldElement resolves types correctly
                PythonFieldElement intField = new PythonFieldElement(intAttr.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertEquals("int", intField.getType().getName(), "int field should resolve to primitive int");

                PythonFieldElement floatField = new PythonFieldElement(floatAttr.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertEquals("double", floatField.getType().getName(), "float field should resolve to primitive double");

                PythonFieldElement strField = new PythonFieldElement(strAttr.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertEquals("java.lang.String", strField.getType().getName(), "str field should resolve to String");

                PythonFieldElement boolField = new PythonFieldElement(boolAttr.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertEquals("boolean", boolField.getType().getName(), "bool field should resolve to primitive boolean");

                PythonFieldElement complexField = new PythonFieldElement(complexAttr.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertEquals("java.util.List", complexField.getType().getName(), "complex field should fall back to Object");
            }
        }
    }

    @Test
    void testMethodElementImplementation() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestMethods:
                def public_method(self, x: int, y: str = "default") -> bool:
                    return True

                def _private_method(self, _arg: float) -> str:
                    return "private"

                def no_annotations(self, arg1, arg2):
                    pass

                def return_only(self) -> int:
                    return 42
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                // Get the class definition
                ClassDef testClassDef = environment.classes().get("TestMethods");
                PythonClassElement testClass = new PythonClassElement(testClassDef, processingEnvironment);
                assertNotNull(testClassDef);

                // Test that we can create method elements directly from function definitions
                var publicMethodDef = testClassDef.functions().stream()
                    .filter(func -> "public_method".equals(func.name()))
                    .findFirst();
                assertTrue(publicMethodDef.isPresent(), "public_method should be present");

                PythonMethodElement publicMethod = new PythonMethodElement(publicMethodDef.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());

                // Test method properties
                assertEquals("public_method", publicMethod.getName());
                assertTrue(publicMethod.isPublic(), "public_method should be public");
                assertFalse(publicMethod.isPrivate(), "public_method should not be private");

                // Test return type
                assertEquals("boolean", publicMethod.getReturnType().getName(), "return type should be boolean");

                // Test parameters
                ParameterElement[] params = publicMethod.getParameters();
                assertEquals(2, params.length, "should have 2 parameters");

                assertEquals("x", params[0].getName(), "first parameter should be x");
                assertEquals("int", params[0].getType().getName(), "first parameter should be int");

                assertEquals("y", params[1].getName(), "second parameter should be y");
                assertEquals("java.lang.String", params[1].getType().getName(), "second parameter should be String");

                // Test private method
                var privateMethodDef = testClassDef.functions().stream()
                    .filter(func -> "_private_method".equals(func.name()))
                    .findFirst();
                assertTrue(privateMethodDef.isPresent(), "_private_method should be present");

                PythonMethodElement privateMethod = new PythonMethodElement(privateMethodDef.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertFalse(privateMethod.isPublic(), "_private_method should not be public");
                assertTrue(privateMethod.isPrivate(), "_private_method should be private");

                // Test method with no annotations
                var noAnnotationsDef = testClassDef.functions().stream()
                    .filter(func -> "no_annotations".equals(func.name()))
                    .findFirst();
                assertTrue(noAnnotationsDef.isPresent(), "no_annotations should be present");

                PythonMethodElement noAnnotationsMethod = new PythonMethodElement(noAnnotationsDef.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertEquals(2, noAnnotationsMethod.getParameters().length, "should have 2 parameters");
                assertEquals("void", noAnnotationsMethod.getReturnType().getName(), "return type should be Object");

                // Test return-only method
                var returnOnlyDef = testClassDef.functions().stream()
                    .filter(func -> "return_only".equals(func.name()))
                    .findFirst();
                assertTrue(returnOnlyDef.isPresent(), "return_only should be present");

                PythonMethodElement returnOnlyMethod = new PythonMethodElement(returnOnlyDef.get(), processingEnvironment, testClass, testClass, processingEnvironment.metadataFactory());
                assertEquals("int", returnOnlyMethod.getReturnType().getName(), "return type should be int");
                assertEquals(0, returnOnlyMethod.getParameters().length, "should have no parameters");
            }
        }
    }

    @Test
    void testPythonEnumParsing() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from enum import Enum

            class Color(Enum):
                RED = 1
                GREEN = 2
                BLUE = 3

            class Status(Enum):
                ACTIVE = "active"
                INACTIVE = "inactive"
                PENDING = "pending"
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                // Verify parsing completes successfully
                assertNotNull(environment);
                assertEquals(2, environment.classes().size());

                // Test Color enum
                ClassDef colorClassDef = environment.classes().get("Color");
                assertNotNull(colorClassDef);
                assertTrue(colorClassDef.isEnum(), "Color should be identified as an enum");
                assertEquals(List.of("RED", "GREEN", "BLUE"), colorClassDef.values(), "Color should have correct enum values");

                // Test Status enum
                ClassDef statusClassDef = environment.classes().get("Status");
                assertNotNull(statusClassDef);
                assertTrue(statusClassDef.isEnum(), "Status should be identified as an enum");
                assertEquals(List.of("ACTIVE", "INACTIVE", "PENDING"), statusClassDef.values(), "Status should have correct enum values");

                // Test that processing environment creates PythonEnumElement for enums
                Map<String, ClassElement> classes = processingEnvironment.classes();
                assertEquals(2, classes.size());

                ClassElement colorElement = classes.get("Color");
                assertNotNull(colorElement);
                assertTrue(colorElement instanceof PythonEnumElement, "Color should be a PythonEnumElement");

                PythonEnumElement colorEnum = (PythonEnumElement) colorElement;
                assertEquals("Color", colorEnum.getSimpleName());
                assertEquals(List.of("RED", "GREEN", "BLUE"), colorEnum.values());

                ClassElement statusElement = classes.get("Status");
                assertNotNull(statusElement);
                assertTrue(statusElement instanceof PythonEnumElement, "Status should be a PythonEnumElement");

                PythonEnumElement statusEnum = (PythonEnumElement) statusElement;
                assertEquals("Status", statusEnum.getSimpleName());
                assertEquals(List.of("ACTIVE", "INACTIVE", "PENDING"), statusEnum.values());
            }
        }
    }

    @Test
    void testPythonEnumStubIsGeneratedAsJavaEnumDef() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from enum import Enum

            class Language(Enum):
                GROOVY = "GROOVY"
                JAVA = "JAVA"
                KOTLIN = "KOTLIN"
            """, "example.micronaut")) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                PythonEnumElement languageEnum = assertInstanceOf(
                    PythonEnumElement.class,
                    processingEnvironment.classes().get("example.micronaut.Language")
                );

                EnumDef enumDef = new PythonStubGenerator().buildEnumDef(languageEnum, null);

                assertEquals("Language", enumDef.getSimpleName());
                assertEquals(
                    List.of("GROOVY", "JAVA", "KOTLIN"),
                    enumDef.getEnumConstants().stream()
                        .map(EnumDef.EnumConstantDef::name)
                        .toList()
                );
                assertEquals(List.of("__PYTHON_CLASS_REFERENCE"), enumDef.getFields().stream().map(FieldDef::getName).toList());
                assertEquals(1, enumDef.getSuperinterfaces().size());
                assertEquals(List.of("asPolyglotValue", "asPolyglotValue", "reconstructPolyglotValue", "fromPolyglotValue", "jsonValue", "toString"), enumDef.getMethods().stream().map(MethodDef::getName).toList());
            }
        }
    }

    @Test
    void testConstructorParsing() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestConstructor:
                def __init__(self, name: str, age: int = 25):
                    self.name = name
                    self.age = age

                def method(self):
                    pass
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                // Verify parsing completes successfully
                assertNotNull(environment);
                assertEquals(1, environment.classes().size());

                ClassDef testClassDef = environment.classes().get("TestConstructor");
                assertNotNull(testClassDef);
                assertEquals("TestConstructor", testClassDef.name());

                // Verify constructor is parsed
                FunctionDef constructor = testClassDef.constructor();
                assertNotNull(constructor, "Constructor should be parsed");
                assertEquals("__init__", constructor.name(), "Constructor name should be __init__");

                // Verify constructor arguments
                ArgumentsDef args = constructor.arguments();
                assertNotNull(args, "Constructor should have arguments");
                assertEquals(2, args.arguments().size(), "Constructor should have 2 arguments");

                ArgumentDef nameArg = args.arguments().get(0);
                assertEquals("name", nameArg.name(), "First argument should be name");
                assertEquals("str", nameArg.typeAnnotation().name(), "Name should have str type");

                ArgumentDef ageArg = args.arguments().get(1);
                assertEquals("age", ageArg.name(), "Second argument should be age");
                assertEquals("int", ageArg.typeAnnotation().name(), "Age should have int type");
                assertEquals(25, ageArg.defaultValue(), "Age should have default value 25");

                // Test getPrimaryConstructor
                ClassElement classElement = processingEnvironment.classes().get("TestConstructor");
                assertNotNull(classElement);
                assertInstanceOf(PythonClassElement.class, classElement, "Should be PythonClassElement");

                PythonClassElement pythonClass = (PythonClassElement) classElement;
                Optional<MethodElement> primaryConstructor = pythonClass.getPrimaryConstructor();
                assertTrue(primaryConstructor.isPresent(), "Should have primary constructor");

                MethodElement constructorElement = primaryConstructor.get();
                assertInstanceOf(PythonConstructorElement.class, constructorElement, "Constructor should be PythonMethodElement");

                // Verify constructor method details
                assertEquals("<init>", constructorElement.getName());
                ParameterElement[] params = constructorElement.getParameters();
                assertEquals(2, params.length, "Constructor should have 2 parameters");
                assertEquals("name", params[0].getName());
                assertEquals("age", params[1].getName());
            }
        }
    }

    @Test
    void testPackageTranslation() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestClass:
                def method(self):
                    pass
            """, "com.example.mypackage")) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                // Verify parsing completes successfully
                assertNotNull(environment);
                assertEquals(1, environment.classes().size());

                ClassDef testClassDef = environment.classes().get("com.example.mypackage.TestClass");
                assertNotNull(testClassDef);
                assertEquals("TestClass", testClassDef.name());
                assertEquals("com.example.mypackage", testClassDef.packageName());

                // Test that processing environment creates PythonClassElement with correct package
                Map<String, ClassElement> classes = processingEnvironment.classes();
                assertEquals(1, classes.size());

                ClassElement classElement = classes.get("com.example.mypackage.TestClass");
                assertNotNull(classElement);
                assertTrue(classElement instanceof PythonClassElement, "Should be PythonClassElement");

                PythonClassElement pythonClass = (PythonClassElement) classElement;
                assertEquals("com.example.mypackage.TestClass", pythonClass.getName(), "Full qualified name should include package");
                assertEquals("TestClass", pythonClass.getSimpleName(), "Simple name should not include the package");
                assertEquals("com.example.mypackage", pythonClass.getPackageName(), "Package name should be correctly translated");

            }
        }
    }

    @Test
    void testRootModuleImportsResolveToDefaultPackage(@TempDir Path tempDir) throws IOException {
        Path dependency = tempDir.resolve("Dependency.py");
        Path main = tempDir.resolve("Main.py");
        Files.writeString(dependency, """
            class Dependency:
                pass
            """);
        Files.writeString(main, """
            from Dependency import Dependency

            class Main:
                def __init__(self, dependency: Dependency):
                    self.dependency = dependency
            """);

        PythonAstParser pythonProcessor = new PythonAstParser();
        List<Source> sources = List.of(
            Source.newBuilder("python", dependency.toFile()).build(),
            Source.newBuilder("python", main.toFile()).build()
        );

        try (PythonEnvironment environment = pythonProcessor.parse(sources, List.of(tempDir.toString()), null);
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
            ClassElement mainClass = processingEnvironment.classes().get("python.Main");
            assertNotNull(mainClass);

            MethodElement constructor = mainClass.getPrimaryConstructor().orElseThrow();
            ParameterElement dependencyParameter = constructor.getParameters()[0];
            assertEquals("python.Dependency", dependencyParameter.getType().getName());
        }
    }

    @Test
    void aModuleNamedInDecomposedFormClashesWithItsComposedClassName() {
        // a macOS file name is often NFD ("e" + combining acute); Python and the parser report the class NFKC
        String decomposed = "éclair";
        assertEquals("Éclair", ScriptDef.toJavaClassName(decomposed));
        assertEquals("ÉclairModule", ScriptDef.toJavaClassName(decomposed, Set.of("Éclair")));
    }

    @Test
    void scriptsOfFileBackedSourcesAreKeyedByScriptName(@TempDir Path tempDir) throws IOException {
        Path appPackage = tempDir.resolve("app");
        Files.createDirectories(appPackage);
        Path otherRoutes = appPackage.resolve("other_routes.py");
        Path widget = appPackage.resolve("widget.py");
        Files.writeString(otherRoutes, """
            LIMIT: int = 10
            """);
        Files.writeString(widget, """
            class Widget:
                pass

            LIMIT: int = 20
            """);

        PythonAstParser pythonProcessor = new PythonAstParser();
        List<Source> sources = List.of(
            Source.newBuilder("python", otherRoutes.toFile()).build(),
            Source.newBuilder("python", widget.toFile()).build()
        );

        try (PythonEnvironment environment = pythonProcessor.parse(sources, List.of(tempDir.toString()), null)) {
            // the keys stay the script names; the Java names are only used to detect duplicate generated types
            assertEquals(Set.of("app.other_routes.py", "app.widget.py"), environment.scripts().keySet());
            assertEquals("OtherRoutes", environment.scripts().get("app.other_routes.py").javaSimpleName());
            assertEquals("WidgetModule", environment.scripts().get("app.widget.py").javaSimpleName());
            assertEquals("app.WidgetModule", environment.scripts().get("app.widget.py").qualifiedName());
        }
    }

    @Test
    void testDottedSourcePackageImportsResolveBeforeMicronautJavaNormalization(@TempDir Path tempDir) throws IOException {
        Path namedPackage = tempDir.resolve("micronaut/docs/inject/qualifiers/named");
        Path anyPackage = tempDir.resolve("micronaut/docs/inject/qualifiers/any");
        Files.createDirectories(namedPackage);
        Files.createDirectories(anyPackage);
        Path engine = namedPackage.resolve("Engine.py");
        Path vehicle = anyPackage.resolve("Vehicle.py");
        Files.writeString(engine, """
            class Engine:
                pass
            """);
        Files.writeString(vehicle, """
            from micronaut.docs.inject.qualifiers.named import Engine

            class Vehicle:
                def __init__(self, engine: Engine):
                    self.engine = engine
            """);

        PythonAstParser pythonProcessor = new PythonAstParser();
        List<Source> sources = List.of(
            Source.newBuilder("python", engine.toFile()).build(),
            Source.newBuilder("python", vehicle.toFile()).build()
        );

        try (PythonEnvironment environment = pythonProcessor.parse(sources, List.of(tempDir.toString()), null);
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
            ClassElement vehicleClass = processingEnvironment.classes().get("micronaut.docs.inject.qualifiers.any.Vehicle");
            assertNotNull(vehicleClass);

            MethodElement constructor = vehicleClass.getPrimaryConstructor().orElseThrow();
            ParameterElement engineParameter = constructor.getParameters()[0];
            assertEquals("micronaut.docs.inject.qualifiers.named.Engine", engineParameter.getType().getName());
        }
    }

    @Test
    void testTypeCheckingImportsResolveForFieldAnnotations(@TempDir Path tempDir) throws IOException {
        Path dependency = tempDir.resolve("Dependency.py");
        Path main = tempDir.resolve("Main.py");
        Files.writeString(dependency, """
            class Dependency:
                pass
            """);
        Files.writeString(main, """
            from typing import TYPE_CHECKING

            if TYPE_CHECKING:
                from Dependency import Dependency

            class Main:
                dependency: Dependency
            """);

        PythonAstParser pythonProcessor = new PythonAstParser();
        List<Source> sources = List.of(
            Source.newBuilder("python", dependency.toFile()).build(),
            Source.newBuilder("python", main.toFile()).build()
        );

        try (PythonEnvironment environment = pythonProcessor.parse(sources, List.of(tempDir.toString()), null);
             PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
            ClassElement mainClass = processingEnvironment.classes().get("python.Main");
            assertNotNull(mainClass);

            FieldElement dependencyField = mainClass.getFields()
                .stream()
                .filter(field -> "dependency".equals(field.getName()))
                .findFirst()
                .orElseThrow();
            assertEquals("python.Dependency", dependencyField.getType().getName());
        }
    }

    @Test
    void testLocalConstantsResolveInAnnotationMembers() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            def micronaut_annotation(name, repeated=None):
                def decorator(func):
                    return func
                return decorator

            @micronaut_annotation("example.Marker")
            def Marker(*args, **kwargs):
                def decorator(func):
                    return func
                return decorator

            MARKER_VALUE = "resolved-local"

            @Marker(MARKER_VALUE)
            class Demo:
                pass
            """)) {
            ClassDef demo = environment.classes().get("Demo");
            assertNotNull(demo);

            DecoratorDef marker = demo.decorators()
                .stream()
                .filter(decorator -> "example.Marker".equals(decorator.annotationName()))
                .findFirst()
                .orElseThrow();
            assertEquals("resolved-local", marker.members().get("value"));
        }
    }

    @Test
    void testImportedConstantsResolveInAnnotationMembers(@TempDir Path tempDir) throws IOException {
        Path packagePath = tempDir.resolve("example/micronaut");
        Files.createDirectories(packagePath);
        Path constants = packagePath.resolve("constants.py");
        Path demo = packagePath.resolve("demo.py");
        Files.writeString(constants, """
            MARKER_VALUE = "resolved-import"
            """);
        Files.writeString(demo, """
            from .constants import MARKER_VALUE

            def micronaut_annotation(name, repeated=None):
                def decorator(func):
                    return func
                return decorator

            @micronaut_annotation("example.Marker")
            def Marker(*args, **kwargs):
                def decorator(func):
                    return func
                return decorator

            @Marker(MARKER_VALUE)
            class Demo:
                pass
            """);

        PythonAstParser pythonProcessor = new PythonAstParser();
        List<Source> sources = List.of(
            Source.newBuilder("python", demo.toFile()).build(),
            Source.newBuilder("python", constants.toFile()).build()
        );

        try (PythonEnvironment environment = pythonProcessor.parse(sources, List.of(tempDir.toString()), null)) {
            ClassDef demoClass = environment.classes().get("example.micronaut.Demo");
            assertNotNull(demoClass);

            DecoratorDef marker = demoClass.decorators()
                .stream()
                .filter(decorator -> "example.Marker".equals(decorator.annotationName()))
                .findFirst()
                .orElseThrow();
            assertEquals("resolved-import", marker.members().get("value"));
        }
    }

    @Test
    void testAbstractMethodDetection() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from abc import ABC, abstractmethod

            class AbstractClass(ABC):
                @abstractmethod
                def abstract_method(self, x: int) -> str:
                    \"\"\"This is an abstract method.\"\"\"
                    pass

                def concrete_method(self, y: float) -> bool:
                    \"\"\"This is a concrete method.\"\"\"
                    return True

                @abstractmethod
                def another_abstract_method(self) -> None:
                    pass
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                // Verify parsing completes successfully
                assertNotNull(environment);
                assertEquals(1, environment.classes().size());

                ClassDef abstractClassDef = environment.classes().get("AbstractClass");
                assertNotNull(abstractClassDef);
                assertEquals("AbstractClass", abstractClassDef.name());

                // Verify abstract methods are detected
                var abstractMethodDef = abstractClassDef.functions().stream()
                    .filter(func -> "abstract_method".equals(func.name()))
                    .findFirst();
                assertTrue(abstractMethodDef.isPresent(), "abstract_method should be present");
                assertTrue(abstractMethodDef.get().isAbstract(), "abstract_method should be marked as abstract");

                var anotherAbstractMethodDef = abstractClassDef.functions().stream()
                    .filter(func -> "another_abstract_method".equals(func.name()))
                    .findFirst();
                assertTrue(anotherAbstractMethodDef.isPresent(), "another_abstract_method should be present");
                assertTrue(anotherAbstractMethodDef.get().isAbstract(), "another_abstract_method should be marked as abstract");

                // Verify concrete method is not abstract
                var concreteMethodDef = abstractClassDef.functions().stream()
                    .filter(func -> "concrete_method".equals(func.name()))
                    .findFirst();
                assertTrue(concreteMethodDef.isPresent(), "concrete_method should be present");
                assertFalse(concreteMethodDef.get().isAbstract(), "concrete_method should not be marked as abstract");
            }
        }
    }

    private static PythonEnvironment buildEnv() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        PythonEnvironment environment = pythonProcessor.parse("""
            @micronaut_annotation("jakarta.inject.Singleton")
            def Singleton(*args, **kwargs):
                def decorator(func):
                    if not hasattr(func, '_micronaut_annotations'):
                        func._micronaut_annotations = []
                    annotation_data = {'name': 'jakarta.inject.Singleton'}
                    annotation_data['args'] = args
                    annotation_data['kwargs'] = kwargs
                    func._micronaut_annotations.append(annotation_data)
                    return func
                return decorator

            @micronaut_annotation("jakarta.inject.Scope")
            def Scope(*args, **kwargs):
                def decorator(func):
                    if not hasattr(func, '_micronaut_annotations'):
                        func._micronaut_annotations = []
                    annotation_data = {'name': 'jakarta.inject.Scope'}
                    annotation_data['args'] = args
                    annotation_data['kwargs'] = kwargs
                    func._micronaut_annotations.append(annotation_data)
                    return func
                return decorator

            @micronaut_annotation("jakarta.inject.Named")
            def Named(*args, **kwargs):
                def decorator(func):
                    if not hasattr(func, '_micronaut_annotations'):
                        func._micronaut_annotations = []
                    annotation_data = {'name': 'jakarta.inject.Named'}
                    annotation_data['args'] = args
                    annotation_data['kwargs'] = kwargs
                    func._micronaut_annotations.append(annotation_data)
                    return func
                return decorator

            def micronaut_annotation(name):
                return lambda func: func

            @Singleton
            @Named("myName")
            class MyClass:
                ""\"A simple example class""\"
                i = 12345

                def f(self):
                    return 'hello world'


            """);
        return environment;
    }

    @Test
    void testDocumentationParsing() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class DocumentedClass:
                \"\"\"This is a class with documentation.

                This class demonstrates various documentation features.
                \"\"\"
                def __init__(self, name: str, age: int = 25):
                    \"\"\"Initialize the documented class.

                    Args:
                        name (str): The name of the instance
                        age (int): The age of the instance, defaults to 25

                    Returns:
                        None
                    \"\"\"
                    self.name = name
                    self.age = age

                def documented_method(self, param1: str, param2: int = 10) -> bool:
                    \"\"\"A method with parameter documentation.

                    This method demonstrates parameter documentation extraction.

                    Parameters:
                        param1 (str): The first parameter description
                        param2 (int): The second parameter with default

                    Returns:
                        bool: Always returns True
                    \"\"\"
                    return True

                undocumented_field = "no docs"

                documented_field: str = "has docs"
                \"\"\"This field has documentation.\"\"\"
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                // Test class documentation
                ClassElement classElement = processingEnvironment.classes().get("DocumentedClass");
                assertNotNull(classElement);
                assertTrue(classElement instanceof PythonClassElement);

                PythonClassElement pythonClass = (PythonClassElement) classElement;

                // Test raw class documentation
                Optional<String> rawClassDoc = pythonClass.getDocumentation(false);
                assertTrue(rawClassDoc.isPresent());
                assertTrue(rawClassDoc.get().contains("This is a class with documentation"));

                // Test parsed class documentation (should exclude structured sections)
                Optional<String> parsedClassDoc = pythonClass.getDocumentation(true);
                assertTrue(parsedClassDoc.isPresent());
                String parsedClass = parsedClassDoc.get();
                assertTrue(parsedClass.contains("This is a class with documentation"));
                assertTrue(parsedClass.contains("This class demonstrates various documentation features"));
                // Should not contain the closing quotes
                assertFalse(parsedClass.contains("\"\"\""));

                // Test method documentation
                Optional<MethodElement> methodOpt = pythonClass.getEnclosedElements(ElementQuery.ALL_METHODS)
                    .stream()
                    .filter(m -> "documented_method".equals(m.getName()))
                    .findFirst();
                assertTrue(methodOpt.isPresent());
                PythonMethodElement method = (PythonMethodElement) methodOpt.get();

                // Test raw method documentation
                Optional<String> rawMethodDoc = method.getDocumentation(false);
                assertTrue(rawMethodDoc.isPresent());
                assertTrue(rawMethodDoc.get().contains("A method with parameter documentation"));

                // Test parsed method documentation
                Optional<String> parsedMethodDoc = method.getDocumentation(true);
                assertTrue(parsedMethodDoc.isPresent());
                String parsedMethod = parsedMethodDoc.get();
                assertTrue(parsedMethod.contains("A method with parameter documentation"));
                assertTrue(parsedMethod.contains("This method demonstrates parameter documentation extraction"));
                // Should stop before Parameters section
                assertFalse(parsedMethod.contains("Parameters:"));

                // Test parameter documentation
                ParameterElement[] params = method.getParameters();
                assertEquals(2, params.length);

                // Test param1 documentation
                ParameterElement param1 = params[0];
                Optional<String> param1Doc = param1.getDocumentation(false);
                assertTrue(param1Doc.isPresent());
                assertEquals("The first parameter description", param1Doc.get().trim());

                // Test param2 documentation
                ParameterElement param2 = params[1];
                Optional<String> param2Doc = param2.getDocumentation(false);
                assertTrue(param2Doc.isPresent());
                assertEquals("The second parameter with default", param2Doc.get().trim());

                // Test constructor parameter documentation
                Optional<MethodElement> constructorOpt = pythonClass.getPrimaryConstructor();
                assertTrue(constructorOpt.isPresent());
                MethodElement constructorElement = constructorOpt.get();

                ParameterElement[] constructorParams = constructorElement.getParameters();
                assertEquals(2, constructorParams.length);

                // Test constructor param documentation
                ParameterElement nameParam = constructorParams[0];
                Optional<String> nameParamDoc = nameParam.getDocumentation(false);
                assertTrue(nameParamDoc.isPresent());
                assertEquals("The name of the instance", nameParamDoc.get().trim());

                ParameterElement ageParam = constructorParams[1];
                Optional<String> ageParamDoc = ageParam.getDocumentation(false);
                assertTrue(ageParamDoc.isPresent());
                assertEquals("The age of the instance, defaults to 25", ageParamDoc.get().trim());

                // Test field documentation
                Optional<FieldElement> fieldOpt = pythonClass.getFields()
                    .stream()
                    .filter(f -> "documented_field".equals(f.getName()))
                    .findFirst();
                assertTrue(fieldOpt.isPresent());
                PythonFieldElement field = (PythonFieldElement) fieldOpt.get();

                // Test raw field documentation
                Optional<String> rawFieldDoc = field.getDocumentation(false);
                assertTrue(rawFieldDoc.isPresent());
                assertEquals("This field has documentation.", rawFieldDoc.get().trim());

                // Test parsed field documentation (should be same for fields)
                Optional<String> parsedFieldDoc = field.getDocumentation(true);
                assertTrue(parsedFieldDoc.isPresent());
                assertEquals("This field has documentation.", parsedFieldDoc.get().trim());

                // Test field without documentation
                Optional<FieldElement> undocumentedFieldOpt = pythonClass.getFields()
                    .stream()
                    .filter(f -> "undocumented_field".equals(f.getName()))
                    .findFirst();
                assertTrue(undocumentedFieldOpt.isPresent());
                PythonFieldElement undocumentedField = (PythonFieldElement) undocumentedFieldOpt.get();

                Optional<String> noDoc = undocumentedField.getDocumentation(false);
                assertFalse(noDoc.isPresent());
            }
        }
    }

    @Test
    void testElementQueryAPI() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestElementQuery:
                class_field = "value"

                instance_field: str = "instance"

                def public_method(self) -> str:
                    return "public"

                def _private_method(self) -> int:
                    return 42

                @staticmethod
                def static_method() -> bool:
                    return True

                def abstract_method(self):
                    pass
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment, null)) {
                ClassElement classElement = processingEnvironment.classes().get("TestElementQuery");
                assertNotNull(classElement);
                assertTrue(classElement instanceof PythonClassElement);

                PythonClassElement pythonClass = (PythonClassElement) classElement;

                // Test ALL_METHODS query
                List<MethodElement> allMethods = pythonClass.getEnclosedElements(ElementQuery.ALL_METHODS);
                assertEquals(4, allMethods.size(), "Should have 4 methods");

                // Test ALL_FIELDS query
                List<FieldElement> allFields = pythonClass.getFields();
                assertEquals(2, allFields.size(), "Should have 2 fields");

                // Test filtering by name
                List<MethodElement> publicMethods = pythonClass.getEnclosedElements(
                    ElementQuery.ALL_METHODS.named("public_method")
                );
                assertEquals(1, publicMethods.size(), "Should find public_method");
                assertEquals("public_method", publicMethods.get(0).getName());

                // Test filtering by modifier (only public)
                List<MethodElement> onlyPublicMethods = pythonClass.getEnclosedElements(
                    ElementQuery.ALL_METHODS.onlyAccessible()
                );
                // Should exclude _private_method
                assertTrue(onlyPublicMethods.stream().noneMatch(m -> m.getName().startsWith("_")),
                    "Should not include private methods");

                // Test only declared (no inherited)
                List<MethodElement> declaredMethods = pythonClass.getEnclosedElements(
                    ElementQuery.ALL_METHODS.onlyDeclared()
                );
                assertEquals(4, declaredMethods.size(), "Should have all declared methods");

                // Test typed filtering (methods returning string)
                List<MethodElement> stringMethods = pythonClass.getEnclosedElements(
                    ElementQuery.ALL_METHODS.typed(type -> "java.lang.String".equals(type.getName()))
                );
                assertEquals(1, stringMethods.size(), "Should find method returning string");
                assertEquals("public_method", stringMethods.get(0).getName());
            }
        }
    }

    @Test
    void testAnnotatedAttributeParsing() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from typing import Annotated

            class Fruit:
                name: str = "apple"
                weight: Annotated[float, Gt(0)] = 1.5
                count: Annotated[int, Min(1), Max(100)] = 10
                validated_name: Annotated[str, NotBlank] = "apple"

            # Define Gt, Min, Max, NotBlank as micronaut annotations for testing
            @micronaut_annotation("Gt")
            def Gt(value):
                return lambda: None

            @micronaut_annotation("Min")
            def Min(value):
                return lambda: None

            @micronaut_annotation("Max")
            def Max(value):
                return lambda: None

            @micronaut_annotation("NotBlank")
            def NotBlank():
                return lambda: None

            def micronaut_annotation(name):
                return lambda func: func
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                // Verify parsing completes successfully
                assertNotNull(environment);
                assertEquals(1, environment.classes().size());

                ClassDef fruitClass = environment.classes().get("Fruit");
                assertNotNull(fruitClass);
                assertEquals("Fruit", fruitClass.name());

                // Verify attributes are parsed
                assertEquals(4, fruitClass.attributes().size(), "Should parse 4 attributes");

                // Check weight attribute - should have full Annotated type and Gt decorator
                var weightAttr = fruitClass.attributes().stream()
                    .filter(attr -> "weight".equals(attr.name()))
                    .findFirst();
                assertTrue(weightAttr.isPresent(), "weight attribute should be parsed");
                assertEquals("Annotated[float, Gt(0)]", weightAttr.get().annotation(), "weight should have full annotation string");
                assertEquals("float", weightAttr.get().typeName().name(), "weight should have full annotation as typeName for now");
                assertEquals(1.5, (Double) weightAttr.get().value(), 0.01, "weight should have value 1.5");

                // Check that weight has Gt decorator
                List<DecoratorDef> weightDecorators = weightAttr.get().decorators();
                assertEquals(1, weightDecorators.size(), "weight should have 1 decorator");
                DecoratorDef gtDecorator = weightDecorators.get(0);
                assertEquals("Gt", gtDecorator.name(), "decorator should be Gt");
                assertEquals("Gt", gtDecorator.annotationName(), "annotation name should be Gt");
                assertTrue(gtDecorator.members().containsKey("value"), "Gt should have value member");
                var gtMemberValue = gtDecorator.members().get("value");
                assertEquals(0, gtMemberValue, "Gt value should be 0");

                // Check count attribute - should have extracted int type and Min/Max decorators
                var countAttr = fruitClass.attributes().stream()
                    .filter(attr -> "count".equals(attr.name()))
                    .findFirst();
                assertTrue(countAttr.isPresent(), "count attribute should be parsed");
                assertEquals("Annotated[int, Min(1), Max(100)]", countAttr.get().annotation(), "count should have full annotation string");
                assertEquals("int", countAttr.get().typeName().name(), "count should have full annotation as typeName for now");
                assertEquals(10, countAttr.get().value(), "count should have value 10");

                // Check that count has Min and Max decorators
                List<DecoratorDef> countDecorators = countAttr.get().decorators();
                assertEquals(2, countDecorators.size(), "count should have 2 decorators");

                // Find Min and Max decorators
                var minDecorator = countDecorators.stream()
                    .filter(d -> "Min".equals(d.name()))
                    .findFirst();
                assertTrue(minDecorator.isPresent(), "count should have Min decorator");
                assertEquals(1, minDecorator.get().members().get("value"), "Min value should be 1");

                var maxDecorator = countDecorators.stream()
                    .filter(d -> "Max".equals(d.name()))
                    .findFirst();
                assertTrue(maxDecorator.isPresent(), "count should have Max decorator");
                assertEquals(100, maxDecorator.get().members().get("value"), "Max value should be 100");

                // Test that PythonFieldElement creates correct annotation metadata
                ClassElement fruitElement = processingEnvironment.classes().get("Fruit");
                assertNotNull(fruitElement);
                assertInstanceOf(PythonClassElement.class, fruitElement);

                PythonClassElement fruitPythonClass = (PythonClassElement) fruitElement;

                // Get weight field
                FieldElement weightField = fruitPythonClass.getFields()
                    .stream()
                    .filter(f -> "weight".equals(f.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("weight field should be present"));

                assertInstanceOf(PythonFieldElement.class, weightField);
                PythonFieldElement weightPythonField = (PythonFieldElement) weightField;

                // Verify type resolution
                assertEquals("double", weightPythonField.getType().getName(), "weight field should resolve to double");

                // Verify annotation metadata is populated
                var annotationMetadata = weightField.getAnnotationMetadata();
                assertTrue(annotationMetadata.hasAnnotation("Gt"), "weight field should have Gt annotation");
                var gtValue = annotationMetadata.intValue("Gt", "value");
                assertTrue(gtValue.isPresent(), "Gt annotation should have value");
                assertEquals(0, gtValue.getAsInt(), "Gt annotation should have value 0");

                // Test count field with multiple annotations
                FieldElement countField = fruitPythonClass.getFields()
                    .stream()
                    .filter(f -> "count".equals(f.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("count field should be present"));

                var countAnnotationMetadata = countField.getAnnotationMetadata();
                assertTrue(countAnnotationMetadata.hasAnnotation("Min"), "count field should have Min annotation");
                assertTrue(countAnnotationMetadata.hasAnnotation("Max"), "count field should have Max annotation");

                var minValue = countAnnotationMetadata.intValue("Min", "value");
                assertTrue(minValue.isPresent(), "Min annotation should have value");
                assertEquals(1, minValue.getAsInt(), "Min annotation should have value 1");

                var maxValue = countAnnotationMetadata.intValue("Max", "value");
                assertTrue(maxValue.isPresent(), "Max annotation should have value");
                assertEquals(100, maxValue.getAsInt(), "Max annotation should have value 100");

                // Check validated_name attribute - should have NotBlank decorator (constraint-only)
                var validatedNameAttr = fruitClass.attributes().stream()
                    .filter(attr -> "validated_name".equals(attr.name()))
                    .findFirst();
                assertTrue(validatedNameAttr.isPresent(), "validated_name attribute should be parsed");
                assertEquals("Annotated[str, NotBlank]", validatedNameAttr.get().annotation(), "validated_name should have full annotation string");
                assertEquals("str", validatedNameAttr.get().typeName().name(), "validated_name should have full annotation as typeName");
                assertEquals("apple", validatedNameAttr.get().value(), "validated_name should have value 'apple'");

                // Check that validated_name has NotBlank decorator
                List<DecoratorDef> validatedNameDecorators = validatedNameAttr.get().decorators();
                assertEquals(1, validatedNameDecorators.size(), "validated_name should have 1 decorator");
                DecoratorDef notBlankDecorator = validatedNameDecorators.get(0);
                assertEquals("NotBlank", notBlankDecorator.name(), "decorator should be NotBlank");
                assertEquals("NotBlank", notBlankDecorator.annotationName(), "annotation name should be NotBlank");
                // NotBlank has no parameters, so members should be empty
                assertTrue(notBlankDecorator.members().isEmpty(), "NotBlank should have no members");

                // Test that PythonFieldElement creates correct annotation metadata for NotBlank
                FieldElement validatedNameField = fruitPythonClass.getFields()
                    .stream()
                    .filter(f -> "validated_name".equals(f.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("validated_name field should be present"));

                var validatedNameAnnotationMetadata = validatedNameField.getAnnotationMetadata();
                assertTrue(validatedNameAnnotationMetadata.hasAnnotation("NotBlank"), "validated_name field should have NotBlank annotation");
            }
        }
    }

    @Test
    void testAnnotatedFunctionArgumentParsing() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from typing import Annotated

            class FruitService:
                def process_fruit(self, name: str, weight: Annotated[float, Gt(0)], count: Annotated[int, Min(1), Max(100)] = 10) -> str:
                    return f"Processed {count} {name}(s) with total weight {weight}"

            # Define Gt, Min, Max as micronaut annotations for testing
            @micronaut_annotation("Gt")
            def Gt(value):
                return lambda: None

            @micronaut_annotation("Min")
            def Min(value):
                return lambda: None

            @micronaut_annotation("Max")
            def Max(value):
                return lambda: None

            def micronaut_annotation(name):
                return lambda func: func
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                // Verify parsing completes successfully
                assertNotNull(environment);
                assertEquals(1, environment.classes().size());

                ClassDef fruitServiceClass = environment.classes().get("FruitService");
                assertNotNull(fruitServiceClass);
                assertEquals("FruitService", fruitServiceClass.name());

                // Verify function is parsed
                assertEquals(1, fruitServiceClass.functions().size());
                FunctionDef processFruit = fruitServiceClass.functions().get(0);
                assertEquals("process_fruit", processFruit.name());

                // Verify function arguments
                ArgumentsDef args = processFruit.arguments();
                assertNotNull(args);
                assertEquals(3, args.arguments().size(), "Should have 3 arguments");

                // Check name argument - simple type
                ArgumentDef nameArg = args.arguments().get(0);
                assertEquals("name", nameArg.name());
                assertEquals("str", nameArg.annotation());
                assertEquals("str", nameArg.typeAnnotation().name());
                assertEquals(0, nameArg.decorators().size(), "name should have no decorators");

                // Check weight argument - should have full Annotated type and Gt decorator
                ArgumentDef weightArg = args.arguments().get(1);
                assertEquals("weight", weightArg.name());
                assertEquals("Annotated[float, Gt(0)]", weightArg.annotation(), "weight should have full annotation string");
                assertEquals("float", weightArg.typeAnnotation().name(), "weight should have extracted float type");

                // Check that weight has Gt decorator
                List<DecoratorDef> weightDecorators = weightArg.decorators();
                assertEquals(1, weightDecorators.size(), "weight should have 1 decorator");
                DecoratorDef gtDecorator = weightDecorators.get(0);
                assertEquals("Gt", gtDecorator.name(), "decorator should be Gt");
                assertEquals("Gt", gtDecorator.annotationName(), "annotation name should be Gt");
                assertTrue(gtDecorator.members().containsKey("value"), "Gt should have value member");
                var gtMemberValue = gtDecorator.members().get("value");
                assertEquals(0, gtMemberValue, "Gt value should be 0");

                // Check count argument - should have extracted int type and Min/Max decorators
                ArgumentDef countArg = args.arguments().get(2);
                assertEquals("count", countArg.name());
                assertEquals("Annotated[int, Min(1), Max(100)]", countArg.annotation(), "count should have full annotation string");
                assertEquals("int", countArg.typeAnnotation().name(), "count should have extracted int type");
                assertEquals(10, countArg.defaultValue(), "count should have default value 10");

                // Check that count has Min and Max decorators
                List<DecoratorDef> countDecorators = countArg.decorators();
                assertEquals(2, countDecorators.size(), "count should have 2 decorators");

                // Find Min and Max decorators
                var minDecorator = countDecorators.stream()
                    .filter(d -> "Min".equals(d.name()))
                    .findFirst();
                assertTrue(minDecorator.isPresent(), "count should have Min decorator");
                assertEquals(1, minDecorator.get().members().get("value"), "Min value should be 1");

                var maxDecorator = countDecorators.stream()
                    .filter(d -> "Max".equals(d.name()))
                    .findFirst();
                assertTrue(maxDecorator.isPresent(), "count should have Max decorator");
                assertEquals(100, maxDecorator.get().members().get("value"), "Max value should be 100");

                // Test that PythonParameterElement creates correct annotation metadata
                ClassElement fruitServiceElement = processingEnvironment.classes().get("FruitService");
                assertNotNull(fruitServiceElement);
                assertInstanceOf(PythonClassElement.class, fruitServiceElement);

                PythonClassElement fruitServicePythonClass = (PythonClassElement) fruitServiceElement;

                // Get the method
                MethodElement processFruitMethod = fruitServicePythonClass.getEnclosedElements(ElementQuery.ALL_METHODS)
                    .stream()
                    .filter(m -> "process_fruit".equals(m.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("process_fruit method should be present"));

                assertInstanceOf(PythonMethodElement.class, processFruitMethod);
                PythonMethodElement pythonMethod = (PythonMethodElement) processFruitMethod;

                // Verify method parameters have annotation metadata
                ParameterElement[] params = pythonMethod.getParameters();
                assertEquals(3, params.length, "Should have 3 parameters");

                // Test weight parameter annotations
                ParameterElement weightParam = params[1];
                assertInstanceOf(PythonParameterElement.class, weightParam);
                PythonParameterElement weightPythonParam = (PythonParameterElement) weightParam;

                // Verify type resolution
                assertEquals("double", weightPythonParam.getType().getName(), "weight parameter should resolve to double");

                // Verify annotation metadata is populated
                var weightAnnotationMetadata = weightParam.getAnnotationMetadata();
                assertTrue(weightAnnotationMetadata.hasAnnotation("Gt"), "weight parameter should have Gt annotation");
                var weightGtValue = weightAnnotationMetadata.intValue("Gt", "value");
                assertTrue(weightGtValue.isPresent(), "Gt annotation should have value");
                assertEquals(0, weightGtValue.getAsInt(), "Gt annotation should have value 0");

                // Test count parameter with multiple annotations
                ParameterElement countParam = params[2];
                var countAnnotationMetadata = countParam.getAnnotationMetadata();
                assertTrue(countAnnotationMetadata.hasAnnotation("Min"), "count parameter should have Min annotation");
                assertTrue(countAnnotationMetadata.hasAnnotation("Max"), "count parameter should have Max annotation");

                var countMinValue = countAnnotationMetadata.intValue("Min", "value");
                assertTrue(countMinValue.isPresent(), "Min annotation should have value");
                assertEquals(1, countMinValue.getAsInt(), "Min annotation should have value 1");

                var countMaxValue = countAnnotationMetadata.intValue("Max", "value");
                assertTrue(countMaxValue.isPresent(), "Max annotation should have value");
                assertEquals(100, countMaxValue.getAsInt(), "Max annotation should have value 100");
            }
        }
    }

    @Test
    void testDataclassClassVarsAreStaticAndNotConstructorArguments() {
        for (String annotation : List.of("ClassVar[str]", "Shared[str]", "typing.ClassVar[str]", "t.ClassVar[str]",
            "'ClassVar[str]'", "ClassVar")) {
            try (PythonEnvironment environment = new PythonAstParser().parse("""
                from dataclasses import dataclass
                from typing import ClassVar, ClassVar as Shared
                import typing
                import typing as t

                @dataclass
                class Contact:
                    name: str
                    kind: %s = "service"
                    VERSION: int = 1
                """.formatted(annotation))) {
                var contact = environment.classes().get("Contact");
                var kind = contact.attributes().get(1);
                assertTrue(kind.isStatic(), annotation);
                assertEquals(annotation.equals("ClassVar") ? "object" : "str", kind.typeName().name());
                assertEquals("service", kind.value());
                assertFalse(contact.attributes().get(2).isStatic(), "capitalization is not a static-field marker");
                assertEquals(List.of("name", "VERSION"), contact.constructor().arguments().arguments().stream()
                    .map(ArgumentDef::name).toList(), annotation);

                try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                    ClassElement element = processingEnvironment.classes().get("Contact");
                    assertEquals(List.of("kind"), element.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyStatic())
                        .stream().map(FieldElement::getName).toList(), annotation);
                    assertEquals(List.of("name", "VERSION"), element.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance())
                        .stream().map(FieldElement::getName).toList(), annotation);
                    assertEquals(List.of("name", "VERSION"), element.getBeanProperties().stream()
                        .map(PropertyElement::getName).toList(), annotation);
                    assertEquals(List.of("name", "kind", "VERSION"), element.getBeanProperties(
                        PropertyElementQuery.of(element).allowStaticProperties(true)).stream()
                        .map(PropertyElement::getName).toList(), annotation);
                    assertEquals(annotation.equals("ClassVar") ? "java.lang.Object" : "java.lang.String",
                        element.findField("kind").orElseThrow().getType().getName(), annotation);
                }
            }
        }
    }

    @Test
    void testDataclassClassVarDetectionRequiresTheTopLevelTypingType() {
        try (PythonEnvironment environment = new PythonAstParser().parse("""
            from dataclasses import dataclass
            from typing import Annotated, ClassVar as TypingClassVar
            from other_package import ClassVar as Foreign

            class ClassVar:
                pass

            Wrapped = Annotated[TypingClassVar[str], "not a class variable"]

            @dataclass
            class Contact:
                local: ClassVar = None
                foreign: Foreign[str] = "foreign"
                nested: list[TypingClassVar[str]] = None
                wrapped: Wrapped = "wrapped"
                VERSION: int = 1
            """)) {
            var contact = environment.classes().get("Contact");
            assertTrue(contact.attributes().stream().noneMatch(attribute -> attribute.isStatic()));
            assertEquals(List.of("local", "foreign", "nested", "wrapped", "VERSION"),
                contact.constructor().arguments().arguments().stream().map(ArgumentDef::name).toList());
        }
    }

    @Test
    void testDataclassClassVarsStayStaticAcrossInheritedOverrides() {
        try (PythonEnvironment environment = new PythonAstParser().parse("""
            from dataclasses import dataclass
            from typing import ClassVar

            @dataclass
            class Base:
                name: str
                kind: ClassVar[str] = "shared"

            @dataclass
            class Child(Base):
                kind = "changed"

            class Mid(Base):
                kind: str = "annotated change"

            @dataclass
            class Leaf(Mid):
                pass
            """)) {
            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                ClassElement child = processingEnvironment.classes().get("Child");
                FieldElement kind = child.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared()).stream()
                    .filter(field -> field.getName().equals("kind")).findFirst().orElseThrow();
                assertTrue(kind.isStatic());
                assertTrue(kind.getModifiers().contains(io.micronaut.inject.ast.ElementModifier.STATIC));
                assertEquals("changed", kind.getConstantValue());
                assertEquals(List.of("name"), java.util.Arrays.stream(child.getPrimaryConstructor().orElseThrow().getParameters())
                    .map(ParameterElement::getName).toList());
                assertEquals(List.of("name"), child.getBeanProperties().stream().map(PropertyElement::getName).toList());
                assertEquals(List.of("kind"), child.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyStatic().onlyDeclared()).stream()
                    .map(FieldElement::getName).toList());
                assertEquals(List.of("name"), child.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance()).stream()
                    .map(FieldElement::getName).toList());
                ClassElement mid = processingEnvironment.classes().get("Mid");
                assertTrue(mid.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared()).getFirst().isStatic());
                assertEquals(List.of("name"), processingEnvironment.classes().get("Leaf").getBeanProperties().stream()
                    .map(PropertyElement::getName).toList());
            }
        }
    }

    @Test
    void testDataclassAnnotatedDataInfersMappedEntity() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from dataclasses import dataclass
            from typing import Annotated
            from micronaut.data.annotation import Id, GeneratedValue

            @dataclass
            class Fruit:
                name: str
                id: Annotated[int | None, Id, GeneratedValue] = None
            """)) {
            var fruit = environment.classes().get("Fruit");
            var id = fruit.attributes().get(1);
            assertTrue(id.decorators().stream().anyMatch(d -> d.annotationName().equals("jakarta.annotation.Nullable")));
            assertEquals(List.of("io.micronaut.data.annotation.Id", "io.micronaut.data.annotation.GeneratedValue"),
                id.decorators().stream().map(DecoratorDef::annotationName)
                    .filter(name -> name.startsWith("io.micronaut.data.annotation.")).toList());
            assertTrue(id.hasDefaultValue(), "explicit None remains a default");
            assertNull(id.value());
            assertTrue(fruit.decorators().stream().anyMatch(d -> d.annotationName().equals("io.micronaut.data.annotation.MappedEntity")));
            assertFalse(fruit.decorators().stream().anyMatch(d -> d.annotationName().equals("io.micronaut.core.annotation.Introspected")),
                "MappedEntity supplies Data-specific introspection indexes");
        }
    }

    @Test
    void testDataclassAnnotatedDataIdentityDefaultsAndDtoControls() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            import dataclasses as dc
            from dataclasses import dataclass as data, field as f
            from typing import Annotated
            from other_package import dataclass as foreign_data
            from micronaut.data.annotation import Id, GeneratedValue, MappedEntity
            from micronaut.core.annotation import Introspected
            from jakarta.validation.constraints import Min

            STRATEGY = "SEQUENCE"

            @dc.dataclass
            class Entity:
                id: Annotated[int, Id, Min(0)] = dc.field(metadata={"help": object()})
                label: str = f(default="ready")
                tags: list[str] = f(default_factory=list)

            @MappedEntity("configured")
            @Introspected(excludes=["secret"])
            @data
            class Configured:
                id: Annotated[int | None, Id, GeneratedValue(value=STRATEGY,
                    definition="CREATE SEQUENCE fruit_seq", ref="fruit_seq")] = f(default=None)
                secret: str = "hidden"

            @data
            class Plain:
                id: int

            @data
            class Validated:
                id: Annotated[int, Min(0)]

            @data
            class Metadata:
                id: int = f(metadata={"data": {"id": True, "generated_value": True}, "third_party": object()})

            @foreign_data
            class ForeignClass:
                id: Annotated[int, Id]

            class NotDataclass:
                id: Annotated[int, Id]

            @data
            class Outer:
                id: int

                @dc.dataclass
                class Nested:
                    id: Annotated[int, Id]
            """)) {
            var entity = environment.classes().get("Entity");
            assertTrue(entity.decorators().stream().anyMatch(d -> d.annotationName().equals("io.micronaut.data.annotation.MappedEntity")));
            var id = entity.attributes().getFirst();
            assertFalse(id.hasDefaultValue());
            assertTrue(id.decorators().stream().anyMatch(d -> d.annotationName().equals("jakarta.validation.constraints.Min")));
            assertTrue(id.decorators().stream().anyMatch(d -> d.annotationName().equals("io.micronaut.data.annotation.Id")));
            assertEquals("ready", entity.attributes().get(1).value());
            assertEquals("list", entity.attributes().get(2).defaultFactoryName());
            var configured = environment.classes().get("Configured");
            assertEquals(1, configured.decorators().stream().filter(d -> d.annotationName().equals("io.micronaut.data.annotation.MappedEntity")).count());
            assertEquals(List.of("secret"), configured.decorators().stream()
                .filter(d -> d.annotationName().equals("io.micronaut.core.annotation.Introspected")).findFirst().orElseThrow().members().get("excludes"));
            var generation = configured.attributes().getFirst().decorators().stream()
                .filter(d -> d.annotationName().equals("io.micronaut.data.annotation.GeneratedValue")).findFirst().orElseThrow();
            assertEquals("SEQUENCE", generation.members().get("value"));
            assertEquals("fruit_seq", generation.members().get("ref"));
            assertEquals("CREATE SEQUENCE fruit_seq", generation.members().get("definition"));
            for (String name : List.of("Plain", "Validated", "Metadata", "ForeignClass", "NotDataclass", "Outer")) {
                assertFalse(environment.classes().get(name).decorators().stream()
                    .anyMatch(d -> d.annotationName().equals("io.micronaut.data.annotation.MappedEntity")), name);
            }
            assertTrue(environment.classes().get("Metadata").attributes().getFirst().decorators().isEmpty(),
                "dataclass field metadata does not declare Data annotations");
            assertTrue(environment.classes().get("Outer").nestedClasses().getFirst().decorators().stream()
                .anyMatch(d -> d.annotationName().equals("io.micronaut.data.annotation.MappedEntity")));
        }
    }

    @Test
    void testDataclassAnnotatedDataAliases() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from dataclasses import dataclass
            from typing import Annotated
            from micronaut.data.annotation import Id as Identity, GeneratedValue
            import micronaut.data.annotation as data

            @dataclass
            class Called:
                id: Annotated[int, Identity()]

            @dataclass
            class Module:
                id: Annotated[int, data.Id]

            @dataclass
            class ModuleCalled:
                id: Annotated[int, data.Id()]

            @dataclass
            class GeneratedOnly:
                value: Annotated[int, GeneratedValue]

            """)) {
            for (String name : List.of("Called", "Module", "ModuleCalled", "GeneratedOnly")) {
                assertTrue(environment.classes().get(name).decorators().stream()
                    .anyMatch(d -> d.annotationName().equals("io.micronaut.data.annotation.MappedEntity")), name);
            }
            var generated = environment.classes().get("GeneratedOnly").attributes().getFirst();
            assertFalse(generated.decorators().stream().anyMatch(d -> d.annotationName().equals("io.micronaut.data.annotation.Id")),
                "GeneratedValue does not imply Id");
        }
    }

    @Test
    void testDataclassFieldMetadataIsNotAValidationDsl() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from dataclasses import dataclass, field

            @dataclass
            class Contact:
                name: str = field(metadata={"validation": {"not_blank": True}})
                label: str = field(default="ready", metadata={"validation": {"not_blanc": True}})
            """)) {
            var contact = environment.classes().get("Contact");
            assertTrue(contact.attributes().stream().allMatch(a -> a.decorators().isEmpty()),
                "field metadata is available to other Python libraries, not interpreted as constraints");
            assertFalse(contact.attributes().getFirst().hasDefaultValue());
            assertEquals("ready", contact.attributes().get(1).value());
            assertTrue(contact.decorators().stream().anyMatch(d -> d.annotationName().equals("io.micronaut.core.annotation.Introspected")));
        }
    }

    @Test
    void testDataclassAnnotatedValidation() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from dataclasses import dataclass, field
            from typing import Annotated
            from jakarta.validation.constraints import NotBlank

            @dataclass
            class Contact:
                name: Annotated[str, NotBlank] = field(metadata={"help": "Contact name"})
            """)) {
            ClassDef contact = environment.classes().get("Contact");
            var field = contact.attributes().getFirst();
            assertEquals(List.of("jakarta.validation.constraints.NotBlank"),
                field.decorators().stream().map(DecoratorDef::annotationName).toList());
            assertFalse(field.hasDefaultValue(), "metadata-only field() is required");
            assertFalse(contact.constructor().arguments().arguments().getFirst().hasDefaultValue());
        }
    }

    @Test
    void testDataclassFieldDefaultsAndImportIdentity() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            import dataclasses as dc
            from dataclasses import dataclass as data, field as f
            from other_package import field as other_field, dataclass as other_dataclass
            from micronaut.core.annotation import Introspected as Inspect
            from typing import Annotated
            from jakarta.validation.constraints import NotBlank, Size, NotEmpty

            SHARED_OPTIONS = {"default": "shared"}

            @dc.dataclass
            class Contact:
                name: Annotated[str, NotBlank] = dc.field(metadata={"help": object()})
                optional: str | None = f(default=None)
                label: Annotated[str, Size(min=1)] = f(default="ready")
                tags: Annotated[list[str], NotEmpty] = f(default_factory=list)
                foreign: str = other_field(metadata={"help": "Other library"})

            @data
            class ThirdParty:
                first: str = f(metadata=OTHER_LIBRARY_METADATA)
                second: str = f(metadata={**OTHER_LIBRARY_METADATA})
                third: str = f(**options)
                fourth: str = f(**{"metadata": {"help": "Required"}})
                fifth: str = f(**SHARED_OPTIONS)
                sixth: str | None = f(**{"default": None})
                seventh: str = f(**{**{"default": "nested"}})

            @Inspect(excludes=["secret"])
            @data(frozen=True)
            class Configured:
                secret: str

            @other_dataclass
            class Foreign:
                name: str = f(metadata={"help": "Foreign dataclass"})

            class Plain:
                name: str = f(metadata={"help": "Plain class"})
            """)) {
            var contact = environment.classes().get("Contact");
            var fields = contact.attributes();
            assertEquals(List.of(false, true, true, true, true), fields.stream().map(a -> a.hasDefaultValue()).toList());
            assertNull(fields.get(1).value());
            assertEquals("ready", fields.get(2).value());
            assertEquals("list", fields.get(3).defaultFactoryName());
            assertTrue(fields.get(4).decorators().isEmpty(), "other libraries' field helpers do not carry Jakarta constraints");
            assertEquals(List.of(false, true, true, true, true), contact.constructor().arguments().arguments().stream().map(a -> a.hasDefaultValue()).toList());
            assertEquals(1, contact.decorators().stream().filter(d -> d.annotationName().equals("io.micronaut.core.annotation.Introspected")).count());
            var configured = environment.classes().get("Configured");
            assertTrue(configured.frozenDataclass());
            assertEquals("dataclass", configured.decorators().stream().filter(d -> d.annotationName().equals("dataclasses.dataclass")).findFirst().orElseThrow().name());
            assertEquals(1, configured.decorators().stream().filter(d -> d.annotationName().equals("io.micronaut.core.annotation.Introspected")).count());
            assertEquals(List.of("secret"), configured.decorators().stream().filter(d -> d.annotationName().equals("io.micronaut.core.annotation.Introspected")).findFirst().orElseThrow().members().get("excludes"));
            var thirdPartyFields = environment.classes().get("ThirdParty").attributes();
            assertTrue(thirdPartyFields.stream().noneMatch(a -> a.decorators().stream()
                .anyMatch(d -> d.annotationName().startsWith("jakarta.validation."))));
            assertEquals(List.of(false, false, true, false, true, true, true),
                thirdPartyFields.stream().map(a -> a.hasDefaultValue()).toList());
            assertFalse(thirdPartyFields.get(3).hasDefaultValue());
            assertEquals("shared", thirdPartyFields.get(4).value());
            assertNull(thirdPartyFields.get(5).value());
            assertEquals("nested", thirdPartyFields.get(6).value());
            for (String name : List.of("Foreign", "Plain")) {
                var ordinary = environment.classes().get(name);
                assertTrue(ordinary.decorators().stream().noneMatch(d -> d.annotationName().equals("io.micronaut.core.annotation.Introspected")));
                assertTrue(ordinary.attributes().getFirst().decorators().isEmpty());
                assertNull(ordinary.constructor());
            }
        }
    }

    @Test
    void testDataclassAnnotatedStandardConstraintCatalog() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from dataclasses import dataclass
            from typing import Annotated
            from jakarta.validation import Valid
            from jakarta.validation.constraints import (
                NotBlank, NotNull, Null, NotEmpty, Size, Min, Max, DecimalMin, DecimalMax,
                Positive, PositiveOrZero, Negative, NegativeOrZero, Digits, Pattern, Email,
                AssertTrue, AssertFalse, Past, PastOrPresent, Future, FutureOrPresent,
            )

            @dataclass
            class AllConstraints:
                value: Annotated[str,
                    NotBlank(message="required"), NotNull, Null, NotEmpty,
                    Size(min=1, max=20), Min(0), Max(9),
                    DecimalMin("0.001"), DecimalMax("9.99", inclusive=False),
                    Positive, PositiveOrZero, Negative, NegativeOrZero,
                    Digits(integer=2, fraction=3),
                    Pattern(regexp="[a-z]+", flags=[Pattern.Flag.CASE_INSENSITIVE]),
                    Email(regexp=".*example.com"), AssertTrue, AssertFalse,
                    Past, PastOrPresent, Future, FutureOrPresent, Valid]
            """)) {
            var decorators = environment.classes().get("AllConstraints").attributes().getFirst().decorators();
            assertEquals(23, decorators.size());
            assertEquals(23, decorators.stream().map(DecoratorDef::annotationName).distinct().count());
            assertTrue(decorators.stream().allMatch(d -> d.annotationName().startsWith("jakarta.validation.")));
            assertEquals(0, decorators.stream().filter(d -> d.name().equals("Min")).findFirst().orElseThrow().members().get("value"));
            assertEquals("0.001", decorators.stream().filter(d -> d.name().equals("DecimalMin")).findFirst().orElseThrow().members().get("value"));
            assertEquals(List.of("jakarta.validation.constraints.Pattern.Flag.CASE_INSENSITIVE"), decorators.stream().filter(d -> d.name().equals("Pattern")).findFirst().orElseThrow().members().get("flags"));
            assertNull(decorators.stream().filter(d -> d.name().equals("Valid")).findFirst().orElseThrow().repeatedName());
        }
    }

    @Test
    void testDataclassDefaultFactoryConstructorArgumentParsing() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from dataclasses import dataclass, field

            @dataclass
            class Contact:
                id: int | None
                name: str
                phones: list[str] = field(default_factory=list)
            """)) {

            ClassDef contactClass = environment.classes().get("Contact");
            assertNotNull(contactClass);
            assertEquals(3, contactClass.attributes().size());
            assertFalse(contactClass.attributes().get(0).hasDefaultValue());
            assertFalse(contactClass.attributes().get(1).hasDefaultValue());
            assertTrue(contactClass.attributes().get(2).hasDefaultValue());

            FunctionDef constructor = contactClass.constructor();
            assertNotNull(constructor);
            List<ArgumentDef> arguments = constructor.arguments().arguments();
            assertEquals(3, arguments.size());
            assertFalse(arguments.get(0).hasDefaultValue());
            assertFalse(arguments.get(1).hasDefaultValue());
            assertTrue(arguments.get(2).hasDefaultValue());
        }
    }

    @Test
    void testFieldBasedPropertySupport() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestFieldProperties:
                # Regular field properties
                name: str = "test"
                age: int = 25
                active: bool = True

                # Method (should not be a property)
                def method(self):
                    return "not a property"
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                ClassElement classElement = processingEnvironment.classes().get("TestFieldProperties");
                assertNotNull(classElement);
                assertInstanceOf(PythonClassElement.class, classElement);

                PythonClassElement pythonClass = (PythonClassElement) classElement;

                // Test getBeanProperties
                List<PropertyElement> properties = pythonClass.getBeanProperties();
                assertNotNull(properties, "getBeanProperties should return a list");

                // Debug: print what we found
                System.out.println("Found " + properties.size() + " properties:");
                properties.forEach(p -> System.out.println("  - " + p.getName() + " (" + p.getType().getName() + ")"));

                // Debug: check what's in the class definition
                ClassDef testClassDef = environment.classes().get("TestFieldProperties");
                System.out.println("ClassDef attributes: " + testClassDef.attributes().size());
                testClassDef.attributes().forEach(attr -> System.out.println("  - attr: " + attr.name() + " (" + attr.annotation() + ")"));
                System.out.println("ClassDef properties: " + testClassDef.properties().size());
                testClassDef.properties().forEach(prop -> System.out.println("  - prop: " + prop.name()));

                // Should find the field-based properties
                assertTrue(properties.size() >= 3, "Should find at least 3 field-based properties. Found: " + properties.size());

                // Find the name property
                PropertyElement nameProperty = properties.stream()
                    .filter(p -> "name".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("name property should be found"));

                assertEquals("java.lang.String", nameProperty.getType().getName(), "name property should have String type");
                assertEquals(PropertyElement.AccessKind.METHOD, nameProperty.getReadAccessKind(), "name should be METHOD access");
                assertEquals(PropertyElement.AccessKind.METHOD, nameProperty.getWriteAccessKind(), "name should be METHOD write access");

                // Should have a field and synthetic read/write methods
                assertFalse(nameProperty.getField().isPresent(), "fields are inaccessible, accessible through synthetic methods");
                assertTrue(nameProperty.getReadMethod().isPresent(), "name property should have synthetic read method");
                assertTrue(nameProperty.getWriteMethod().isPresent(), "name property should have synthetic write method");

                // Find the age property
                PropertyElement ageProperty = properties.stream()
                    .filter(p -> "age".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("age property should be found"));

                assertEquals("int", ageProperty.getType().getName(), "age property should have int type");

                // Find the active property
                PropertyElement activeProperty = properties.stream()
                    .filter(p -> "active".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("active property should be found"));

                assertEquals("boolean", activeProperty.getType().getName(), "active property should have boolean type");
            }
        }
    }

    @Test
    void testPropertyDecoratorSupport() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestPropertyDecorators:
                _price = 0.0  # backing field

                @property
                def price(self) -> float:
                    '''Get the current price.'''
                    return self._price

                @price.setter
                def price(self, value: float):
                    '''Set the price.'''
                    if value >= 0:
                        self._price = value

                @property
                def read_only_name(self) -> str:
                    '''Read-only name property.'''
                    return "readonly"

                # Regular field
                description: str = "test"
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                ClassElement classElement = processingEnvironment.classes().get("TestPropertyDecorators");
                assertNotNull(classElement);
                assertInstanceOf(PythonClassElement.class, classElement);

                PythonClassElement pythonClass = (PythonClassElement) classElement;

                // Test getBeanProperties
                List<PropertyElement> properties = pythonClass.getBeanProperties();
                assertNotNull(properties, "getBeanProperties should return a list");

                // Should find properties
                assertTrue(properties.size() >= 3, "Should find at least 3 properties");

                // Test price property (has both getter and setter)
                PropertyElement priceProperty = properties.stream()
                    .filter(p -> "price".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("price property should be found"));

                assertEquals("double", priceProperty.getType().getName(), "price property should have double type");
                assertEquals(PropertyElement.AccessKind.METHOD, priceProperty.getReadAccessKind(), "price read should be METHOD access");
                assertEquals(PropertyElement.AccessKind.METHOD, priceProperty.getWriteAccessKind(), "price write should be METHOD access");

                // Should have both read and write methods
                assertTrue(priceProperty.getReadMethod().isPresent(), "price property should have read method");
                assertTrue(priceProperty.getWriteMethod().isPresent(), "price property should have write method");

                // Test read method details
                MethodElement readMethod = priceProperty.getReadMethod().get();
                assertEquals("price", readMethod.getName(), "read method should be named price");
                assertEquals("double", readMethod.getReturnType().getName(), "read method should return double");

                // Test write method details
                MethodElement writeMethod = priceProperty.getWriteMethod().get();
                assertEquals("price", writeMethod.getName(), "write method should be named price");
                assertEquals(1, writeMethod.getParameters().length, "write method should have 1 parameter");
                assertEquals("double", writeMethod.getParameters()[0].getType().getName(), "write method parameter should be double");

                // Test read-only property
                PropertyElement nameProperty = properties.stream()
                    .filter(p -> "read_only_name".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("read_only_name property should be found"));

                assertEquals("java.lang.String", nameProperty.getType().getName(), "read_only_name property should have String type");
                assertEquals(PropertyElement.AccessKind.METHOD, nameProperty.getReadAccessKind(), "read_only_name read should be METHOD access");
                assertNull(nameProperty.getWriteAccessKind(), "read_only_name should not have write access");

                assertTrue(nameProperty.getReadMethod().isPresent(), "read_only_name property should have read method");
                assertFalse(nameProperty.getWriteMethod().isPresent(), "read_only_name property should not have write method");
                assertFalse(nameProperty.getField().isPresent(), "read_only_name property should not have field");

                assertTrue(nameProperty.isReadOnly(), "read_only_name should be read-only");
                assertFalse(nameProperty.isWriteOnly(), "read_only_name should not be write-only");

                // Test documentation
                Optional<String> nameDoc = nameProperty.getDocumentation(true);
                assertTrue(nameDoc.isPresent(), "read_only_name should have documentation");
                assertEquals("Read-only name property.", nameDoc.get().trim());

                // Test field-based property
                PropertyElement descProperty = properties.stream()
                    .filter(p -> "description".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("description property should be found"));

                assertEquals("java.lang.String", descProperty.getType().getName(), "description property should have String type");
                assertEquals(PropertyElement.AccessKind.METHOD, descProperty.getReadAccessKind(), "description should be METHOD access");
                assertFalse(descProperty.getField().isPresent(), "skip fields because they are inaccessible");
                assertTrue(descProperty.getReadMethod().isPresent(), "description should have synthetic read method");
            }
        }
    }

    @Test
    void testPropertySetterCarriesConfigurationBuilderMetadata() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            from micronaut.context.annotation import ConfigurationBuilder

            class EngineConfig:
                _spark_plug: SparkPlugBuilder = None

                @property
                def spark_plug(self) -> SparkPlugBuilder:
                    return self._spark_plug

                @spark_plug.setter
                @ConfigurationBuilder(prefixes="with", configurationPrefix="spark-plug")
                def spark_plug(self, spark_plug: SparkPlugBuilder) -> None:
                    self._spark_plug = spark_plug

            class SparkPlugBuilder:
                pass
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                ClassElement classElement = processingEnvironment.classes().get("EngineConfig");
                assertNotNull(classElement);
                assertInstanceOf(PythonClassElement.class, classElement);

                PythonClassElement pythonClass = (PythonClassElement) classElement;
                List<PropertyElement> properties = pythonClass.getBeanProperties();
                PropertyElement sparkPlug = properties.stream()
                    .filter(p -> "spark_plug".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("spark_plug property should be found"));

                assertEquals(1, properties.size());
                assertEquals("spark_plug", sparkPlug.getReadMethod().orElseThrow().getName());
                assertEquals("spark_plug", sparkPlug.getWriteMethod().orElseThrow().getName());
                assertTrue(sparkPlug.hasAnnotation("io.micronaut.context.annotation.ConfigurationBuilder"));
                assertTrue(
                    pythonClass.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())
                        .stream()
                        .noneMatch(method -> "spark_plug".equals(method.getName()))
                );
            }
        }
    }

    @Test
    void testPropertyElementWithQuery() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        try (PythonEnvironment environment = pythonProcessor.parse("""
            class TestPropertyQuery:
                # Regular field
                name: str = "test"

                # Property with getter and setter
                @property
                def age(self) -> int:
                    return 25

                @age.setter
                def age(self, value: int):
                    pass

                # Read-only property
                @property
                def readonly(self) -> str:
                    return "readonly"
            """)) {

            try (PythonProcessingEnvironment processingEnvironment = new PythonProcessingEnvironment(environment)) {
                ClassElement classElement = processingEnvironment.classes().get("TestPropertyQuery");
                assertNotNull(classElement);
                assertInstanceOf(PythonClassElement.class, classElement);

                PythonClassElement pythonClass = (PythonClassElement) classElement;

                // Test getBeanProperties with default query
                List<PropertyElement> allProperties = pythonClass.getBeanProperties();
                assertNotNull(allProperties);
                assertTrue(allProperties.size() >= 1, "Should find at least 1 property");

                PropertyElementQuery allPropertiesQuery = PropertyElementQuery.of(pythonClass.getAnnotationMetadata())
                    .accessKinds(Set.of(BeanProperties.AccessKind.FIELD, BeanProperties.AccessKind.METHOD));
                List<PropertyElement> queriedProperties = pythonClass.getBeanProperties(allPropertiesQuery);

                assertNotNull(queriedProperties);
                assertEquals(allProperties.size(), queriedProperties.size(), "Query results should match default");

                // Test PropertyElementQuery filtering
                testPropertyElementQueryFiltering(pythonClass);

                // Results should be the same
                assertEquals(allProperties.size(), queriedProperties.size(), "Query results should match default");

                // Test property details
                PropertyElement ageProperty = allProperties.stream()
                    .filter(p -> "age".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("age property should be found"));

                assertFalse(ageProperty.isReadOnly(), "age should not be read-only");
                assertFalse(ageProperty.isWriteOnly(), "age should not be write-only");

                // Test read/write type information
                Optional<ClassElement> readType = ageProperty.getReadType();
                assertTrue(readType.isPresent(), "age should have read type");
                assertEquals("int", readType.get().getName());

                Optional<ClassElement> writeType = ageProperty.getWriteType();
                assertTrue(writeType.isPresent(), "age should have write type");
                assertEquals("int", writeType.get().getName());

                // Test member access
                Optional<? extends MemberElement> readMember = ageProperty.getReadMember();
                assertTrue(readMember.isPresent(), "age should have read member");
                assertTrue(readMember.get() instanceof MethodElement, "read member should be a method");

                Optional<? extends MemberElement> writeMember = ageProperty.getWriteMember();
                assertTrue(writeMember.isPresent(), "age should have write member");
                assertTrue(writeMember.get() instanceof MethodElement, "write member should be a method");

                // Test readonly property
                PropertyElement readonlyProperty = allProperties.stream()
                    .filter(p -> "readonly".equals(p.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("readonly property should be found"));

                assertTrue(readonlyProperty.isReadOnly(), "readonly should be read-only");
                assertFalse(readonlyProperty.isWriteOnly(), "readonly should not be write-only");

                Optional<? extends MemberElement> readonlyWriteMember = readonlyProperty.getWriteMember();
                assertFalse(readonlyWriteMember.isPresent(), "readonly should not have write member");
            }
        }
    }

    private static void testPropertyElementQueryFiltering(PythonClassElement pythonClass) {
        // First, get all properties to understand what we have
        List<PropertyElement> allProperties = pythonClass.getBeanProperties();
        System.out.println("All properties found:");
        allProperties.forEach(p -> {
            String accessKind = p.getReadAccessKind() + "/" + (p.getWriteAccessKind() != null ? p.getWriteAccessKind() : "null");
            System.out.println("  - " + p.getName() + " (" + accessKind + ")");
        });

        // Test includes filtering
        PropertyElementQuery includesQuery = PropertyElementQuery.of(pythonClass.getAnnotationMetadata())
            .includes(Set.of("name", "age"));
        List<PropertyElement> includedProperties = pythonClass.getBeanProperties(includesQuery);
        assertEquals(2, includedProperties.size(), "Should include only name and age");
        assertTrue(includedProperties.stream().anyMatch(p -> "name".equals(p.getName())), "Should include name");
        assertTrue(includedProperties.stream().anyMatch(p -> "age".equals(p.getName())), "Should include age");

        // Test excludes filtering
        PropertyElementQuery excludesQuery = PropertyElementQuery.of(pythonClass.getAnnotationMetadata())
            .excludes(Set.of("readonly"));
        List<PropertyElement> excludedProperties = pythonClass.getBeanProperties(excludesQuery);
        assertFalse(excludedProperties.stream().anyMatch(p -> "readonly".equals(p.getName())), "Should exclude readonly");

        // Test static properties filtering - should exclude static properties
        PropertyElementQuery noStaticQuery = PropertyElementQuery.of(pythonClass.getAnnotationMetadata())
            .allowStaticProperties(false);
        List<PropertyElement> noStaticProperties = pythonClass.getBeanProperties(noStaticQuery);
        // All our test properties are non-static, so size should remain the same
        assertEquals(allProperties.size(), noStaticProperties.size(), "Should include all non-static properties");
    }
    /**
     * The run time strips a leading "io." from every Java package
     * (context-python/.../micronaut_java_imports.py), so io.swagger.v3.oas.annotations is imported from
     * Python as swagger.v3.oas.annotations. The compiler restored the prefix only for micronaut.*, which
     * left every other io. library unresolvable -- and unresolvable annotations are dropped silently.
     *
     * <p>The stand-in here is io.example.oas.SampleJavaType; the visitor context below deliberately
     * resolves only the io.-prefixed spelling, which is the situation a real compile classpath presents.
     */
    @Test
    void testImportOfAnIoPackageOtherThanMicronautResolvesToTheIoPrefixedName() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        VisitorContext visitorContext = ioPrefixedVisitorContext();

        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContext, """
            from example.oas import SampleJavaType

            class Demo:
                def index(self, sample: SampleJavaType | None = None) -> dict:
                    return {}
            """);

        assertTrue(
            transformResult.runtimeCode().contains("SampleJavaType = java.type('io.example.oas.SampleJavaType')"),
            transformResult.runtimeCode()
        );
    }

    /**
     * The same asymmetry on the package lookup, which backs a wildcard import.
     */
    @Test
    void testWildcardImportOfAnIoPackageOtherThanMicronautResolves() {
        PythonAstParser pythonProcessor = new PythonAstParser();
        VisitorContext visitorContext = ioPrefixedVisitorContext();

        PythonAstParser.TransformResult transformResult = pythonProcessor.transform(visitorContext, """
            from example.oas import *

            class Demo:
                def index(self, sample: SampleJavaType | None = None) -> dict:
                    return {}
            """);

        assertTrue(
            transformResult.runtimeCode().contains("java.type('io.example.oas.SampleJavaType')"),
            transformResult.runtimeCode()
        );
    }

    /**
     * A visitor context that knows io.example.oas.SampleJavaType and nothing else -- in particular it
     * does not answer to the "example.oas" spelling Python uses.
     */

    @Test
    void definitionsKeepTheirOriginalPositionsThroughTheTransform(@TempDir Path directory) throws Exception {
        // the two annotation imports become generated decorator functions hoisted to the top of the
        // module, which used to shift every line number the processor saw
        String source = """
            from typing import Annotated

            from jakarta.inject import Singleton
            from micronaut.context.annotation import Executable, Parameter
            from java.util import ArrayList


            @Singleton
            class Greeter:
                greeting: str = "hello"
                count = 0; nämé: str = "é"

                def __init__(self, service: Annotated[str, Parameter]):
                    self.service = service

                @Executable
                def greet(self, name: str, *rest: str) -> str:
                    return self.greeting + name

                @property
                def label(self) -> str:
                    return "x"
            """;
        Path file = Files.writeString(directory.resolve("greeter.py"), source);
        Source pythonSource = Source.newBuilder("python", file.toFile()).build();
        VisitorContext visitorContext = visitorContextResolving(Map.of(
            "jakarta.inject.Singleton", jakarta.inject.Singleton.class,
            "io.micronaut.context.annotation.Executable", io.micronaut.context.annotation.Executable.class,
            "io.micronaut.context.annotation.Parameter", io.micronaut.context.annotation.Parameter.class,
            "java.util.ArrayList", java.util.ArrayList.class
        ));
        PythonAstParser parser = new PythonAstParser();
        try {
            List<PythonAstParser.TransformResult> transformed = parser.transform(visitorContext, List.of(directory.toString()), pythonSource);
            assertTrue(transformed.get(0).code().contains("def Singleton("));
            try (PythonEnvironment environment = parser.parseTransformed(transformed, List.of(directory.toString()), visitorContext)) {
                ClassDef greeter = environment.classes().get("python.Greeter");
                assertNotNull(greeter);
                // the source reports its real path (/private/var rather than /var on macOS)
                String path = pythonSource.getPath();

                assertEquals(new SourceSpan(path, 9, 1, 22, 19), greeter.span());
                DecoratorDef singleton = greeter.decorators().get(0);
                assertEquals("jakarta.inject.Singleton", singleton.annotationName());
                assertEquals(new SourceSpan(path, 8, 2, 8, 11), singleton.span());

                AttributeDef greeting = greeter.attributes().stream().filter(attribute -> attribute.name().equals("greeting")).findFirst().orElseThrow();
                assertEquals(new SourceSpan(path, 10, 5, 10, 28), greeting.span());
                // columns count characters, not the UTF-8 bytes the AST counts
                AttributeDef accented = greeter.attributes().stream().filter(attribute -> attribute.name().equals("nämé")).findFirst().orElseThrow();
                assertEquals(new SourceSpan(path, 11, 16, 11, 31), accented.span());
                AttributeDef service = greeter.attributes().stream().filter(attribute -> attribute.name().equals("service")).findFirst().orElseThrow();
                assertEquals(new SourceSpan(path, 14, 9, 14, 31), service.span());

                FunctionDef greet = greeter.functions().stream().filter(function -> function.name().equals("greet")).findFirst().orElseThrow();
                // a function starts at its def line, its decorators are located separately
                assertEquals(new SourceSpan(path, 17, 5, 18, 36), greet.span());
                assertEquals(new SourceSpan(path, 16, 6, 16, 16), greet.decorators().get(0).span());
                assertEquals(new SourceSpan(path, 17, 21, 17, 30), greet.arguments().arguments().get(0).span());
                // *rest is located at its name, after the star
                ArgumentDef rest = greet.arguments().arguments().get(1);
                assertTrue(rest.variadic());
                assertEquals(new SourceSpan(path, 17, 33, 17, 42), rest.span());
                assertEquals(new SourceSpan(path, 13, 5, 14, 31), greeter.constructor().span());
                assertEquals(new SourceSpan(path, 21, 5, 22, 19), greeter.properties().get(0).span());
                assertEquals(new SourceSpan(path, 21, 5, 22, 19), greeter.properties().get(0).getter().span());

                // the generated decorator functions have no position in the source
                DecoratorDef generated = environment.decorators().get("jakarta.inject.Singleton");
                assertNotNull(generated);
                assertNull(generated.span());
            }
        } finally {
            parser.close();
        }
    }

    @Test
    void definitionsOfInlineSourcesAreLocatedByName() {
        try (PythonEnvironment environment = new PythonAstParser().parse("""
            class Plain:
                value: int = 1
            """)) {
            ClassDef plain = environment.classes().get("Plain");
            assertEquals(new SourceSpan("Unknown", 1, 1, 2, 19), plain.span());
        }
    }

    @Test
    void definitionsOfCrLfSourcesAreLocatedByLine() {
        // a module annotation invoked through a name imported from a Java package, in a source with Windows line endings
        String source = String.join("\r\n",
            "from micronaut.test.extensions.junit5.annotation import MicronautTest",
            "",
            "MicronautTest()",
            "",
            "def test_handler(first: str, *rest: str) -> None:",
            "    pass",
            "");
        try (PythonEnvironment environment = new PythonAstParser().parse(source, "example")) {
            ScriptDef script = environment.scripts().get("example.Unknown");
            assertNotNull(script);
            assertEquals(new SourceSpan("Unknown", 1, 1, 7, 1), script.span());

            DecoratorDef micronautTest = script.decorators().getFirst();
            assertEquals("io.micronaut.test.extensions.junit5.annotation.MicronautTest", micronautTest.annotationName());
            assertEquals(new SourceSpan("Unknown", 3, 1, 3, 16), micronautTest.span());

            FunctionDef handler = script.functions().getFirst();
            assertEquals(new SourceSpan("Unknown", 5, 1, 6, 9), handler.span());
            assertEquals(new SourceSpan("Unknown", 5, 18, 5, 28), handler.arguments().arguments().get(0).span());
            assertEquals(new SourceSpan("Unknown", 5, 31, 5, 40), handler.arguments().arguments().get(1).span());
        }
    }

    private static VisitorContext ioPrefixedVisitorContext() {
        return (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName())
                    && args != null
                    && args.length >= 1
                    && "io.example.oas.SampleJavaType".equals(args[0])) {
                    return Optional.of(ClassElement.of(io.example.oas.SampleJavaType.class));
                }
                if ("getClassElements".equals(method.getName())) {
                    if (args != null && args.length >= 1 && "io.example.oas".equals(args[0])) {
                        return new ClassElement[] { ClassElement.of(io.example.oas.SampleJavaType.class) };
                    }
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );
    }

    private static VisitorContext visitorContextResolving(Map<String, Class<?>> classes) {
        return (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "toString" -> "testVisitorContext";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    };
                }
                if ("getClassElement".equals(method.getName()) && args != null && args.length >= 1 && classes.containsKey((String) args[0])) {
                    return Optional.of(ClassElement.of(classes.get((String) args[0])));
                }
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );
    }
}
