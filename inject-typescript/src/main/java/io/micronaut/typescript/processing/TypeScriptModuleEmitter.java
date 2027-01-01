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

import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.typescript.compiler.TypeScriptModel.JavaImport;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Rewrites emitted JavaScript modules for Java interop (Java base classes, annotation and interface naming, and
 * {@code @EveryLoop} registration) and writes the {@code META-INF/micronaut/typescript/*} and native-image reachability
 * metadata resources.
 */
@Internal
final class TypeScriptModuleEmitter {

    private static final String META_INF = "META-INF/";
    // where the runtime looks for the modules and for what they import from Java, below META-INF
    private static final String MODULES_PATH = "micronaut/typescript/modules";
    private static final String JAVA_IMPORTS = "micronaut/typescript/java.imports";
    // the modules of the test files, which the condition of the run time looks for
    private static final String TEST_FILES = "micronaut/typescript/test.files";
    // where a native image looks for what it is told of the application, below META-INF
    private static final String NATIVE_IMAGE = "native-image/";
    private static final String NATIVE_IMAGE_METADATA = "/reachability-metadata.json";
    // the function of the run time that gives what a class extends in place of a Java class
    private static final String JAVA_BASE_FUNCTION = "__micronautJavaBase";
    private static final String JAVA_TYPE_FUNCTION = "__micronautJavaType";
    // what a module calls with the prototype of a class whose methods are marked @EveryLoop, and the annotation
    private static final String EVERY_LOOP_FUNCTION = "__micronautEveryLoop";
    private static final String EVERY_LOOP = "io.micronaut.context.typescript.EveryLoop";
    // an import of names from a java: specifier in emitted JavaScript, and any mention of such a specifier
    private static final Pattern EMITTED_JAVA_IMPORT = Pattern.compile("\\bimport\\s*\\{([^}]*)}\\s*from\\s*[\"']java:([^\"']+)[\"']");
    // a specifier of Java where a module names one: after from, after import, or as what import() and require() are given
    private static final Pattern JAVA_SPECIFIER = Pattern.compile("\\b(?:from|import|require)\\s*\\(?\\s*[\"']java:([^\"']+)[\"']");
    // a constant the emitted JavaScript declares with the helper that declares a Java interface
    private static final Pattern JAVA_INTERFACE_CONSTANT = Pattern.compile("\\bconst\\s+(\\w+)\\s*=\\s*(?:\\(0,\\s*)?[\\w$.]*javaInterface\\)?\\(");

    private final List<Module> modules;
    private final Map<String, String> javaScript;
    private final Map<String, String> sourceLines;
    // what the emitted JavaScript says of the Java it reaches, for the metadata of a native image
    private final Set<String> emittedMembers = new HashSet<>();
    private final Set<String> importedJavaTypes = new LinkedHashSet<>();
    private final Set<String> constructedJavaTypes = new LinkedHashSet<>();
    // what the JavaScript of each module that is written now says, by the path of the module
    private final Map<String, Set<String>> emittedImportsOf = new HashMap<>();
    private final Map<String, Set<String>> emittedMembersOf = new HashMap<>();
    private boolean aggregatesUnchanged;

    TypeScriptModuleEmitter(List<Module> modules, Map<String, String> javaScript, Map<String, String> sourceLines) {
        this.modules = modules;
        this.javaScript = javaScript;
        this.sourceLines = sourceLines;
    }

    boolean aggregatesUnchanged() {
        return aggregatesUnchanged;
    }

    Set<String> emittedImportsOf(String modulePath) {
        return emittedImportsOf.getOrDefault(modulePath, Set.of());
    }

    Set<String> emittedMembersOf(String modulePath) {
        return emittedMembersOf.getOrDefault(modulePath, Set.of());
    }

    // The path a module is imported by at run time, for the path of its source: /app/books.js for app/books.ts
    static String modulePathOf(String source) {
        return "/" + (source.endsWith(".ts") ? source.substring(0, source.length() - 3) : source) + ".js";
    }

    static boolean stillHasJavaType(TypeScriptProcessingEnvironment current, String name) {
        Type type = current.types().get(name);
        return type != null && current.hasJavaType(type);
    }

    void writeTestFiles(TypeScriptProcessingEnvironment current, List<String> testModules, Map<String, String> aggregates) {
        if (!testModules.isEmpty()) {
            // the run time starts for test files where the application has no bean written in TypeScript
            writeResource(current, TEST_FILES, String.join("\n", testModules) + "\n");
            aggregates.put("tests", META_INF + TEST_FILES);
        }
    }

    // Writes what the runtime loads: the JavaScript of every module, and what the modules import from Java. The
    // module of a java: specifier is generated at run time from these names, so nothing is discovered there.
    void writeModules(TypeScriptProcessingEnvironment current, @Nullable TypeScriptIncrement increment, List<Module> everyModule, Map<String, String> aggregates) {
        if (nothingEmitted(increment)) {
            return;
        }
        Set<String> emittedImports = new HashSet<>();
        // the types each module declares, and of its classes those that extend a Java class
        Map<String, List<Type>> typesOf = new HashMap<>();
        current.types().values().forEach(type -> typesOf.computeIfAbsent(current.modulePath(type.qualifiedName()), ignored -> new ArrayList<>()).add(type));
        Map<String, List<TypeScriptClassElement>> javaBasesOf = new HashMap<>();
        for (TypeScriptClassElement element : current.classElements()) {
            if (element.directJavaBase() != null) {
                javaBasesOf.computeIfAbsent(current.modulePath(element.getName()), ignored -> new ArrayList<>()).add(element);
            }
        }
        javaScript.forEach((path, source) -> {
            List<Type> types = typesOf.getOrDefault(path, List.of());
            String written = everyLoopMethods(path, namingAnnotations(extendingJavaBases(path, source, javaBasesOf.getOrDefault(path, List.of()), current), types, current), types);
            Set<String> imports = emittedJavaImports(written);
            Set<String> members = TypeScriptNativeImage.memberNames(written);
            emittedImportsOf.put(path, imports);
            emittedMembersOf.put(path, members);
            emittedImports.addAll(imports);
            emittedMembers.addAll(members);
            writeResource(current, MODULES_PATH + path, written);
        });
        // beside each module, which line of the TypeScript every line of it was emitted for
        sourceLines.forEach((path, table) -> writeResource(current, MODULES_PATH + path + ".lines", table));
        // and what the modules that are not written now said when they were
        if (increment != null) {
            boolean same = increment.modulesOnly();
            for (String path : increment.sources().keySet()) {
                TypeScriptIncrement.Facts kept = increment.kept().get(path);
                String modulePath = modulePathOf(path);
                if (emittedImportsOf.containsKey(modulePath)) {
                    same = same && kept != null && kept.imports().equals(emittedImportsOf.get(modulePath)) && kept.members().equals(emittedMembersOf.get(modulePath));
                } else if (kept != null) {
                    emittedImports.addAll(kept.imports());
                    emittedMembers.addAll(kept.members());
                }
            }
            if (same) {
                // the modules import and read what they did: what is written from all of them is as it was
                aggregatesUnchanged = true;
                return;
            }
        }
        JavaVisitorContext javaVisitorContext = current.java();
        Set<String> imports = new LinkedHashSet<>();
        for (Module module : everyModule) {
            for (JavaImport imported : module.javaImports()) {
                String qualifiedName = imported.packageName() + "." + imported.name();
                importedJavaTypes.add(qualifiedName);
                if (!emittedImports.contains(imported.packageName() + " " + imported.name()) && !emittedImports.contains(imported.packageName() + " *")) {
                    // a name the source uses as a type only, which the compiler left out of the JavaScript: its
                    // module need not look the class up when it loads
                    continue;
                }
                ClassElement type = javaVisitorContext.getClassElement(qualifiedName).orElse(null);
                if (type == null) {
                    continue;
                }
                String kind = importKind(type);
                imports.add(kind + " " + imported.packageName() + " " + imported.name());
                if (kind.equals("type")) {
                    constructedJavaTypes.add(qualifiedName);
                } else {
                    // The types and the constants an annotation declares, as Mapper.Mapping. An annotation is a function
                    // at run time, which has them only if it is given them; a Java class has its own by itself.
                    for (FieldElement declared : JavaObjectMethods.members(type, ElementQuery.ALL_FIELDS)) {
                        if (declared.isPublic() && declared.isStatic()) {
                            imports.add("constant " + imported.packageName() + " " + imported.name() + "." + declared.getName());
                        }
                    }
                    for (ClassElement declared : type.getEnclosedElements(ElementQuery.of(ClassElement.class))) {
                        if (declared.isPublic()) {
                            imports.add(importKind(declared) + " " + imported.packageName() + " " + imported.name() + "." + declared.getSimpleName().substring(declared.getSimpleName().lastIndexOf('$') + 1));
                        }
                    }
                }
            }
        }
        writeResource(current, JAVA_IMPORTS, String.join("\n", imports) + "\n");
        aggregates.put("imports", META_INF + JAVA_IMPORTS);
    }

    // Writes what a native image is told of the Java that the JavaScript reaches. It is written in the second round,
    // when the Java types of the TypeScript ones are there to be read. A build that names its group and module has
    // the file under those names, apart from a file the project keeps there itself.
    void writeNativeImageMetadata(TypeScriptProcessingEnvironment current, @Nullable TypeScriptIncrement increment, Map<String, String> stubSources,
                                  Set<String> functionTypeNames, Map<String, String> aggregates) {
        JavaVisitorContext javaVisitorContext = current.java();
        if (nothingEmitted(increment) || "false".equalsIgnoreCase(javaVisitorContext.getOptions().get(TypeScriptBeanDefinitionProcessor.WRITE_NATIVE_IMAGE_METADATA))) {
            return;
        }
        // the Java types that stand for the TypeScript ones, and not what else is written for them
        List<String> written = new ArrayList<>(current.types().keySet().stream().filter(stubSources::containsKey).toList());
        if (increment != null) {
            // and those that were written for the sources that are not compiled now
            increment.sources().forEach((path, module) -> {
                Set<String> stubs = increment.kept().getOrDefault(path, TypeScriptIncrement.Facts.NONE).stubs();
                module.types().stream().map(Type::qualifiedName).filter(name -> stubs.contains(name) && !stubSources.containsKey(name)).forEach(written::add);
            });
            // and of those written for types of the sources compiled before, the Java type of each type itself
            increment.library().forEach((javaType, type) -> {
                if (javaType.equals(type) && !stubSources.containsKey(javaType) && stillHasJavaType(current, type)) {
                    written.add(javaType);
                }
            });
        }
        String metadata = TypeScriptNativeImage.metadata(javaVisitorContext.getElements(), javaVisitorContext.getTypes(), written,
            importedJavaTypes, constructedJavaTypes, emittedMembers, functionTypeNames);
        Map<String, String> options = javaVisitorContext.getOptions();
        String group = options.get(VisitorContext.MICRONAUT_PROCESSING_GROUP);
        String module = options.get(VisitorContext.MICRONAUT_PROCESSING_MODULE);
        String path = NATIVE_IMAGE + (group == null ? TypeScriptNativeImage.DEFAULT_GROUP : group) + "/"
            + (module == null ? TypeScriptNativeImage.nameOf(metadata) : module + "-typescript") + NATIVE_IMAGE_METADATA;
        writeResource(current, path, metadata);
        aggregates.put("native", META_INF + path);
    }

    /**
     * The names a module of emitted JavaScript imports from Java, each as its package and name, as in
     * {@code jakarta.inject Singleton}. A package the module refers to otherwise than by a list of names, as a
     * namespace import or a re-export, is given as its package and {@code *}: every name imported from it is kept.
     *
     * @param javaScript The emitted JavaScript of a module
     * @return The imported Java package and symbol names
     */
    static Set<String> emittedJavaImports(String javaScript) {
        Set<String> names = new HashSet<>();
        Set<Integer> named = new HashSet<>();
        // what a comment or a string has is no import
        EmittedJavaScript code = EmittedJavaScript.read(javaScript);
        Matcher imports = EMITTED_JAVA_IMPORT.matcher(javaScript);
        while (imports.find()) {
            if (!code.isCode(imports.start())) {
                continue;
            }
            named.add(imports.start(2));
            for (String element : imports.group(1).split(",")) {
                String[] words = element.strip().split("\\s+");
                if (!words[0].isEmpty() && !words[0].equals("type")) {
                    names.add(imports.group(2) + " " + words[0]);
                }
            }
        }
        Matcher specifiers = JAVA_SPECIFIER.matcher(javaScript);
        while (specifiers.find()) {
            if (code.isCode(specifiers.start()) && !named.contains(specifiers.start(1))) {
                names.add(specifiers.group(1) + " *");
            }
        }
        return names;
    }

    // Whether the compilation has no module: none is written now, and none was written before
    private boolean nothingEmitted(@Nullable TypeScriptIncrement increment) {
        return javaScript.isEmpty() && (increment == null || increment.sources().size() <= modules.size());
    }

    // JavaScript cannot extend a Java class. Where a class names one, the module is made to extend what stands in for
    // it at run time: the build knows the name of the class, and wraps what the emitted class declaration extends.
    private static String extendingJavaBases(String path, String source, List<TypeScriptClassElement> classes, TypeScriptProcessingEnvironment current) {
        String module = source;
        for (TypeScriptClassElement element : classes) {
            Matcher declaration = Pattern
                .compile("\\bclass\\s+" + Pattern.quote(element.getSimpleName()) + "\\s+extends\\s+([^{]+?)\\s*\\{")
                .matcher(module);
            // the declaration itself, and not one a comment or a string has
            EmittedJavaScript code = EmittedJavaScript.read(module);
            boolean found = declaration.find();
            while (found && !code.isCode(declaration.start())) {
                found = declaration.find();
            }
            if (!found) {
                current.visitorContext().fail("The class [" + element.getName() + "] extends a Java class, but its declaration was not found in the JavaScript the compiler "
                    + "emitted for [" + path + "]", element);
                continue;
            }
            module = module.substring(0, declaration.start(1)) + JAVA_BASE_FUNCTION + "(" + declaration.group(1) + ")" + module.substring(declaration.end(1));
        }
        return module;
    }

    // An annotation that TypeScript declares is a function at run time. Its module tells it the Java type the build
    // wrote for it, which is what the annotation is where a Java method takes a class. So is an interface declared
    // with javaInterface, and so is an abstract class that is an interface to Java, whose bean the framework
    // implements: no object of it exists in JavaScript by which the class would be known.
    private static String namingAnnotations(String source, List<Type> types, TypeScriptProcessingEnvironment current) {
        StringBuilder named = new StringBuilder();
        for (Type type : types) {
            boolean declaredInterface = type.kind() == TypeKind.INTERFACE && type.methods().isEmpty() && type.fields().isEmpty()
                && JAVA_INTERFACE_CONSTANT.matcher(source).results().anyMatch(found -> found.group(1).equals(type.name()));
            if (type.isAnnotation() || declaredInterface || current.isConfigurationInterface(type)) {
                named.append("typeof ").append(JAVA_TYPE_FUNCTION).append(" === \"function\" && ").append(JAVA_TYPE_FUNCTION).append('(')
                    .append(type.name()).append(", \"").append(type.qualifiedName()).append("\");\n");
            }
        }
        return named.isEmpty() ? source : source + (source.endsWith("\n") ? "" : "\n") + named;
    }

    // A method marked @EveryLoop runs on every loop when Java calls it. So that a call from TypeScript does too, the
    // module hands the run time the prototype of the class and the names of such methods, which it sends to the Java
    // object of the bean. A static method goes through what calls the static methods of the class, which the
    // module and the export name of the class tell the run time of; a class its module does not export has none.
    private static String everyLoopMethods(String path, String source, List<Type> types) {
        StringBuilder marked = new StringBuilder();
        for (Type type : types) {
            if (!type.isClass()) {
                continue;
            }
            String names = everyLoopNames(type, false);
            String staticNames = type.exportName() == null ? "" : everyLoopNames(type, true);
            if (!names.isEmpty() || !staticNames.isEmpty()) {
                marked.append("typeof ").append(EVERY_LOOP_FUNCTION).append(" === \"function\" && ").append(EVERY_LOOP_FUNCTION).append('(')
                    .append(type.name()).append(".prototype, [").append(names).append("], ").append(type.name()).append(", [").append(staticNames)
                    .append("], \"").append(path).append("\", \"").append(type.exportName() == null ? "" : type.exportName()).append("\");\n");
            }
        }
        return marked.isEmpty() ? source : source + (source.endsWith("\n") ? "" : "\n") + marked;
    }

    private static String everyLoopNames(Type type, boolean statics) {
        return type.methods().stream()
            .filter(method -> method.isStatic() == statics && method.annotations().stream().anyMatch(annotation -> annotation.name().equals(EVERY_LOOP)))
            .map(method -> "\"" + method.name() + "\"")
            .distinct()
            .collect(Collectors.joining(", "));
    }

    // What a name imported from Java is at run time: an annotation that is applied as it is or called, one that is
    // always called because its value is a class, or a Java type
    private static String importKind(ClassElement type) {
        if (!type.isAssignable(Annotation.class)) {
            return "type";
        }
        for (MethodElement member : type.getEnclosedElements(ElementQuery.ALL_METHODS.named("value"))) {
            ClassElement value = member.getReturnType();
            if ((value.isArray() ? value.fromArray() : value).getName().equals(Class.class.getName())) {
                return "factory";
            }
        }
        return "annotation";
    }

    private static void writeResource(TypeScriptProcessingEnvironment current, String path, String content) {
        try {
            Optional<GeneratedFile> file = current.visitorContext().visitMetaInfFile(path, Element.EMPTY_ELEMENT_ARRAY);
            if (file.isPresent()) {
                file.get().write(writer -> writer.write(content));
            }
        } catch (IOException e) {
            current.java().fail("Failed to write " + path + ": " + e.getMessage(), null);
        }
    }
}
