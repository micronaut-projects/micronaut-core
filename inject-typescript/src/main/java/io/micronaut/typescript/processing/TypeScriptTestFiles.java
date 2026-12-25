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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.compiler.JavaNames;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes a Java class for each test file written against Vitest, so that whatever runs the tests of a build finds
 * the file as it finds a test written in Java. A test file declares no class: it calls {@code describe} and
 * {@code it} as it is imported, and only Vitest's runner knows its tests, once it has run. The class is therefore a
 * test of JUnit with one method, a factory that runs the file inside the application and returns what Vitest
 * reported as dynamic tests.
 *
 * <p>A file is a test file by its name, as Vitest decides it: {@code .test.ts} or {@code .spec.ts}. A class of the file
 * that is marked {@code @MicronautTest} and has no tests of its own says how the application of the file is configured:
 * the annotations JUnit and Micronaut Test read from a test are written on the Java class of the file.</p>
 */
@Internal
final class TypeScriptTestFiles {

    static final String MICRONAUT_TEST = "io.micronaut.test.extensions.junit5.annotation.MicronautTest";
    private static final String VITEST_RUN = "io.micronaut.context.typescript.vitest.VitestRun";
    private static final String TEST_FACTORY = "org.junit.jupiter.api.TestFactory";
    private static final String TRANSACTION_MODE = "transactionMode";
    private static final ClassTypeDef APPLICATION_CONTEXT = ClassTypeDef.of("io.micronaut.context.ApplicationContext");
    private static final TypeDef DYNAMIC_NODES = TypeDef.parameterized(ClassTypeDef.of("java.util.stream.Stream"), ClassTypeDef.of("org.junit.jupiter.api.DynamicNode"));
    private static final List<String> SUFFIXES = List.of(".test.ts", ".spec.ts");

    private TypeScriptTestFiles() {
    }

    /**
     * @param fileName The name of a source file, with or without directories
     * @return Whether Vitest takes it for a test file
     */
    static boolean isTestFile(String fileName) {
        return SUFFIXES.stream().anyMatch(fileName::endsWith);
    }

    /**
     * @param modules The sources of the compilation
     * @param typeNames The names of the Java types written for the classes of the sources, which a class written
     *     here must not take
     * @param environment The types of the sources
     * @param context The context of the compilation, for the class path and for what there is to say
     * @param owners Receives the module each class is written for, by the name of the class
     * @return A class for each test file
     */
    static List<ObjectDef> generate(List<Module> modules, Set<String> typeNames, TypeScriptProcessingEnvironment environment, VisitorContext context,
                                    Map<String, Module> owners) {
        List<ObjectDef> classes = new ArrayList<>();
        Set<String> taken = new HashSet<>(typeNames);
        boolean runnable = true;
        for (Module module : modules) {
            String fileName = module.fileName().replace('\\', '/');
            String file = fileName.substring(fileName.lastIndexOf('/') + 1);
            if (!isTestFile(file)) {
                continue;
            }
            if (classes.isEmpty() && runnable) {
                // said once: without these on the class path the files are compiled and nothing runs them
                for (String required : List.of(VITEST_RUN, MICRONAUT_TEST, TEST_FACTORY)) {
                    if (context.getClassElement(required).isEmpty()) {
                        context.warn("The tests of [" + file + "] and of every other test file are not run: " + required
                            + " is not on the class path. They need micronaut-context-typescript-vitest, Micronaut Test and JUnit.", null);
                        runnable = false;
                        break;
                    }
                }
            }
            if (!runnable) {
                continue;
            }
            if (module.packageName().isEmpty()) {
                // the class that runs the tests of a file is a bean, and a bean has a package: said here with the file,
                // where the bean itself is a class the developer never wrote
                // said at a class of the file, whose place in the source the message names
                environment.visitorContext().fail("The test file [" + file + "] is directly under its source directory. Move it into a directory below it: "
                    + "the directory is the package of the class that runs its tests, and a bean of Micronaut cannot be in the default package.",
                    module.types().isEmpty() ? null : environment.classElement(module.types().get(0)));
                continue;
            }
            String base = file.substring(0, file.lastIndexOf('.'));
            String directory = module.packageName().replace('.', '/');
            String path = directory + "/" + base;
            String name = module.packageName() + "." + identifier(base);
            while (!taken.add(name)) {
                name += "_";
            }
            owners.put(name, module);
            classes.add(testClass(name, path + ".ts", "/" + path + ".js", configuration(module, environment)));
        }
        return classes;
    }

    /**
     * @param type A type of the sources
     * @param environment The types of the sources
     * @return Whether it says how the application of a test file written against Vitest is configured, and is nothing
     *     else: no bean, and no class the run time is told of, which would load the test file to reach it
     */
    static boolean isConfiguration(Type type, TypeScriptProcessingEnvironment environment) {
        return type.isClass() && isTestModule(environment.modulePath(type.qualifiedName())) && !environment.isTest(type)
            && type.annotations().stream().anyMatch(annotation -> annotation.name().equals(MICRONAUT_TEST));
    }

    /**
     * @param modulePath The path of a module
     * @return Whether it is that of a test file, which Vitest alone loads
     */
    static boolean isTestModule(String modulePath) {
        return modulePath.endsWith(".test.js") || modulePath.endsWith(".spec.js");
    }

    /**
     * @param modules The sources of the compilation
     * @return The absolute path of the module of each test file, as the run time imports it
     */
    static List<String> testModules(List<Module> modules) {
        List<String> paths = new ArrayList<>();
        for (Module module : modules) {
            String fileName = module.fileName().replace('\\', '/');
            String file = fileName.substring(fileName.lastIndexOf('/') + 1);
            if (isTestFile(file)) {
                String directory = module.packageName().replace('.', '/');
                String base = file.substring(0, file.lastIndexOf('.'));
                paths.add("/" + (directory.isEmpty() ? base : directory + "/" + base) + ".js");
            }
        }
        return paths;
    }

    // The annotations that configure the application a test file runs in, of the class of the file that carries them
    private static List<AnnotationDef> configuration(Module module, TypeScriptProcessingEnvironment environment) {
        List<Type> configuring = module.types().stream()
            .filter(type -> isConfiguration(type, environment))
            .toList();
        if (configuring.size() > 1) {
            environment.visitorContext().fail("The test file [" + module.fileName() + "] has more than one class marked @MicronautTest, " + configuring.get(0).name() + " and "
                + configuring.get(1).name() + ", and its tests run in one application", environment.classElement(configuring.get(1)));
        }
        if (configuring.isEmpty()) {
            return List.of(withSeparateTransactions(AnnotationDef.builder(ClassTypeDef.of(MICRONAUT_TEST)).build()));
        }
        TypeScriptAnnotationStubs annotations = new TypeScriptAnnotationStubs(environment);
        Type configuration = configuring.get(0);
        for (Annotation annotation : configuration.annotations()) {
            if (!isReadFromClassOfFile(annotation, environment)) {
                environment.visitorContext().warn("The annotation @" + annotation.name() + " of the class [" + configuration.name() + "] has no effect: the class configures the "
                    + "application of its test file, for which the annotations of Micronaut Test and of JUnit are read, @Property, @PropertySource and @Requires",
                    environment.classElement(configuration));
            }
        }
        return configuration.annotations().stream()
            .filter(annotation -> isReadFromClassOfFile(annotation, environment))
            .map(annotation -> annotation.name().equals(MICRONAUT_TEST) ? withSeparateTransactions(annotations.annotation(annotation)) : annotations.annotation(annotation))
            .toList();
    }

    // Whether an annotation does what it says on the Java class of a file: that is a test, and a bean, which Micronaut
    // Test skips where the requirements of the bean are not met
    private static boolean isReadFromClassOfFile(Annotation annotation, TypeScriptProcessingEnvironment environment) {
        return environment.isReadFromTestClass(annotation.name()) || annotation.name().equals("io.micronaut.context.annotation.Requires");
    }

    // The one method of a file is the factory, which returns while Vitest still runs the tests: a transaction that
    // Micronaut Test began before the method and ended after it, as it does for a single transaction, would be over as
    // the tests use it. With separate transactions an interceptor begins and ends one around a call, and VitestRun calls
    // the interceptors around each test. A test and its hooks share a transaction there, whatever the class that
    // configures the file says of the mode.
    private static AnnotationDef withSeparateTransactions(AnnotationDef written) {
        AnnotationDef.AnnotationDefBuilder builder = AnnotationDef.builder(written.getType());
        written.getValues().forEach((member, value) -> {
            if (!member.equals(TRANSACTION_MODE)) {
                builder.addMember(member, value);
            }
        });
        ClassTypeDef mode = ClassTypeDef.of("io.micronaut.test.annotation.TransactionMode");
        return builder.addMember(TRANSACTION_MODE, mode.getStaticField("SEPARATE_TRANSACTIONS", mode)).build();
    }

    private static ClassDef testClass(String name, String source, String module, List<AnnotationDef> configuration) {
        FieldDef context = FieldDef.builder("context", APPLICATION_CONTEXT).addModifiers(Modifier.PRIVATE, Modifier.FINAL).build();
        ClassDef.ClassDefBuilder builder = ClassDef.builder(name).addModifiers(Modifier.PUBLIC);
        configuration.forEach(builder::addAnnotation);
        return builder
            .addAnnotation(AnnotationDef.builder(ClassTypeDef.of("org.junit.jupiter.api.DisplayName")).addMember("value", source).build())
            .addField(context)
            .addMethod(MethodDef.constructor()
                .addModifiers(Modifier.PUBLIC)
                .addParameter("context", APPLICATION_CONTEXT)
                .build((aThis, parameters) -> aThis.field(context).assign(parameters.get(0))))
            .addMethod(MethodDef.builder("tests")
                .addModifiers(Modifier.PUBLIC)
                .addAnnotation(AnnotationDef.builder(ClassTypeDef.of(TEST_FACTORY)).build())
                .returns(DYNAMIC_NODES)
                .build((aThis, parameters) -> ClassTypeDef.of(VITEST_RUN)
                    .invokeStatic("run", DYNAMIC_NODES, aThis.field(context), ExpressionDef.constant(module))
                    .returning()))
            .build();
    }

    // The name of a file as the name of a class: greeter.test becomes greeter_test
    private static String identifier(String base) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            name.append(i == 0 ? (Character.isJavaIdentifierStart(c) ? c : '_') : (JavaNames.isPart(c) ? c : '_'));
        }
        String identifier = name.toString();
        return SourceVersion.isKeyword(identifier) ? identifier + "_" : identifier;
    }
}
