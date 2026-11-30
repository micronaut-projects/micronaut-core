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

import io.micronaut.annotation.processing.AbstractInjectAnnotationProcessor;
import io.micronaut.context.annotation.ClassImport;
import io.micronaut.context.annotation.Mixin;
import io.micronaut.context.visitor.VisitorUtils;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.processing.BeanDefinitionCreatorFactory;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.processing.definition.DefaultElementBeanDefinitionBuilderFactory;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.writer.AbstractBeanDefinitionBuilder;
import io.micronaut.inject.writer.ByteCodeWriterUtils;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.polyglot.processing.GuestTypeElementVisitors;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.typescript.compiler.JavaScriptCatchBlocks;
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.JavaImport;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.typings.JavaApiTypings;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Writes the bean definitions of the TypeScript classes of an application, in a Java compilation. In the first round
 * it builds Micronaut's elements from the model of the sources and writes the Java type that stands for each
 * TypeScript type. The compiler compiles those, and in the second round the bean definition of each class is written
 * from its element, as the Java processor does for the elements of a Java source.
 */
@Experimental
public final class TypeScriptBeanDefinitionProcessor extends AbstractInjectAnnotationProcessor {

    /**
     * The processor option that stops the messages about state that every event loop has its own copy of, when set to
     * {@code false}.
     */
    public static final String LOOP_STATE_MESSAGES = "micronaut.typescript.loop.state.messages";

    /**
     * The processor option that leaves out what a native image is told of the modules, when set to {@code false}. A
     * development mode sets it: the file changes with the names a module reads, and where the build names no module
     * it is named by what it holds, so that an edit of a method would add a file and remove one.
     */
    public static final String WRITE_NATIVE_IMAGE_METADATA = "micronaut.typescript.native.metadata";

    private static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    private static final String CONFIGURATION_BUILDER = "io.micronaut.context.annotation.ConfigurationBuilder";
    private static final String SERDEABLE = "io.micronaut.serde.annotation.Serdeable";
    private static final String LOOP_LOCAL = "io.micronaut.context.typescript.LoopLocal";
    private static final String ONE_OBJECT = "io.micronaut.context.typescript.OneObject";
    // where the runtime looks for the modules and for what they import from Java, below META-INF
    private static final String MODULES = "micronaut/typescript/modules";
    private static final String JAVA_IMPORTS = "micronaut/typescript/java.imports";
    // the modules of the test files, which the condition of the run time looks for
    private static final String TEST_FILES = "micronaut/typescript/test.files";
    // where a native image looks for what it is told of the application, below META-INF
    private static final String NATIVE_IMAGE = "native-image/";
    private static final String NATIVE_IMAGE_METADATA = "/reachability-metadata.json";
    // the function of the run time that gives what a class extends in place of a Java class
    private static final String JAVA_BASE_FUNCTION = "__micronautJavaBase";
    private static final String CAUGHT_FUNCTION = "__micronautCaught";
    private static final String REPEATABLE = "java.lang.annotation.Repeatable";
    private static final String JAVA_TYPE_FUNCTION = "__micronautJavaType";
    // what a module calls with the prototype of a class whose methods are marked @EveryLoop, and the annotation
    private static final String EVERY_LOOP_FUNCTION = "__micronautEveryLoop";
    private static final String EVERY_LOOP = "io.micronaut.context.typescript.EveryLoop";
    // what makes Micronaut call a method, or put advice around it
    private static final List<String> ADVISING = List.of("io.micronaut.context.annotation.Executable", "io.micronaut.aop.InterceptorBinding",
        "io.micronaut.aop.InterceptorBindingDefinitions", "io.micronaut.aop.Around", "io.micronaut.aop.Introduction", "io.micronaut.aop.Adapter");
    // a constant the emitted JavaScript declares with the helper that declares a Java interface
    // an import of names from a java: specifier in emitted JavaScript, and any mention of such a specifier
    private static final java.util.regex.Pattern EMITTED_JAVA_IMPORT = java.util.regex.Pattern.compile("\\bimport\\s*\\{([^}]*)}\\s*from\\s*[\"']java:([^\"']+)[\"']");
    // a specifier of Java where a module names one: after from, after import, or as what import() and require() are given
    private static final java.util.regex.Pattern JAVA_SPECIFIER = java.util.regex.Pattern.compile("\\b(?:from|import|require)\\s*\\(?\\s*[\"']java:([^\"']+)[\"']");
    private static final java.util.regex.Pattern JAVA_INTERFACE_CONSTANT = java.util.regex.Pattern.compile("\\bconst\\s+(\\w+)\\s*=\\s*(?:\\(0,\\s*)?[\\w$.]*javaInterface\\)?\\(");
    private static final String SINGLETON = "jakarta.inject.Singleton";
    private static final String DEFAULT_SCOPE = "io.micronaut.context.annotation.DefaultScope";
    private static final String ADVICE = "Keep state that every request must see in a Java bean. The option " + LOOP_STATE_MESSAGES + "=false stops these messages";

    private final List<Module> modules;
    private final List<Module> library;
    private final Map<String, String> javaScript;
    private final Map<String, String> sourceLines;
    private final @Nullable Consumer<ClassElement> classElements;
    private final Set<String> written = new HashSet<>();
    private final Map<String, String> stubSources = new LinkedHashMap<>();
    // what the emitted JavaScript says of the Java it reaches, for the metadata of a native image
    private final Set<String> emittedMembers = new HashSet<>();
    private final Set<String> importedJavaTypes = new LinkedHashSet<>();
    private final Set<String> constructedJavaTypes = new LinkedHashSet<>();
    private Map<String, JavaApiTypings.FunctionType> functionTypes = Map.of();
    private @Nullable TypeScriptProcessingEnvironment environment;
    private TypeScriptProcessingExtensions extensions = TypeScriptProcessingExtensions.NONE;
    private boolean processed;
    // what a compilation of some of the sources says of all of them, and what this one leaves for the next
    private @Nullable TypeScriptIncrement increment;
    private final Map<String, TypeScriptIncrement.Facts> facts = new LinkedHashMap<>();
    private final Map<String, String> owners = new LinkedHashMap<>();
    private final Map<String, String> aggregates = new LinkedHashMap<>();
    private final Set<String> visitedOutputs = new LinkedHashSet<>();
    private boolean visitedAll;
    // what the JavaScript of each module that is written now says, by the path of the module
    private final Map<String, Set<String>> emittedImportsOf = new HashMap<>();
    private final Map<String, Set<String>> emittedMembersOf = new HashMap<>();
    // the Java types written for each source, by its path, and what each TypeScript type is given a view of
    private final Map<String, Set<String>> stubsOf = new HashMap<>();
    private Map<String, Set<String>> viewedBy = Map.of();
    private boolean aggregatesUnchanged;
    // the Java types the output has for types of the sources compiled before, each with the type it was written for
    private final Map<String, String> libraryStubs = new java.util.TreeMap<>();
    private @Nullable Path output;

    /**
     * @param modules The model of the TypeScript sources
     */
    public TypeScriptBeanDefinitionProcessor(List<Module> modules) {
        this(modules, null);
    }

    /**
     * @param modules The model of the TypeScript sources
     * @param classElements Receives the element of every class and interface, before its bean definition is written
     */
    public TypeScriptBeanDefinitionProcessor(List<Module> modules, @Nullable Consumer<ClassElement> classElements) {
        this(new TypeScriptCompiler.Result(modules, Map.of()), classElements);
    }

    /**
     * @param compiled The model of the TypeScript sources and the JavaScript the compiler emitted for them, which is
     *     written to the class output for the runtime to load
     * @param classElements Receives the element of every class and interface, before its bean definition is written
     */
    public TypeScriptBeanDefinitionProcessor(TypeScriptCompiler.Result compiled, @Nullable Consumer<ClassElement> classElements) {
        this.modules = compiled.modules();
        this.library = compiled.library();
        this.javaScript = compiled.javaScript();
        this.sourceLines = compiled.sourceLines();
        this.classElements = classElements;
    }

    /**
     * Names the functional interfaces of Java that the sources may hand a function to, which the declarations of
     * the Java types were written with. The processor writes the list the run time is given.
     *
     * @param functions The interfaces by binary name, with the binary name of the type their method returns
     * @return This processor
     */
    public TypeScriptBeanDefinitionProcessor functionTypes(Map<String, JavaApiTypings.FunctionType> functions) {
        this.functionTypes = Map.copyOf(functions);
        return this;
    }

    /**
     * @param added What the compilation has beside what the class path of the build registers
     * @return This processor
     */
    public TypeScriptBeanDefinitionProcessor extensions(TypeScriptProcessingExtensions added) {
        this.extensions = added;
        return this;
    }

    /**
     * Names the class output of the build. The bean definitions, the modules and the other resources are then
     * written there as files, and not handed to the Java compiler: for every file it is handed, the compiler looks
     * the name up on the whole class path and through every file handed to it before, which is a fifth of a
     * compilation of several hundred sources. The Java types of the TypeScript ones are still handed to it, since
     * it compiles them.
     *
     * @param classOutput The directory the Java compiler writes its classes to
     * @return This processor
     */
    public TypeScriptBeanDefinitionProcessor output(Path classOutput) {
        this.output = classOutput;
        return this;
    }

    /**
     * Has the processor compile some of the sources of a compilation: it writes the Java types and the bean
     * definitions of the sources of the result it was given, and what is written from every source it writes from
     * all of them.
     *
     * @param of Every source of the compilation, and what was kept of those that are not compiled now
     * @return This processor
     */
    public TypeScriptBeanDefinitionProcessor increment(TypeScriptIncrement of) {
        this.increment = of;
        return this;
    }

    /**
     * @return What the compilation leaves for one that compiles some of the sources again, once it ran. Without
     *     {@link #increment} the sources have no paths to name them by, and it says nothing of them.
     */
    public TypeScriptIncrement.Outcome getOutcome() {
        return new TypeScriptIncrement.Outcome(Map.copyOf(facts), Map.copyOf(owners), Map.copyOf(aggregates), Set.copyOf(visitedOutputs), visitedAll, Map.copyOf(libraryStubs));
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Set.of("*");
    }

    @Override
    public Set<String> getSupportedOptions() {
        Set<String> options = new HashSet<>(super.getSupportedOptions());
        options.add(LOOP_STATE_MESSAGES);
        options.add(WRITE_NATIVE_IMAGE_METADATA);
        return options;
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (roundEnv.processingOver()) {
            classWriterOutputVisitor.finish();
            return false;
        }
        TypeScriptProcessingEnvironment current = environment;
        if (current == null) {
            current = new TypeScriptProcessingEnvironment(javaVisitorContext, modules, library, extensions);
            environment = current;
            current.visitorContext().writeTo(output);
            if (!current.conflicts().isEmpty()) {
                processed = true;
                current.conflicts().forEach(message -> javaVisitorContext.fail(message, null));
                return false;
            }
            List<String> missing = current.missingJavaTypes();
            if (!missing.isEmpty()) {
                // nothing can be written against types that are not there, and the Java compiler would only say so
                // once for every place that names one
                processed = true;
                javaVisitorContext.fail("The sources import from sources that were compiled before, but the Java types written for those are not on the class path: "
                    + String.join(", ", missing.subList(0, Math.min(missing.size(), 5))) + (missing.size() > 5 ? " and " + (missing.size() - 5) + " more" : "")
                    + ". Compile those sources first, and compile these against their classes", null);
                return false;
            }
            TypeScriptIncrement some = increment;
            if (some != null && some.modulesOnly()) {
                // the sources declare what they declared: their modules are written, and what the modules say
                processed = true;
                writeModules(current);
                if (!aggregatesUnchanged) {
                    writeNativeImageMetadata(current);
                }
                leaveFacts(some);
                return false;
            }
            checkJavaBases(current);
            checkOtherConstructors(current);
            writeStubs(current);
            writeModules(current);
            return false;
        }
        if (processed) {
            return false;
        }
        processed = true;
        writeNativeImageMetadata(current);
        List<String> invalidDecorators = current.metadataBuilder().invalidDecorators(current::position);
        if (!invalidDecorators.isEmpty()) {
            // the metadata of the declarations cannot be read
            invalidDecorators.forEach(message -> javaVisitorContext.fail(message, null));
            return false;
        }
        TypeScriptVisitorContext visitorContext = current.visitorContext();
        for (TypeScriptClassElement classElement : current.classElements()) {
            if (classElement.isData()) {
                checkData(classElement, current, visitorContext);
            }
        }
        // The visitors see every class before a bean definition is written, as they do for a Java source: what one
        // adds to an element is part of the definition, and the beans it registers are written with the others
        // What the sources import of Java is visited with them, and has a bean definition as it would have in Java
        List<ClassElement> imported = new ArrayList<>();
        current.hideAddedMembers(true);
        try {
            GuestTypeElementVisitors visitors = GuestTypeElementVisitors.load(getClass().getClassLoader(), visitorContext).with(extensions.visitors());
            // What a visitor writes from every class it sees is whole only where it sees the classes of every source.
            // Where some of the sources are compiled and a visitor aggregates, the visitors see the classes of the
            // others too, as the Java types on the class path and the model that was kept give them.
            List<TypeScriptClassElement> every = everyClassElement(current);
            boolean others = every.size() > current.classElements().size();
            boolean all = others && (visitors.hasAggregating() || increment != null && increment.everyClass());
            visitedAll = !others || all;
            visitorContext.noteWritten(visitedOutputs);
            // a visitor may change an annotation as it starts, so no class is read before that
            visitors.start(visitorContext);
            applyMixins(others ? every : current.classElements(), current, visitorContext);
            importedClasses(current.classElements(), current, visitorContext, imported);
            List<ClassElement> visited = new ArrayList<>(all ? every : current.classElements());
            visited.addAll(imported);
            if (all) {
                List<ClassElement> importedByOthers = new ArrayList<>();
                importedClasses(every, current, visitorContext, importedByOthers);
                Set<String> known = new HashSet<>();
                imported.forEach(element -> known.add(element.getName()));
                importedByOthers.stream().filter(element -> known.add(element.getName())).forEach(visited::add);
            }
            visitors.visitClasses(visited, visitorContext, element -> { });
            visitors.finishRound(visitorContext);
            visitors.finishCompilation(visitorContext);
            visitors.finish(visitorContext, visitor -> true);
        } catch (ProcessingException e) {
            // how a visitor says what is wrong with an element
            visitorContext.fail(String.valueOf(e.getMessage()), e.getElement());
            return false;
        } finally {
            current.hideAddedMembers(false);
            visitorContext.noteWritten(null);
        }
        // the beans the visitors registered are theirs: what is written for them is written while they are heard
        visitorContext.noteWritten(visitedOutputs);
        try {
            writeAssociatedBeans(visitorContext);
        } finally {
            visitorContext.noteWritten(null);
        }
        for (ClassElement importedClass : imported) {
            process(importedClass, visitorContext);
        }
        boolean stateMessages = !"false".equalsIgnoreCase(visitorContext.getOptions().get(LOOP_STATE_MESSAGES));
        for (TypeScriptClassElement classElement : current.classElements()) {
            if (classElements != null) {
                current.hideAddedMembers(true);
                classElements.accept(classElement);
                current.hideAddedMembers(false);
            }
            Type type = current.types().get(classElement.getName());
            boolean bean = (type == null || !TypeScriptTestFiles.isConfiguration(type, current)) && process(classElement, visitorContext);
            if (bean && type != null && TypeScriptTestFiles.isTestModule(current.modulePath(type.qualifiedName()))) {
                visitorContext.fail("The class [" + classElement.getName() + "] is a bean, but it is declared in a test file, which runs only when Vitest imports it. "
                    + "Declare it in a file of its own", classElement);
            }
            if (type == null || !type.isClass()) {
                continue;
            }
            TypeReference superclass = type.superclass();
            if (superclass != null && superclass.name().equals(TypeScriptProcessingEnvironment.JS_ERROR) && type.exportName() == null) {
                visitorContext.warn("The class [" + classElement.getName() + "] extends Error, but its module does not export it, so Java sees an error of the class as any "
                    + "other error of TypeScript. Declare it with export to have Java catch and handle it by its type", classElement);
            }
            if (bean && !classElement.isData() && type.exportName() == null) {
                visitorContext.fail("The class [" + classElement.getName() + "] is a bean, but its module does not export it, so it cannot be created. Declare it with export", classElement);
            }
            checkRepeated(classElement, type, current, visitorContext);
            for (Method method : type.methods()) {
                if (SourceVersion.isKeyword(method.name()) && !method.annotations().isEmpty()) {
                    visitorContext.fail("The method [" + method.name() + "] of the class [" + classElement.getName() + "] has annotations, and Java has no method of that name: "
                        + "it is a word of the language. Give it another name", classElement);
                }
            }
            if (bean && !classElement.isData()) {
                checkCalledAtCreation(classElement, type, visitorContext);
            }
            checkProtected(classElement, type, visitorContext);
            reportShapeOnly(classElement, type, current, visitorContext);
            reportUnbound(classElement, type, current, visitorContext);
            if (stateMessages) {
                reportLoopState(classElement, type, visitorContext);
            }
        }
        if (stateMessages) {
            for (Module module : modules) {
                if (TypeScriptTestFiles.isTestFile(module.fileName())) {
                    // A test file is loaded once, by the loop that runs its tests: a variable that a hook assigns
                    // for the tests to read, as the address of the server, is how a test file is written.
                    continue;
                }
                for (String variable : module.reassignedVariables()) {
                    Integer line = module.lines().get(Module.VARIABLE + variable);
                    visitorContext.warn(TypeScriptProcessingEnvironment.source(module) + (line == null ? "" : ":" + line) + ": The variable [" + variable
                        + "] is assigned by a function, and every event loop has its own copy of the module: "
                        + "what one loop assigns, the others do not see. Tag its documentation comment @LoopLocal if a value for each event loop is what is meant. " + ADVICE, null);
                }
            }
        }
        if (increment != null) {
            leaveFacts(increment);
        }
        return false;
    }

    // Every source of the compilation, those that are not compiled now included
    private List<Module> everyModule() {
        TypeScriptIncrement some = increment;
        return some == null ? modules : List.copyOf(some.sources().values());
    }

    // The classes and interfaces of every source that have a Java type, in the order a compilation of all the
    // sources has them
    private List<TypeScriptClassElement> everyClassElement(TypeScriptProcessingEnvironment current) {
        TypeScriptIncrement some = increment;
        if (some == null) {
            return List.copyOf(current.classElements());
        }
        List<TypeScriptClassElement> elements = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // first what is written for the sources compiled before, as a compilation of every source has it: an interface
        // of theirs that these sources are the first to name
        Set<String> own = new HashSet<>();
        some.sources().values().forEach(module -> module.types().forEach(type -> own.add(type.qualifiedName())));
        for (TypeScriptClassElement element : current.classElements()) {
            if (!own.contains(element.getName()) && seen.add(element.getName())) {
                elements.add(element);
            }
        }
        for (Module module : some.sources().values()) {
            for (Type declared : module.types()) {
                Type type = current.types().get(declared.qualifiedName());
                if (type != null && !type.isAnnotation() && current.hasJavaType(type) && seen.add(type.qualifiedName())) {
                    elements.add(current.classElement(type));
                }
            }
        }
        return elements;
    }

    // The path a module is imported by at run time, for the path of its source: /app/books.js for app/books.ts
    private static String modulePathOf(String source) {
        return "/" + (source.endsWith(".ts") ? source.substring(0, source.length() - 3) : source) + ".js";
    }

    // What this compilation leaves of each source it compiled
    private void leaveFacts(TypeScriptIncrement some) {
        TypeScriptProcessingEnvironment current = environment;
        // The Java types written for types of the sources compiled before: those written now, and of those written
        // earlier the ones whose type a signature of these sources still names. A compilation of every source writes
        // no other. Where the sources declare what they declared, all of them.
        some.library().forEach((javaType, written) -> {
            if (some.modulesOnly() || current != null && stillHasJavaType(current, written)) {
                libraryStubs.putIfAbsent(javaType, written);
            }
        });
        Set<Module> compiled = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        compiled.addAll(modules);
        some.sources().forEach((path, module) -> {
            if (!compiled.contains(module)) {
                return;
            }
            TypeScriptIncrement.Facts kept = some.kept().getOrDefault(path, TypeScriptIncrement.Facts.NONE);
            Set<String> viewed = new java.util.TreeSet<>();
            module.types().forEach(type -> viewed.addAll(viewedBy.getOrDefault(type.qualifiedName(), Set.of())));
            String modulePath = modulePathOf(path);
            facts.put(path, new TypeScriptIncrement.Facts(
                some.modulesOnly() ? kept.stubs() : Set.copyOf(stubsOf.getOrDefault(path, Set.of())),
                some.modulesOnly() ? kept.viewed() : viewed,
                Set.copyOf(emittedImportsOf.getOrDefault(modulePath, Set.of())),
                Set.copyOf(emittedMembersOf.getOrDefault(modulePath, Set.of()))));
        });
    }

    private static boolean stillHasJavaType(TypeScriptProcessingEnvironment current, String name) {
        Type type = current.types().get(name);
        return type != null && current.hasJavaType(type);
    }

    // The path of the source that declares each type, for the sources of a compilation that names them
    private Map<String, String> sourcePaths() {
        Map<String, String> paths = new HashMap<>();
        TypeScriptIncrement some = increment;
        if (some != null) {
            some.sources().forEach((path, module) -> module.types().forEach(type -> paths.put(type.qualifiedName(), path)));
        }
        return paths;
    }

    /**
     * @return The Java source of the type that stands for each TypeScript type, by its qualified name, once the first
     *     round of the compilation has run
     */
    public Map<String, String> getStubSources() {
        return Collections.unmodifiableMap(stubSources);
    }

    // A data class is created by Java too, which gives a property the value its parameter starts as where a constructor of an
    // overload signature leaves the parameter out: Java can only write that value where it is a literal
    private void checkOtherConstructors(TypeScriptProcessingEnvironment current) {
        for (TypeScriptClassElement element : current.classElements()) {
            Type type = element.getNativeType();
            Method constructor = type.constructor();
            if (!element.isData() || constructor == null || type.otherConstructors().isEmpty()) {
                continue;
            }
            int fewest = type.otherConstructors().get(0).parameters().size();
            for (Parameter parameter : constructor.parameters().subList(fewest, constructor.parameters().size())) {
                // the property says whether it may be null: the parameter of one with a default may always be left out
                boolean property = type.fields().stream().anyMatch(field -> field.parameter() && field.name().equals(parameter.name()) && !field.type().nullable());
                if (property && !type.memberDefaults().containsKey(parameter.name())) {
                    current.visitorContext().fail("The class [" + element.getName() + "] has a constructor without [" + parameter.name()
                        + "], which Java cannot write: the parameter starts as what an expression computes, and Java knows only a literal. Give it a literal "
                        + "default, or make it optional", element);
                }
            }
        }
    }

    // A class that extends a Java class: whether the Java type the build writes for it can extend that class
    private void checkJavaBases(TypeScriptProcessingEnvironment current) {
        for (TypeScriptClassElement element : current.classElements()) {
            ClassElement base = element.directJavaBase();
            String problem = base == null ? null : javaBaseProblem(element, base, current);
            if (problem != null) {
                current.refuseJavaBase(element.getName());
                current.visitorContext().fail("The class [" + element.getName() + "] cannot extend " + problem, element);
            }
        }
        // and a class that extends such a class: whether it hands on what the constructor of the Java class takes
        for (TypeScriptClassElement element : current.classElements()) {
            if (element.directJavaBase() == null && element.javaBase() != null) {
                JavaSuperConstructor.Resolution resolution = JavaSuperConstructor.of(element, current);
                if (resolution != null && resolution.problem() != null) {
                    current.visitorContext().fail("The class [" + element.getName() + "] cannot extend " + resolution.problem(), element);
                }
            }
        }
    }

    private static @Nullable String javaBaseProblem(TypeScriptClassElement element, ClassElement base, TypeScriptProcessingEnvironment current) {
        String name = "[" + base.getName() + "]";
        if (base.isInterface()) {
            return "the Java interface " + name + ": a class implements an interface, with implements";
        }
        if (base.isAssignable(Throwable.class)) {
            return "the Java exception " + name + ": an exception of TypeScript extends Error, and the build writes a Java exception for it";
        }
        if (base.isFinal() || base.isEnum() || base.isRecord()) {
            return "the Java class " + name + ", which is final";
        }
        if (base.isInner() && !base.isStatic()) {
            return "the Java class " + name + ", which is an inner class: only a class that needs no enclosing object can be extended";
        }
        JavaSuperConstructor.Resolution resolution = JavaSuperConstructor.of(element, current);
        return resolution == null ? null : resolution.problem();
    }

    // JavaScript cannot extend a Java class. Where a class names one, the module is made to extend what stands in for
    // it at run time: the build knows the name of the class, and wraps what the emitted class declaration extends.
    private String extendingJavaBases(String path, String source, List<TypeScriptClassElement> classes, TypeScriptProcessingEnvironment current) {
        String module = source;
        for (TypeScriptClassElement element : classes) {
            java.util.regex.Matcher declaration = java.util.regex.Pattern
                .compile("\\bclass\\s+" + java.util.regex.Pattern.quote(element.getSimpleName()) + "\\s+extends\\s+([^{]+?)\\s*\\{")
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

    // A Java method that throws hands JavaScript the Java exception. Where that is the exception of an error class
    // of TypeScript, the code that catches it expects an error of the class: what a catch block caught goes
    // through a function of the run time, which the build writes at the start of the block.
    // An annotation that TypeScript declares is a function at run time. Its module tells it the Java type the build
    // wrote for it, which is what the annotation is where a Java method takes a class. So is an interface declared
    // with javaInterface, and so is an abstract class that is an interface to Java, whose bean the framework
    // implements: no object of it exists in JavaScript by which the class would be known.
    private static String namingAnnotations(String source, List<Type> types, TypeScriptProcessingEnvironment current) {
        StringBuilder named = new StringBuilder();
        for (Type type : types) {
            boolean declaredInterface = type.kind() == TypeScriptModel.TypeKind.INTERFACE && type.methods().isEmpty() && type.fields().isEmpty()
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
    // object of the bean (BL21). A static method goes through what calls the static methods of the class, which the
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
            .collect(java.util.stream.Collectors.joining(", "));
    }

    private String convertingCaught(String path, String source) {
        String converted = JavaScriptCatchBlocks.convert(source, CAUGHT_FUNCTION);
        if (converted == null) {
            javaVisitorContext.warn("The JavaScript the compiler emitted for [" + path + "] could not be read to its end, so its catch blocks are left as they are: "
                + "where a Java method throws the exception of an error class of TypeScript, they catch the Java exception and not an error of the class", (io.micronaut.inject.ast.Element) null);
            return source;
        }
        return converted;
    }

    private void writeStubs(TypeScriptProcessingEnvironment current) {
        SourceGenerator generator = SourceGenerators.findByLanguage(VisitorContext.Language.JAVA)
            .orElseThrow(() -> new IllegalStateException("The Java source generator of Micronaut Sourcegen is not on the processor path"));
        TypeScriptStubGenerator stubs = new TypeScriptStubGenerator(current);
        List<ObjectDef> definitions = new ArrayList<>(stubs.generate());
        // and a test of JUnit for each test file written against Vitest, which declares no class of its own
        Set<String> typeNames = new HashSet<>();
        definitions.forEach(definition -> typeNames.add(definition.getName()));
        Map<String, Module> testOwners = new HashMap<>();
        definitions.addAll(TypeScriptTestFiles.generate(modules, typeNames, current, javaVisitorContext, testOwners));
        List<Module> every = everyModule();
        List<String> testModules = TypeScriptTestFiles.testModules(every);
        if (!testModules.isEmpty()) {
            // the run time starts for test files where the application has no bean written in TypeScript
            writeResource(TEST_FILES, String.join("\n", testModules) + "\n");
            aggregates.put("tests", "META-INF/" + TEST_FILES);
        }
        // the source each Java type is written for, and what the classes of each are given a view of
        viewedBy = stubs.viewedBy();
        Set<String> viewedTypes = new java.util.TreeSet<>(stubs.viewedTypes());
        TypeScriptIncrement some = increment;
        if (some != null) {
            Map<String, String> paths = sourcePaths();
            Map<Module, String> pathOf = new java.util.IdentityHashMap<>();
            some.sources().forEach((path, module) -> pathOf.put(module, path));
            stubs.owners().forEach((definition, type) -> {
                String path = paths.get(type);
                if (path == null) {
                    // a type of the sources compiled before that these are the first to name in a signature
                    libraryStubs.put(definition, type);
                } else {
                    owned(definition, path);
                }
            });
            testOwners.forEach((definition, module) -> owned(definition, pathOf.get(module)));
            Set<Module> compiled = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            compiled.addAll(modules);
            some.sources().forEach((path, module) -> {
                if (!compiled.contains(module)) {
                    viewedTypes.addAll(some.kept().getOrDefault(path, TypeScriptIncrement.Facts.NONE).viewed());
                }
            });
        }
        // and the list of the functional interfaces a function may be handed to, which stands for no type
        ObjectDef functions = functionTypes.isEmpty() && viewedTypes.isEmpty() || every.isEmpty() ? null
            : TypeScriptFunctionTypes.generate(functionTypes, viewedTypes);
        if (functions != null) {
            definitions.add(functions);
            aggregates.put("functions", functions.getName());
        }
        for (ObjectDef definition : definitions) {
            try {
                StringWriter source = new StringWriter();
                generator.write(definition, source);
                String text = TypeScriptAnnotationStubs.withImports(source.toString(), current.types().get(definition.getName()));
                if (definition != functions) {
                    stubSources.put(definition.getName(), text);
                }
                Optional<GeneratedFile> file = javaVisitorContext.visitGeneratedSourceFile(definition.getPackageName(), definition.getSimpleName());
                if (file.isPresent()) {
                    file.get().write(writer -> writer.write(text));
                }
            } catch (IOException e) {
                javaVisitorContext.fail("Failed to write the Java type of " + definition.getName() + ": " + e.getMessage(), null);
            }
        }
    }

    private void owned(String javaType, @Nullable String path) {
        if (path != null) {
            owners.put(javaType, path);
            stubsOf.computeIfAbsent(path, ignored -> new java.util.TreeSet<>()).add(javaType);
        }
    }

    // Writes what the runtime loads: the JavaScript of every module, and what the modules import from Java. The
    // module of a java: specifier is generated at run time from these names, so nothing is discovered there.
    private void writeModules(TypeScriptProcessingEnvironment current) {
        if (nothingEmitted()) {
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
            String written = everyLoopMethods(path, namingAnnotations(convertingCaught(path, extendingJavaBases(path, source, javaBasesOf.getOrDefault(path, List.of()), current)), types, current), types);
            Set<String> imports = emittedJavaImports(written);
            Set<String> members = TypeScriptNativeImage.memberNames(written);
            emittedImportsOf.put(path, imports);
            emittedMembersOf.put(path, members);
            emittedImports.addAll(imports);
            emittedMembers.addAll(members);
            writeResource(MODULES + path, written);
        });
        // beside each module, which line of the TypeScript every line of it was emitted for
        sourceLines.forEach((path, table) -> writeResource(MODULES + path + ".lines", table));
        // and what the modules that are not written now said when they were
        TypeScriptIncrement some = increment;
        if (some != null) {
            boolean same = some.modulesOnly();
            for (String path : some.sources().keySet()) {
                TypeScriptIncrement.Facts kept = some.kept().get(path);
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
        Set<String> imports = new LinkedHashSet<>();
        for (Module module : everyModule()) {
            for (JavaImport imported : module.javaImports()) {
                importedJavaTypes.add(imported.packageName() + "." + imported.name());
                if (!emittedImports.contains(imported.packageName() + " " + imported.name()) && !emittedImports.contains(imported.packageName() + " *")) {
                    // a name the source uses as a type only, which the compiler left out of the JavaScript: its
                    // module need not look the class up when it loads (BL14)
                    continue;
                }
                ClassElement type = javaVisitorContext.getClassElement(imported.packageName() + "." + imported.name()).orElse(null);
                String kind = type == null ? null : importKind(type);
                if (kind != null) {
                    imports.add(kind + " " + imported.packageName() + " " + imported.name());
                    if (kind.equals("type")) {
                        constructedJavaTypes.add(imported.packageName() + "." + imported.name());
                    }
                }
                if (type != null && kind != null && !kind.equals("type")) {
                    // The types an annotation declares, as Mapper.Mapping. An annotation is a function at run time,
                    // which has them only if it is given them; a Java class has its nested types by itself.
                    for (ClassElement declared : type.getEnclosedElements(ElementQuery.of(ClassElement.class))) {
                        if (declared.isPublic()) {
                            imports.add(importKind(declared) + " " + imported.packageName() + " " + imported.name() + "." + declared.getSimpleName().substring(declared.getSimpleName().lastIndexOf('$') + 1));
                        }
                    }
                }
            }
        }
        writeResource(JAVA_IMPORTS, String.join("\n", imports) + "\n");
        aggregates.put("imports", "META-INF/" + JAVA_IMPORTS);
    }

    // Whether the compilation has no module: none is written now, and none was written before
    private boolean nothingEmitted() {
        TypeScriptIncrement some = increment;
        return javaScript.isEmpty() && (some == null || some.sources().size() <= modules.size());
    }

    // Writes what a native image is told of the Java that the JavaScript reaches. It is written in the second round,
    // when the Java types of the TypeScript ones are there to be read. A build that names its group and module has
    // the file under those names, apart from a file the project keeps there itself.
    private void writeNativeImageMetadata(TypeScriptProcessingEnvironment current) {
        if (nothingEmitted() || "false".equalsIgnoreCase(javaVisitorContext.getOptions().get(WRITE_NATIVE_IMAGE_METADATA))) {
            return;
        }
        // the Java types that stand for the TypeScript ones, and not what else is written for them
        List<String> written = new ArrayList<>(current.types().keySet().stream().filter(stubSources::containsKey).toList());
        TypeScriptIncrement some = increment;
        if (some != null) {
            // and those that were written for the sources that are not compiled now
            some.sources().forEach((path, module) -> {
                Set<String> stubs = some.kept().getOrDefault(path, TypeScriptIncrement.Facts.NONE).stubs();
                module.types().stream().map(Type::qualifiedName).filter(name -> stubs.contains(name) && !stubSources.containsKey(name)).forEach(written::add);
            });
            // and of those written for types of the sources compiled before, the Java type of each type itself
            some.library().forEach((javaType, type) -> {
                if (javaType.equals(type) && !stubSources.containsKey(javaType) && stillHasJavaType(current, type)) {
                    written.add(javaType);
                }
            });
        }
        String metadata = TypeScriptNativeImage.metadata(javaVisitorContext.getElements(), javaVisitorContext.getTypes(), written,
            importedJavaTypes, constructedJavaTypes, emittedMembers, functionTypes.keySet());
        Map<String, String> options = javaVisitorContext.getOptions();
        String group = options.get(VisitorContext.MICRONAUT_PROCESSING_GROUP);
        String module = options.get(VisitorContext.MICRONAUT_PROCESSING_MODULE);
        String path = NATIVE_IMAGE + (group == null ? TypeScriptNativeImage.DEFAULT_GROUP : group) + "/"
            + (module == null ? TypeScriptNativeImage.nameOf(metadata) : module + "-typescript") + NATIVE_IMAGE_METADATA;
        writeResource(path, metadata);
        aggregates.put("native", "META-INF/" + path);
    }

    /**
     * The names a module of emitted JavaScript imports from Java, each as its package and name, as in
     * {@code jakarta.inject Singleton}. A package the module refers to otherwise than by a list of names, as a
     * namespace import or a re-export, is given as its package and {@code *}: every name imported from it is kept.
     */
    static Set<String> emittedJavaImports(String javaScript) {
        Set<String> names = new HashSet<>();
        Set<Integer> named = new HashSet<>();
        // what a comment or a string has is no import
        EmittedJavaScript code = EmittedJavaScript.read(javaScript);
        java.util.regex.Matcher imports = EMITTED_JAVA_IMPORT.matcher(javaScript);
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
        java.util.regex.Matcher specifiers = JAVA_SPECIFIER.matcher(javaScript);
        while (specifiers.find()) {
            if (code.isCode(specifiers.start()) && !named.contains(specifiers.start(1))) {
                names.add(specifiers.group(1) + " *");
            }
        }
        return names;
    }

    // What a name imported from Java is at run time: an annotation that is applied as it is or called, one that is
    // always called because its value is a class, or a Java type
    private static String importKind(ClassElement type) {
        if (!type.isAssignable(java.lang.annotation.Annotation.class)) {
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

    private void writeResource(String path, String content) {
        try {
            TypeScriptProcessingEnvironment current = environment;
            Optional<GeneratedFile> file = (current == null ? javaVisitorContext : current.visitorContext()).visitMetaInfFile(path, io.micronaut.inject.ast.Element.EMPTY_ELEMENT_ARRAY);
            if (file.isPresent()) {
                file.get().write(writer -> writer.write(content));
            }
        } catch (IOException e) {
            javaVisitorContext.fail("Failed to write " + path + ": " + e.getMessage(), null);
        }
    }

    // A class named in an implements clause gives only its shape: the Java type of this class is not one of it, so
    // Micronaut does not find the bean by that class, nor replace it. TypeScript accepts the clause, and Java has
    // no form for it.
    private static void reportShapeOnly(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        for (TypeReference reference : type.interfaces()) {
            Type declared = current.types().get(reference.name());
            if (declared != null && declared.isClass() && !current.isData(declared)) {
                visitorContext.warn("[" + classElement.getName() + "] implements the class [" + declared.qualifiedName() + "], which gives it the shape of that class and nothing more: "
                    + "to Micronaut it is not a [" + declared.name() + "]. Write extends to make it one", classElement);
            }
        }
    }

    // An annotation that is written twice on one declaration has to be repeatable, as Java requires. TypeScript
    // accepts any decorator any number of times, and only the first would be read.
    private static void checkRepeated(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        checkRepeated(classElement, "the class", type.annotations(), current, visitorContext);
        // the constructors are declarations of their own, which decorate their parameters
        List<Method> constructors = new ArrayList<>(type.otherConstructors());
        if (type.constructor() != null) {
            constructors.add(0, type.constructor());
        }
        for (Method constructor : constructors) {
            checkRepeated(classElement, "the constructor", constructor.annotations(), current, visitorContext);
            for (Parameter parameter : constructor.parameters()) {
                checkRepeated(classElement, "the parameter [" + parameter.name() + "] of the constructor", parameter.annotations(), current, visitorContext);
            }
        }
        for (Method method : type.methods()) {
            checkRepeated(classElement, "the method [" + method.name() + "]", method.annotations(), current, visitorContext);
            for (Parameter parameter : method.parameters()) {
                checkRepeated(classElement, "the parameter [" + parameter.name() + "] of [" + method.name() + "]", parameter.annotations(), current, visitorContext);
            }
        }
        for (Field field : type.fields()) {
            checkRepeated(classElement, "the field [" + field.name() + "]", field.annotations(), current, visitorContext);
        }
    }

    private static void checkRepeated(TypeScriptClassElement classElement, String where, List<TypeScriptModel.Annotation> annotations, TypeScriptProcessingEnvironment current,
                                      TypeScriptVisitorContext visitorContext) {
        Set<String> seen = new HashSet<>();
        for (TypeScriptModel.Annotation annotation : annotations) {
            if (seen.add(annotation.name())) {
                continue;
            }
            Type declared = current.types().get(annotation.name());
            boolean repeatable = declared != null ? declared.annotations().stream().anyMatch(carried -> carried.name().equals(REPEATABLE))
                : isRepeatable(current.java().getElements().getTypeElement(annotation.name()));
            if (!repeatable) {
                visitorContext.fail("The annotation [" + annotation.name() + "] is written more than once on " + where + " of [" + classElement.getName()
                    + "], and is not repeatable: only one of them could be read", classElement);
            }
        }
    }

    // Whether a Java annotation type may be written more than once. One the compilation does not know is left to
    // whoever reads it.
    private static boolean isRepeatable(javax.lang.model.element.@Nullable TypeElement annotationType) {
        return annotationType == null || annotationType.getAnnotation(java.lang.annotation.Repeatable.class) != null;
    }

    // A readonly field of a class the configuration is bound to has no setter, so nothing is bound to it, and it
    // is not validated: it is what the class wrote and stays that. A property of the constructor is bound.
    private static void reportUnbound(TypeScriptClassElement classElement, Type type, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        if (!current.isConfiguration(type)) {
            return;
        }
        for (Field field : type.fields()) {
            if (field.readonly() && !field.parameter() && field.isPublic() && !field.isStatic()) {
                visitorContext.warn("The field [" + field.name() + "] of [" + classElement.getName() + "] is readonly, so the configuration is not bound to it. "
                    + "Declare it as a parameter of the constructor, which is given the configuration, or leave out readonly", classElement);
            }
            if (!field.isPublic() && field.annotations().stream().anyMatch(annotation -> annotation.name().equals(CONFIGURATION_BUILDER))) {
                visitorContext.fail("The field [" + field.name() + "] of [" + classElement.getName() + "] is a builder the configuration is bound to, but it is private or protected, "
                    + "so Java cannot reach it. Declare it public", classElement);
            }
        }
    }

    // A field that a method assigns is state, and each event loop has its own: said once for every such field of a
    // class that lives as long as the application, and for every such static field
    private static void reportLoopState(TypeScriptClassElement classElement, Type type, TypeScriptVisitorContext visitorContext) {
        boolean singleton = classElement.hasStereotype(SINGLETON) || classElement.stringValue(DEFAULT_SCOPE).filter(SINGLETON::equals).isPresent();
        // a bean that has one object, which a class asks for or has by extending a Java class, keeps one value
        boolean oneObject = classElement.javaBase() != null || type.annotations().stream().anyMatch(annotation -> annotation.name().equals(ONE_OBJECT));
        for (Field field : type.fields()) {
            if (!field.reassigned() || !field.isStatic() && (!singleton || oneObject) || field.annotations().stream().anyMatch(annotation -> annotation.name().equals(LOOP_LOCAL))) {
                continue;
            }
            visitorContext.warn("The " + (field.isStatic() ? "static field [" : "field [") + field.name() + "] of [" + classElement.getName() + "] is assigned after "
                + (field.isStatic() ? "the class is loaded, and every event loop loads the class for itself: " : "the bean is created, and every event loop has its own object of the bean: ")
                + "what one loop assigns, the others do not see. Mark the field @LoopLocal if a value for each event loop is what is meant"
                + (field.isStatic() ? ". " : ", or the class @OneObject if the bean is to have one object, which other loops wait for. ") + ADVICE, classElement);
        }
    }

    // Checks that an object of a data class can be created from the Java type that stands for it: by a class the
    // module exports, whose constructor takes nothing but properties
    private static void checkData(TypeScriptClassElement classElement, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        Type type = classElement.getNativeType();
        if (!type.isClass()) {
            // A shape cannot carry a decorator. It is introspected because it is data, and written and read as JSON
            // where the application has Micronaut Serialization, which asks every type to say so.
            classElement.annotate(visitorContext.getClassElement(SERDEABLE).isPresent() ? SERDEABLE : INTROSPECTED);
        } else if (type.exportName() == null) {
            visitorContext.fail("The objects of [" + classElement.getName() + "] are data, which is copied into a new object of the class as it is handed to TypeScript, "
                + "but its module does not export the class. Declare it with export", classElement);
            return;
        }
        TypeReference extended = type.superclass();
        if (type.isClass() && extended != null && !current.types().containsKey(extended.name()) && !current.isException(type)) {
            visitorContext.fail("The objects of [" + classElement.getName() + "] are data, which is copied as it passes between Java and TypeScript, so the class cannot extend the Java class ["
                + extended.name() + "]: an object of that class has no copy", classElement);
            return;
        }
        Set<String> properties = new LinkedHashSet<>();
        for (PropertyElement property : classElement.getBeanProperties()) {
            properties.add(property.getName());
            if (holdsObject(property.getGenericType(), 0)) {
                visitorContext.fail("The objects of [" + classElement.getName() + "] are data, which is copied as it passes between Java and TypeScript, but the property ["
                    + property.getName() + "] holds an object of a class that is not data, which cannot be copied. Mark that class @Introspected, or keep the object out of the data", classElement);
            }
        }
        TypeScriptStubGenerator.lostFields(current, classElement).forEach((field, why) -> visitorContext.warn("The objects of [" + classElement.getName()
            + "] are data, which is copied as it passes between Java and TypeScript, but the field [" + field + "] is not copied: " + why
            + ". An object that comes back from Java has the field as the class starts it. Declare the field readonly if the class sets it once, "
            + "or keep what changes in a property or in a field of a type that can be copied", classElement));
        // what a parameter declares private is kept by the copy too, where it is of a type a copy can hold
        properties.addAll(TypeScriptStubGenerator.keptFields(current, classElement));
        Method constructor = TypeScriptModel.constructor(type, current.types());
        // the constructor of an error is given what it passes on to Error, which no property keeps
        if (constructor != null && !current.isException(type)) {
            for (Parameter parameter : constructor.parameters()) {
                if (!properties.contains(parameter.name())) {
                    visitorContext.fail("The objects of [" + classElement.getName() + "] are data, which is copied into a new object of the class as it is handed to TypeScript, "
                        + "but the parameter [" + parameter.name() + "] of its constructor is not a property of the class, so there is nothing to give it. "
                        + "Declare the parameter as a property, or name it after the property it sets", classElement);
                }
            }
        }
    }

    // Whether a type is, or holds, an object of a TypeScript class that stays on its event loop: a data class of
    // TypeScript holds one through its type arguments as a Java type does
    private static boolean holdsObject(ClassElement type, int depth) {
        if (type instanceof TypeScriptClassElement declared && (declared.getNativeType().isClass() && !declared.isData())) {
            return true;
        }
        if (depth < 8 && !type.isPrimitive() && !(type instanceof io.micronaut.inject.ast.GenericPlaceholderElement)) {
            for (ClassElement argument : type.getTypeArguments().values()) {
                if (holdsObject(argument, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    // A class marked @Mixin gives another class its annotations, before any visitor sees either
    private static void applyMixins(Collection<? extends ClassElement> classes, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext) {
        for (ClassElement mixin : classes) {
            AnnotationValue<Mixin> annotation = isMarked(current, mixin, Mixin.class) ? mixin.getAnnotation(Mixin.class) : null;
            if (annotation == null) {
                continue;
            }
            String target = annotation.stringValue("target").orElse(annotation.stringValue().orElse(null));
            if (target == null || target.equals(Object.class.getName())) {
                continue;
            }
            ClassElement mixinTarget = visitorContext.getClassElement(target).orElse(null);
            if (mixinTarget == null) {
                visitorContext.warn("Cannot access class: " + target, mixin);
            } else {
                VisitorUtils.applyMixin(annotation, mixin, mixinTarget, visitorContext);
            }
        }
    }

    // Whether a class has a decorator. The annotations of a class are not asked for before the visitors have seen them: a
    // visitor may add to an annotation, which the classes that have it are read with
    private static boolean isMarked(TypeScriptProcessingEnvironment current, ClassElement element, Class<? extends Annotation> annotation) {
        Type type = current.types().get(element.getName());
        return type != null && type.annotations().stream().anyMatch(decorator -> decorator.name().equals(annotation.getName())
            || decorator.name().startsWith(annotation.getName() + '$'));
    }

    // The classes the sources name in @ClassImport, each once and none that the sources declare
    private void importedClasses(Collection<? extends ClassElement> classes, TypeScriptProcessingEnvironment current, TypeScriptVisitorContext visitorContext, List<ClassElement> imported) {
        Set<String> names = new HashSet<>(current.types().keySet());
        Map<String, String> paths = sourcePaths();
        for (ClassElement importer : classes) {
            if (!isMarked(current, importer, ClassImport.class)) {
                continue;
            }
            for (ClassElement importedClass : VisitorUtils.collectImportedElements(importer, visitorContext)) {
                if (names.add(importedClass.getName())) {
                    imported.add(importedClass);
                    String path = paths.get(importer.getName());
                    if (path != null) {
                        owners.putIfAbsent(importedClass.getName(), path);
                    }
                }
            }
        }
    }

    // The beans a visitor registered beside the classes it visited
    private void writeAssociatedBeans(TypeScriptVisitorContext visitorContext) {
        List<AbstractBeanDefinitionBuilder> builders = javaVisitorContext.getBeanElementBuilders();
        if (builders.isEmpty()) {
            return;
        }
        try {
            for (OutputObjectDef output : AbstractBeanDefinitionBuilder.build(builders, new DefaultElementBeanDefinitionBuilderFactory(visitorContext))) {
                if (written.add(output.objectDef().getName())) {
                    write(output, visitorContext);
                }
            }
        } catch (IOException e) {
            visitorContext.fail("Failed to write the beans a visitor registered: " + e.getMessage(), null);
        }
    }

    // Micronaut calls an injected method, and one that runs after injection, before the bean has event loops: every loop
    // makes the call later, so there is nothing to return
    private static void checkCalledAtCreation(TypeScriptClassElement classElement, Type type, TypeScriptVisitorContext visitorContext) {
        for (Method method : type.methods()) {
            boolean afterInjection = TypeScriptProcessingEnvironment.isAfterInjection(method);
            boolean injected = method.annotations().stream().anyMatch(annotation -> annotation.name().equals(AnnotationUtil.INJECT));
            String returned = method.returnType().name();
            if (method.isStatic() || method.isAbstract() || !injected && !afterInjection || returned.equals("void")
                || !injected && isPromiseOfNothing(method.returnType())) {
                continue;
            }
            classElement.getEnclosedElement(ElementQuery.ALL_METHODS.onlyDeclared().named(method.name())).ifPresent(declared ->
                visitorContext.fail("The method [" + method.name() + "] of the class [" + classElement.getName() + "] is called by Micronaut as it creates the bean, when no event loop has "
                    + "an object of the class that could return something. Declare it to return void" + (injected ? "" : " or Promise<void>"), declared));
        }
    }

    // A method that is protected is no method of the Java type, unless it overrides one of a Java class: what its
    // decorators ask of Micronaut, advice around it, a route or a listener, would not happen, where Java has the
    // method and Micronaut proxies it. A class says so with public.
    private static void checkProtected(TypeScriptClassElement classElement, Type type, TypeScriptVisitorContext visitorContext) {
        for (Method method : type.methods()) {
            if (!method.isProtected() || method.isStatic() || method.annotations().isEmpty()
                || classElement.getEnclosedElement(ElementQuery.ALL_METHODS.onlyDeclared().named(method.name())).isPresent()) {
                continue;
            }
            for (TypeScriptModel.Annotation annotation : method.annotations()) {
                if (asksMicronaut(annotation.name(), visitorContext)) {
                    visitorContext.fail("The method [" + method.name() + "] of the class [" + classElement.getName() + "] is protected, and Java has no method for it, "
                        + "so what @" + annotation.name() + " asks of Micronaut would not happen. Declare the method public", classElement);
                    break;
                }
            }
        }
    }

    // Whether an annotation asks Micronaut to call a method or to put advice around it: an executable method, a
    // route, a listener, an interceptor binding
    private static boolean asksMicronaut(String annotationName, TypeScriptVisitorContext visitorContext) {
        return visitorContext.getClassElement(annotationName).map(annotationType -> ADVISING.stream().anyMatch(annotationType::hasStereotype)).orElse(false);
    }

    // A promise that is fulfilled with nothing, which a method that runs after injection may return: Micronaut waits
    // for it, and there is nothing it would be given
    private static boolean isPromiseOfNothing(TypeReference type) {
        if (!type.name().equals(TypeScriptStubGenerator.COMPLETION_STAGE) && !type.name().equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE)) {
            return false;
        }
        String fulfilled = type.arguments().isEmpty() ? "void" : type.arguments().get(0).name();
        return fulfilled.equals("void") || fulfilled.equals(Void.class.getName());
    }

    /** Writes the bean definitions of a class, and says whether it had any. */
    private boolean process(ClassElement classElement, VisitorContext visitorContext) {
        if (classElement.hasAnnotation(Generated.class) || classElement.hasAnnotation(Vetoed.class)) {
            return false;
        }
        boolean bean = false;
        try {
            DefaultElementBeanDefinitionBuilderFactory builderFactory = new DefaultElementBeanDefinitionBuilderFactory(visitorContext);
            for (OutputObjectDef output : BeanDefinitionCreatorFactory.produce(classElement, builderFactory, visitorContext)) {
                bean = true;
                if (written.add(output.objectDef().getName())) {
                    write(output, visitorContext);
                }
            }
        } catch (ProcessingException e) {
            String message = e.getMessage();
            if (message != null && classElement.getPackageName().isEmpty() && message.contains("default package")) {
                // what a Java developer knows and a TypeScript developer does not: the directory is the package
                message += ": the class " + classElement.getSimpleName() + " is in a file directly under the source directory. Move the file into a directory below it, "
                    + "which is the package of its classes";
            }
            visitorContext.fail(message == null ? "Unknown error processing " + classElement.getName() : message,
                e.getElement() != null ? e.getElement() : classElement);
        }
        return bean;
    }

    private void write(OutputObjectDef output, VisitorContext visitorContext) {
        ObjectDef objectDef = output.objectDef();
        io.micronaut.inject.ast.Element[] originatingElements = output.originatingElements().getOriginatingElements();
        Class<?> serviceClass = output.serviceClass();
        if (serviceClass != null && originatingElements.length == 0) {
            visitorContext.visitServiceDescriptor(serviceClass, objectDef.getName());
        } else if (serviceClass != null) {
            visitorContext.visitServiceDescriptor(serviceClass, objectDef.getName(), originatingElements[0]);
        }
        try (OutputStream outputStream = visitorContext.visitClass(objectDef.getName(), originatingElements)) {
            outputStream.write(ByteCodeWriterUtils.writeByteCode(objectDef, visitorContext));
        } catch (IOException e) {
            visitorContext.fail("Failed to write the bean definition " + objectDef.getName() + ": " + e.getMessage(),
                originatingElements.length == 0 ? null : originatingElements[0]);
        }
    }
}
