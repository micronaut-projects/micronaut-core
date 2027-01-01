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
import io.micronaut.annotation.processing.PostponeToNextRoundException;
import io.micronaut.context.annotation.ClassImport;
import io.micronaut.context.annotation.Mixin;
import io.micronaut.context.visitor.VisitorUtils;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.processing.BeanDefinitionCreatorFactory;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.processing.definition.DefaultElementBeanDefinitionBuilderFactory;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.AbstractBeanDefinitionBuilder;
import io.micronaut.inject.writer.ByteCodeWriterUtils;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.polyglot.processing.GuestTypeElementVisitors;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.typings.JavaApiTypings;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.RoundEnvironment;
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
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Writes the bean definitions of the TypeScript classes of an application, in a Java compilation. In the first round
 * it builds Micronaut's elements from the model of the sources and writes the Java type that stands for each
 * TypeScript type. The compiler compiles those, and in the second round the bean definition of each class is written
 * from its element, as the Java processor does for the elements of a Java source.
 *
 * @since 5.4.0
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

    private static final String THE_CLASS = "The class [";

    private final List<Module> modules;
    private final List<Module> library;
    private final @Nullable Consumer<ClassElement> classElements;
    private final TypeScriptModuleEmitter moduleEmitter;
    private final Set<String> written = new HashSet<>();
    private final Map<String, String> stubSources = new LinkedHashMap<>();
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
    private final Set<String> visitedTypes = new HashSet<>();
    private boolean visitedAll;
    // the Java types written for each source, by its path, and what each TypeScript type is given a view of
    private final Map<String, Set<String>> stubsOf = new HashMap<>();
    private Map<String, Set<String>> viewedBy = Map.of();
    // the Java types the output has for types of the sources compiled before, each with the type it was written for
    private final Map<String, String> libraryStubs = new TreeMap<>();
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
        this.classElements = classElements;
        this.moduleEmitter = new TypeScriptModuleEmitter(compiled.modules(), compiled.javaScript(), compiled.sourceLines());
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
        return new TypeScriptIncrement.Outcome(Map.copyOf(facts), Map.copyOf(owners), Map.copyOf(aggregates), Set.copyOf(visitedOutputs), Set.copyOf(visitedTypes), visitedAll, Map.copyOf(libraryStubs));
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
        try {
            processSources();
        } catch (PostponeToNextRoundException e) {
            // no later round has the type: what the sources refer to is compiled already
            processed = true;
            javaVisitorContext.fail(e.getMessage() + ". Add the library that has it to the dependencies the sources are compiled with", null);
        }
        return false;
    }

    private void processSources() {
        TypeScriptProcessingEnvironment current = environment;
        if (current == null) {
            current = new TypeScriptProcessingEnvironment(javaVisitorContext, modules, library, extensions);
            environment = current;
            if (increment != null) {
                current.keeps(increment.sources().values());
            }
            current.visitorContext().writeTo(output);
            if (!current.conflicts().isEmpty()) {
                processed = true;
                current.conflicts().forEach(message -> javaVisitorContext.fail(message, null));
                return;
            }
            List<String> missing = current.missingJavaTypes();
            if (!missing.isEmpty()) {
                // nothing can be written against types that are not there, and the Java compiler would only say so
                // once for every place that names one
                processed = true;
                javaVisitorContext.fail("The sources import from sources that were compiled before, but the Java types written for those are not on the class path: "
                    + String.join(", ", missing.subList(0, Math.min(missing.size(), 5))) + (missing.size() > 5 ? " and " + (missing.size() - 5) + " more" : "")
                    + ". Compile those sources first, and compile these against their classes", null);
                return;
            }
            TypeScriptIncrement some = increment;
            if (some != null && some.modulesOnly()) {
                // the sources declare what they declared: their modules are written, and what the modules say
                processed = true;
                moduleEmitter.writeModules(current, some, everyModule(), aggregates);
                if (!moduleEmitter.aggregatesUnchanged()) {
                    moduleEmitter.writeNativeImageMetadata(current, some, stubSources, functionTypes.keySet(), aggregates);
                }
                leaveFacts(some);
                return;
            }
            // each says what is wrong with the names it checks, whatever the other finds
            boolean validTypes = TypeScriptModelValidator.checkTypeNames(current);
            boolean validProperties = TypeScriptModelValidator.checkPropertyNames(current);
            if (!validTypes || !validProperties) {
                // the Java types would not compile, which the Java compiler could only say of what nobody wrote
                processed = true;
                return;
            }
            TypeScriptModelValidator.checkJavaBases(current);
            TypeScriptModelValidator.checkOtherConstructors(current);
            writeStubs(current);
            moduleEmitter.writeModules(current, increment, everyModule(), aggregates);
            return;
        }
        if (processed) {
            return;
        }
        processed = true;
        moduleEmitter.writeNativeImageMetadata(current, increment, stubSources, functionTypes.keySet(), aggregates);
        List<String> invalidDecorators = current.metadataBuilder().invalidDecorators(current::position);
        if (!invalidDecorators.isEmpty()) {
            // the metadata of the declarations cannot be read
            invalidDecorators.forEach(message -> javaVisitorContext.fail(message, null));
            return;
        }
        TypeScriptVisitorContext visitorContext = current.visitorContext();
        for (TypeScriptClassElement classElement : current.classElements()) {
            if (classElement.isData()) {
                TypeScriptModelValidator.checkData(classElement, current, visitorContext);
            }
        }
        // The visitors see every class before a bean definition is written, as they do for a Java source: what one
        // adds to an element is part of the definition, and the beans it registers are written with the others
        // What the sources import of Java is visited with them, and has a bean definition as it would have in Java
        List<ClassElement> imported = new ArrayList<>();
        current.hideAddedMembers(true);
        try {
            GuestTypeElementVisitors visitors = GuestTypeElementVisitors.load(getClass().getClassLoader(), visitorContext)
                .with(List.of(new TypeScriptListSerializerVisitor())).with(extensions.visitors());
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
            return;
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
                visitorContext.fail(THE_CLASS + classElement.getName() + "] is a bean, but it is declared in a test file, which runs only when Vitest imports it. "
                    + "Declare it in a file of its own", classElement);
            }
            if (type == null || !type.isClass()) {
                continue;
            }
            TypeReference superclass = type.superclass();
            if (superclass != null && superclass.name().equals(TypeScriptProcessingEnvironment.JS_ERROR) && type.exportName() == null) {
                visitorContext.warn(THE_CLASS + classElement.getName() + "] extends Error, but its module does not export it, so Java sees an error of the class as any "
                    + "other error of TypeScript. Declare it with export to have Java catch and handle it by its type", classElement);
            }
            if (bean && !classElement.isData() && type.exportName() == null) {
                visitorContext.fail(THE_CLASS + classElement.getName() + "] is a bean, but its module does not export it, so it cannot be created. Declare it with export", classElement);
            }
            TypeScriptModelValidator.checkRepeated(classElement, type, current, visitorContext);
            TypeScriptModelValidator.checkKeywordMethods(classElement, type, visitorContext);
            if (bean && !classElement.isData()) {
                TypeScriptModelValidator.checkCalledAtCreation(classElement, type, visitorContext);
                TypeScriptModelValidator.checkInjected(classElement, type, current, visitorContext);
            }
            TypeScriptModelValidator.checkProtected(classElement, type, current, visitorContext);
            TypeScriptModelValidator.reportShapeOnly(classElement, type, current, visitorContext);
            TypeScriptModelValidator.reportUnbound(classElement, type, current, visitorContext);
            if (stateMessages) {
                TypeScriptModelValidator.reportLoopState(classElement, type, visitorContext);
            }
        }
        if (stateMessages) {
            TypeScriptModelValidator.reportModuleLoopState(modules, visitorContext);
        }
        if (increment != null) {
            leaveFacts(increment);
        }
    }

    /**
     * @return The Java source of the type that stands for each TypeScript type, by its qualified name, once the first
     *     round of the compilation has run
     */
    public Map<String, String> getStubSources() {
        return Collections.unmodifiableMap(stubSources);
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
        return TypeScriptModuleEmitter.emittedJavaImports(javaScript);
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

    // What this compilation leaves of each source it compiled
    private void leaveFacts(TypeScriptIncrement some) {
        TypeScriptProcessingEnvironment current = environment;
        // The Java types written for types of the sources compiled before: those written now, and of those written
        // earlier the ones whose type a signature of these sources still names. A compilation of every source writes
        // no other. Where the sources declare what they declared, all of them.
        some.library().forEach((javaType, written) -> {
            if (some.modulesOnly() || current != null && TypeScriptModuleEmitter.stillHasJavaType(current, written)) {
                libraryStubs.putIfAbsent(javaType, written);
            }
        });
        if (current != null) {
            Map<String, String> paths = sourcePaths();
            current.visitorContext().generatedFor().forEach((javaType, classes) -> {
                Set<String> from = new HashSet<>();
                classes.forEach(name -> from.add(paths.getOrDefault(name, owners.getOrDefault(name, ""))));
                String path = from.size() == 1 ? from.iterator().next() : "";
                String library = classes.size() == 1 ? libraryStubs.get(classes.iterator().next()) : null;
                if (!path.isEmpty()) {
                    owners.put(javaType, path);
                } else if (library != null) {
                    // what is written for a type of the sources compiled before stays as long as the Java type of it
                    libraryStubs.put(javaType, library);
                } else {
                    visitedTypes.add(javaType);
                }
            });
        }
        Set<Module> compiled = Collections.newSetFromMap(new IdentityHashMap<>());
        compiled.addAll(modules);
        some.sources().forEach((path, module) -> {
            if (!compiled.contains(module)) {
                return;
            }
            TypeScriptIncrement.Facts kept = some.kept().getOrDefault(path, TypeScriptIncrement.Facts.NONE);
            Set<String> viewed = new TreeSet<>();
            module.types().forEach(type -> viewed.addAll(viewedBy.getOrDefault(type.qualifiedName(), Set.of())));
            String modulePath = TypeScriptModuleEmitter.modulePathOf(path);
            facts.put(path, new TypeScriptIncrement.Facts(
                some.modulesOnly() ? kept.stubs() : Set.copyOf(stubsOf.getOrDefault(path, Set.of())),
                some.modulesOnly() ? kept.viewed() : viewed,
                Set.copyOf(moduleEmitter.emittedImportsOf(modulePath)),
                Set.copyOf(moduleEmitter.emittedMembersOf(modulePath))));
        });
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

    private void writeStubs(TypeScriptProcessingEnvironment current) {
        SourceGenerator generator = JavaTypeNames.generator()
            .orElseThrow(() -> new IllegalStateException("The Java source generator of Micronaut Sourcegen is not on the processor path"));
        TypeScriptStubGenerator stubs = new TypeScriptStubGenerator(current);
        List<ObjectDef> definitions = new ArrayList<>(stubs.generate());
        // and a test of JUnit for each test file written against Vitest, which declares no class of its own
        Set<String> typeNames = new HashSet<>();
        definitions.forEach(definition -> typeNames.add(definition.getName()));
        Map<String, Module> testOwners = new HashMap<>();
        definitions.addAll(TypeScriptTestFiles.generate(modules, typeNames, current, javaVisitorContext, testOwners));
        List<Module> every = everyModule();
        moduleEmitter.writeTestFiles(current, TypeScriptTestFiles.testModules(every), aggregates);
        // the source each Java type is written for, and what the classes of each are given a view of
        viewedBy = stubs.viewedBy();
        Set<String> viewedTypes = new TreeSet<>(stubs.viewedTypes());
        TypeScriptIncrement some = increment;
        if (some != null) {
            Map<String, String> paths = sourcePaths();
            Map<Module, String> pathOf = new IdentityHashMap<>();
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
            Set<Module> compiled = Collections.newSetFromMap(new IdentityHashMap<>());
            compiled.addAll(modules);
            some.sources().forEach((path, module) -> {
                if (!compiled.contains(module)) {
                    viewedTypes.addAll(some.kept().getOrDefault(path, TypeScriptIncrement.Facts.NONE).viewed());
                }
            });
        }
        // and the list of the functional interfaces a function may be handed to, which stands for no type
        ObjectDef functions = functionTypes.isEmpty() && viewedTypes.isEmpty() || every.isEmpty() ? null
            : TypeScriptFunctionTypes.generate(processingEnv.getElementUtils(), processingEnv.getTypeUtils(), functionTypes, viewedTypes);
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
            } catch (IOException | IllegalArgumentException e) {
                // the second is how what writes the source says that it cannot write what it was given
                String position = current.position(stubs.owners().getOrDefault(definition.getName(), definition.getName()), null);
                javaVisitorContext.fail((position == null ? "" : position + ": ") + "Failed to write the Java type of " + definition.getName() + ": " + e.getMessage(), null);
            }
        }
    }

    private void owned(String javaType, @Nullable String path) {
        if (path != null) {
            owners.put(javaType, path);
            stubsOf.computeIfAbsent(path, ignored -> new TreeSet<>()).add(javaType);
        }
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
                    writeOutput(output, visitorContext);
                }
            }
        } catch (IOException e) {
            visitorContext.fail("Failed to write the beans a visitor registered: " + e.getMessage(), null);
        }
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
                    writeOutput(output, visitorContext);
                }
            }
        } catch (ProcessingException e) {
            visitorContext.fail(failure(e, classElement), e.getElement() != null ? e.getElement() : classElement);
        }
        return bean;
    }

    // what a class failed with, told the way a TypeScript developer understands it
    private static String failure(ProcessingException e, ClassElement classElement) {
        String message = e.getMessage();
        if (message == null) {
            return "Unknown error processing " + classElement.getName();
        }
        if (classElement.getPackageName().isEmpty() && message.contains("default package")) {
            // what a Java developer knows and a TypeScript developer does not: the directory is the package
            return message + ": the class " + classElement.getSimpleName() + " is in a file directly under the source directory. Move the file into a directory below it, "
                + "which is the package of its classes";
        }
        return message;
    }

    private void writeOutput(OutputObjectDef output, VisitorContext visitorContext) {
        ObjectDef objectDef = output.objectDef();
        Element[] originatingElements = output.originatingElements().getOriginatingElements();
        Class<?> serviceClass = output.serviceClass();
        if (serviceClass != null && originatingElements.length == 0) {
            visitorContext.visitServiceDescriptor(serviceClass.getName(), objectDef.getName());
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
