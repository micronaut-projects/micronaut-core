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
package io.micronaut.typescript.typings;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.classfile.TypeAnnotation;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Writes TypeScript declarations for the public Java API on a class path, read from the class files.
 *
 * <p>Every Java package becomes one ambient module named {@code java:} and the package, so that
 * {@code import { HttpResponse } from "java:io.micronaut.http"} type-checks and completes in an editor. The
 * declarations describe what GraalJS hands to JavaScript for a host object, which is why a Java enum is a class with
 * constants and a record has accessor methods. The types of the JDK that an application meets at the boundary, such
 * as lists, maps and futures, are declared by a small hand-written module, {@value #HELPER_MODULE}.</p>
 *
 * <p>A parameter that is a functional interface also takes a function, as GraalJS does. Where GraalJS would give the
 * function to another overload, the declaration does not offer it: for a function, GraalJS prefers an overload that
 * takes a map, then one that takes {@code java.util.function.Function}, and refuses to choose between any other two
 * functional interfaces. An overload that is only reachable with a function GraalJS would misdirect is left out, so
 * that the compiler refuses the call that would fail when it runs.</p>
 *
 * <p>An annotation is declared in two forms, as it is for Python: called with its members,
 * {@code @Controller("/books")}, and, where no member is required, applied as it is, {@code @Singleton}.</p>
 */
@Experimental
public final class JavaApiTypings {

    /**
     * The module that declares the numeric aliases and the JDK types the generated declarations refer to.
     */
    public static final String HELPER_MODULE = "micronaut";

    /** The name of the type, declared beside a Java interface, that holds only the methods a class has to write. */
    public static final String REQUIRED = "Required";

    /**
     * The name of that type beside a Java interface that has a nested type of its own named {@code Required}.
     */
    public static final String REQUIRED_RENAMED = REQUIRED + "$";

    private static final String DEPRECATED = "Ljava/lang/Deprecated;";
    private static final String INTERNAL = "Lio/micronaut/core/annotation/Internal;";
    private static final String TARGET = "Ljava/lang/annotation/Target;";
    // import { A, type B, C as D } from "java:java.util", of a package of the JDK
    private static final Pattern JDK_IMPORT = Pattern.compile("import\\s+(?:type\\s+)?\\{([^}]*)}\\s*from\\s*[\"']java:(javax?\\.[\\w.]+)[\"']");
    // a string that names a Java package as a module, wherever a source imports or exports it
    private static final Pattern JAVA_MODULE = Pattern.compile("(?:from|import)\\s*\\(?\\s*[\"']java:([\\w.]+)[\"']");
    // where the chain of superclasses of the JDK is not followed further
    private static final Set<String> JDK_ROOTS = Set.of("java/lang/Object", "java/lang/Enum", "java/lang/Record");
    // the prefix of a helper type imported where a Java type of its name is declared
    private static final String HELPER_ALIAS = "micronaut_";
    private static final Set<String> JDK_CLOSEABLE = Set.of("java/io/Closeable", "java/lang/AutoCloseable");
    // types of the JDK the API names that are not declared for it: an annotation the sources declare is no Annotation
    // to the compiler, so a bound of Annotation stays any
    private static final Set<String> JDK_UNDECLARED = Set.of("java.lang.annotation.Annotation");
    private static final String OR_NULL = " | null";
    private static final String BLOCKING = "Lio/micronaut/core/annotation/Blocking;";
    private static final String SINGLE_RESULT = "Lio/micronaut/core/async/annotation/SingleResult;";
    private static final String PUBLISHER_OF = "JavaPublisher<";
    private static final String CLASS_OF = "JavaClass<";
    // the exceptions of Java that an error of JavaScript is handed over as
    private static final Set<String> THROWN = Set.of("Throwable", "Exception", "RuntimeException");
    private static final String SINGLE_PUBLISHER_OF = "JavaSinglePublisher<";
    private static final String ANY = "any";
    private static final String STREAMS = "import(\"java:java.util.stream\")";
    private static final String OBJECT = "java.lang.Object";
    private static final Set<String> OBJECT_METHODS = Set.of("equals(Ljava/lang/Object;)", "hashCode()", "toString()");
    // The annotations that are written on the members of an annotation
    private static final Set<String> MEMBER_ANNOTATIONS = Set.of(
        "io/micronaut/context/annotation/NonBinding", "io/micronaut/context/annotation/AliasFor",
        "io/micronaut/context/annotation/Aliases", "jakarta/enterprise/util/Nonbinding",
        "jakarta/validation/OverridesAttribute", "jakarta/validation/OverridesAttribute$List",
        "io/micronaut/context/annotation/AnnotationExpressionContext"
    );

    private static final Set<String> RESERVED = Set.of(
        "arguments", "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete",
        "do", "else", "enum", "eval", "export", "extends", "false", "finally", "for", "function", "if", "implements",
        "import", "in", "instanceof", "interface", "let", "new", "null", "package", "private", "protected", "public",
        "return", "static", "super", "switch", "this", "throw", "true", "try", "typeof", "var", "void", "while",
        "with", "yield"
    );

    /** The JDK types that have a declaration in the helper module, with the number of type arguments each takes. */
    private static final Map<String, HelperType> HELPER_TYPES = Map.ofEntries(
        Map.entry("java.lang.Class", new HelperType("JavaClass", 1)),
        Map.entry("java.lang.Iterable", new HelperType("JavaIterable", 1)),
        Map.entry("java.util.Collection", new HelperType("JavaCollection", 1)),
        Map.entry("java.util.List", new HelperType("JavaList", 1)),
        Map.entry("java.util.Set", new HelperType("JavaSet", 1)),
        Map.entry("java.util.Map", new HelperType("JavaMap", 2)),
        Map.entry("java.util.Optional", new HelperType("JavaOptional", 1)),
        Map.entry("java.util.concurrent.CompletionStage", new HelperType("JavaFuture", 1)),
        Map.entry("java.util.concurrent.CompletableFuture", new HelperType("JavaFuture", 1)),
        Map.entry("org.reactivestreams.Publisher", new HelperType("JavaPublisher", 1)),
        // Reactor: the members of the two are kept from JavaScript, which awaits a Mono and iterates a Flux
        Map.entry("reactor.core.publisher.Mono", new HelperType("JavaSinglePublisher", 1)),
        Map.entry("reactor.core.publisher.Flux", new HelperType("JavaPublisher", 1))
    );

    /** The collections of the JDK whose helper type a class that implements one extends. */
    private static final Set<String> COLLECTIONS = Set.of("java.lang.Iterable", "java.util.Collection", "java.util.List", "java.util.Set", "java.util.Map");
    // what a method returns that what implements it may return as the collection of TypeScript (BL127)
    private static final Set<String> COLLECTION_RETURNS = Set.of("java.util.List", "java.util.Collection", "java.util.Set", "java.util.Map");

    private static final String FUNCTIONAL_INTERFACE = "Ljava/lang/FunctionalInterface;";
    private static final String FUNCTION = "java.util.function.Function";
    private static final Set<String> MAPS = Set.of(
        "java.util.Map", "java.util.HashMap", "java.util.LinkedHashMap", "java.util.SortedMap", "java.util.NavigableMap",
        "java.util.TreeMap", "java.util.concurrent.ConcurrentMap", "java.util.concurrent.ConcurrentHashMap"
    );

    /**
     * The functional interfaces of the JDK as functions: the type arguments that are the parameters, then what the
     * function returns, a type argument or a type.
     */
    private static final Map<String, String> JDK_FUNCTIONS = Map.ofEntries(
        Map.entry(FUNCTION, "0>1"),
        Map.entry("java.util.function.BiFunction", "0,1>2"),
        Map.entry("java.util.function.UnaryOperator", "0>0"),
        Map.entry("java.util.function.BinaryOperator", "0,0>0"),
        Map.entry("java.util.function.Supplier", ">0"),
        Map.entry("java.util.concurrent.Callable", ">0"),
        Map.entry("java.util.function.Consumer", "0>void"),
        Map.entry("java.util.function.BiConsumer", "0,1>void"),
        Map.entry("java.util.function.Predicate", "0>boolean"),
        Map.entry("java.util.function.BiPredicate", "0,1>boolean"),
        Map.entry("java.lang.Runnable", ">void"),
        Map.entry("java.util.Comparator", "0,0>int")
    );

    private static final Map<String, String> SIMPLE_TYPES = Map.ofEntries(
        Map.entry("java.lang.String", "string"),
        Map.entry("java.lang.CharSequence", "string"),
        Map.entry("java.lang.Character", "string"),
        Map.entry("java.lang.Boolean", "boolean"),
        Map.entry("java.lang.Byte", "int"),
        Map.entry("java.lang.Short", "int"),
        Map.entry("java.lang.Integer", "int"),
        Map.entry("java.lang.Long", "long"),
        Map.entry("java.lang.Float", "number"),
        Map.entry("java.lang.Double", "number"),
        Map.entry("java.lang.Number", "number"),
        Map.entry("java.lang.Void", "void"),
        Map.entry("java.lang.Object", ANY)
    );

    private final Predicate<String> packages;
    private final Map<String, ClassModel> classes = new TreeMap<>();
    private final Map<String, Map<String, String>> documentation;
    private final Map<String, Boolean> functional = new HashMap<>();
    // whether an interface has the type a TypeScript class implements in place of it, Interface.Required
    private final Map<String, Boolean> required = new HashMap<>();
    // the functional interfaces a function is offered for, with the type their method returns
    private final Map<String, FunctionType> functions = new TreeMap<>();
    private final Set<String> leftOut = new TreeSet<>();
    private final Set<String> narrowed = new TreeSet<>();
    // the class files of the JDK read for what they declare, not to be declared themselves
    private final Map<String, Optional<ClassModel>> jdkModels = new HashMap<>();
    private @Nullable Set<String> helperSupertypes;
    // The public types of packages that are not selected, by name, with the jar or the class file each is read from
    private final TreeMap<String, Path> elsewhere = new TreeMap<>();
    // The names of all classes that were read, declared or not, and whether a class of another name is of the JDK
    private final Set<String> present = new HashSet<>();
    private final Map<String, Boolean> ofTheJdk = new HashMap<>();
    private int members;

    private JavaApiTypings(Predicate<String> packages, Map<String, Map<String, String>> documentation) {
        this.packages = packages;
        this.documentation = documentation;
    }

    /**
     * Reads the Java packages that sources import, in any form: {@code import { LoggerFactory } from "java:org.slf4j"},
     * {@code import type}, {@code import * as}, {@code export ... from} and {@code import("java:...")}. A build declares
     * them whether or not it names them (BL28).
     *
     * @param sources The text of the TypeScript sources
     * @return The names of the packages
     */
    public static Set<String> importedPackages(Collection<String> sources) {
        Set<String> packages = new TreeSet<>();
        for (String source : sources) {
            Matcher imported = JAVA_MODULE.matcher(source);
            while (imported.find()) {
                packages.add(imported.group(1));
            }
        }
        return packages;
    }

    /**
     * Reads the class files of the types of the JDK that sources import. The JDK is no class path that can be
     * listed, and it is too large to declare whole, so a build declares of it what its sources name:
     * {@code import { MessageDigest } from "java:java.security"}.
     *
     * @param sources The text of the TypeScript sources
     * @param always The names of types to read whatever the sources import
     * @return The class files that were found, by the name of the type. A name that is no type of the JDK is left
     *     out, and the compiler then reports the import.
     * @throws IOException If a class file cannot be read
     */
    public static Map<String, byte[]> jdkTypes(Collection<String> sources, Collection<String> always) throws IOException {
        Set<String> names = new LinkedHashSet<>(always);
        for (String source : sources) {
            Matcher imports = JDK_IMPORT.matcher(source);
            while (imports.find()) {
                for (String imported : imports.group(1).split(",")) {
                    // import { type Path, Files as F }
                    String name = imported.strip().replaceFirst("^type\\s+", "").replaceFirst("\\s+as\\s+.*$", "");
                    if (!name.isEmpty()) {
                        names.add(imports.group(2) + "." + name);
                    }
                }
            }
        }
        Map<String, byte[]> classFiles = new LinkedHashMap<>();
        Deque<String> pending = new ArrayDeque<>(names);
        while (!pending.isEmpty()) {
            String name = pending.poll();
            if (classFiles.containsKey(name)) {
                continue;
            }
            try (InputStream stream = ClassLoader.getSystemResourceAsStream(name.replace('.', '/') + ".class")) {
                if (stream != null) {
                    byte[] bytes = stream.readAllBytes();
                    classFiles.put(name, bytes);
                    // and the public types it declares inside itself, which are named through it: WebSocket.Listener
                    String internalName = name.replace('.', '/');
                    ClassFile.of().parse(bytes).findAttribute(Attributes.innerClasses()).ifPresent(inner -> inner.classes().forEach(nested -> {
                        boolean member = nested.outerClass().map(outer -> outer.asInternalName().equals(internalName)).orElse(false);
                        if (member && nested.has(AccessFlag.PUBLIC)) {
                            pending.add(nested.innerClass().asInternalName().replace('/', '.'));
                        }
                    }));
                }
            }
        }
        return classFiles;
    }

    /**
     * Generates the declarations of the public types in the selected packages.
     *
     * @param classpath Directories of class files and jars
     * @param packages Selects the Java packages to declare
     * @param documentation The documentation of members by type name, see {@link JavadocReader}; empty for none
     * @return The declaration files
     * @throws IOException If a class path entry cannot be read
     */
    public static Result generate(List<Path> classpath, Predicate<String> packages, Map<String, Map<String, String>> documentation) throws IOException {
        return generate(classpath, List.of(), packages, documentation);
    }

    /**
     * Generates the declarations of the public types in the selected packages, and of single classes that are not
     * on a class path that can be listed, such as those of the JDK.
     *
     * @param classpath Directories of class files and jars
     * @param classFiles The class files of further types to declare, if their package is selected
     * @param packages Selects the Java packages to declare
     * @param documentation The documentation of members by type name, see {@link JavadocReader}; empty for none
     * @return The declaration files
     * @throws IOException If a class path entry cannot be read
     */
    public static Result generate(List<Path> classpath, List<byte[]> classFiles, Predicate<String> packages,
                                  Map<String, Map<String, String>> documentation) throws IOException {
        JavaApiTypings typings = new JavaApiTypings(packages, documentation);
        for (Path entry : classpath) {
            typings.read(entry);
        }
        classFiles.forEach(typings::accept);
        typings.declareLibraryReferences();
        typings.leaveOutUnloadable();
        typings.declareJdkReferences();
        typings.declareJdkSuperclasses();
        return typings.write();
    }

    // A type of the JDK that a member of the declared API names, Stream where BeanProvider.stream() returns one, is
    // declared too, so that what TypeScript calls on it is checked and not any (BL27). Only the types the API of the
    // class path names directly: what those name in turn stays any, since the JDK is too large to follow.
    private void declareJdkReferences() throws IOException {
        Set<String> referenced = referencedTypes(name -> name.startsWith("java.") && !name.contains("$"));
        for (String name : referenced) {
            if (classes.containsKey(name) || SIMPLE_TYPES.containsKey(name) || HELPER_TYPES.containsKey(name) || JDK_FUNCTIONS.containsKey(name)
                || JDK_ROOTS.contains(name.replace('.', '/')) || JDK_UNDECLARED.contains(name)) {
                continue;
            }
            try (InputStream stream = ClassLoader.getSystemResourceAsStream(name.replace('.', '/') + ".class")) {
                if (stream != null) {
                    accept(stream.readAllBytes());
                }
            }
        }
    }

    // A type of a package that is not selected, which a member of the declared API names, is declared with the types
    // nested in it, so that HttpRequest.getBody() of a Netty request is checked where no source imports Netty (BL28).
    // As with the JDK only the types the selected packages name: what those name in turn stays any.
    private void declareLibraryReferences() throws IOException {
        Map<Path, Set<String>> byEntry = new HashMap<>();
        for (String name : referencedTypes(name -> !name.startsWith("java."))) {
            String outer = name.indexOf('$') < 0 ? name : name.substring(0, name.indexOf('$'));
            if (classes.containsKey(outer) || HELPER_TYPES.containsKey(outer) || SIMPLE_TYPES.containsKey(outer)) {
                continue;
            }
            if (elsewhere.containsKey(outer)) {
                byEntry.computeIfAbsent(elsewhere.get(outer), ignored -> new TreeSet<>()).add(outer);
                // a nested type is a class file of its own, which a directory keeps apart
                elsewhere.subMap(outer + "$", outer + "$\uffff")
                    .forEach((nested, entry) -> byEntry.computeIfAbsent(entry, ignored -> new TreeSet<>()).add(nested));
            }
        }
        for (Map.Entry<Path, Set<String>> entry : byEntry.entrySet()) {
            if (Files.isDirectory(entry.getKey()) || !entry.getKey().toString().endsWith(".jar")) {
                // a class file of a directory, stored by itself
                for (String name : entry.getValue()) {
                    accept(Files.readAllBytes(elsewhere.get(name)), null, true);
                }
                continue;
            }
            try (JarFile jar = new JarFile(entry.getKey().toFile())) {
                for (String name : entry.getValue()) {
                    JarEntry classFile = jar.getJarEntry(name.replace('.', '/') + ".class");
                    if (classFile != null) {
                        try (InputStream stream = jar.getInputStream(classFile)) {
                            accept(stream.readAllBytes(), null, true);
                        }
                    }
                }
            }
        }
    }

    // A class that extends or implements a class that is not on the class path, as one of a library that supports
    // another where that is there, cannot be loaded, so TypeScript is not offered it (BL27). Nor is one that extends
    // such a class in turn.
    private void leaveOutUnloadable() {
        Map<String, Boolean> loadable = new HashMap<>();
        List<String> absent = classes.values().stream().filter(model -> !isLoadable(model, loadable))
            .map(model -> model.thisClass().asInternalName().replace('/', '.')).toList();
        absent.forEach(classes::remove);
    }

    private boolean isLoadable(ClassModel model, Map<String, Boolean> loadable) {
        String name = model.thisClass().asInternalName().replace('/', '.');
        Boolean known = loadable.get(name);
        if (known == null) {
            // a class is taken for loadable while the classes it extends are looked at
            loadable.put(name, true);
            known = Stream.concat(model.superclass().stream(), model.interfaces().stream()).allMatch(type -> {
                String supertype = type.asInternalName().replace('/', '.');
                ClassModel declared = classes.get(supertype);
                return declared != null ? isLoadable(declared, loadable) : present.contains(supertype) || isOfTheJdk(supertype);
            });
            loadable.put(name, known);
        }
        return known;
    }

    private boolean isOfTheJdk(String name) {
        return ofTheJdk.computeIfAbsent(name, type -> ClassLoader.getPlatformClassLoader().getResource(type.replace('.', '/') + ".class") != null);
    }

    // The classes the public and protected members of the declared types name, and those they extend, that the given
    // predicate accepts
    private Set<String> referencedTypes(Predicate<String> accepted) {
        Set<String> referenced = new TreeSet<>();
        for (ClassModel model : List.copyOf(classes.values())) {
            if (model.thisClass().asInternalName().startsWith("java/")) {
                continue;
            }
            model.findAttribute(Attributes.signature()).ifPresent(signature -> {
                ClassSignature classSignature = signature.asClassSignature();
                collectTypes(classSignature.superclassSignature(), referenced, accepted);
                classSignature.superinterfaceSignatures().forEach(type -> collectTypes(type, referenced, accepted));
            });
            if (model.findAttribute(Attributes.signature()).isEmpty()) {
                model.superclass().ifPresent(superclass -> collectTypes(Signature.of(superclass.asSymbol()), referenced, accepted));
                model.interfaces().forEach(type -> collectTypes(Signature.of(type.asSymbol()), referenced, accepted));
            }
            for (MethodModel method : model.methods()) {
                if (visible(method.flags().has(AccessFlag.PUBLIC), method.flags().has(AccessFlag.PROTECTED), method.flags().has(AccessFlag.SYNTHETIC))) {
                    MethodSignature signature = method.findAttribute(Attributes.signature())
                        .map(attribute -> attribute.asMethodSignature())
                        .orElseGet(() -> MethodSignature.of(method.methodTypeSymbol()));
                    collectTypes(signature.result(), referenced, accepted);
                    signature.arguments().forEach(argument -> collectTypes(argument, referenced, accepted));
                }
            }
            for (FieldModel field : model.fields()) {
                if (visible(field.flags().has(AccessFlag.PUBLIC), field.flags().has(AccessFlag.PROTECTED), field.flags().has(AccessFlag.SYNTHETIC))) {
                    collectTypes(field.findAttribute(Attributes.signature()).map(attribute -> attribute.asTypeSignature())
                        .orElseGet(() -> Signature.of(field.fieldTypeSymbol())), referenced, accepted);
                }
            }
        }
        return referenced;
    }

    // A class of the JDK as it is on the class path of the build, without declaring it
    private @Nullable ClassModel jdkModel(String name) {
        return jdkModels.computeIfAbsent(name, ignored -> {
            try (InputStream stream = ClassLoader.getSystemResourceAsStream(name.replace('.', '/') + ".class")) {
                return stream == null ? Optional.empty() : Optional.of(ClassFile.of().parse(stream.readAllBytes()));
            } catch (IOException e) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    // The supertypes of the JDK types that are a helper type or a value to TypeScript: Class is a GenericDeclaration,
    // String a Comparable. The helper types and the values do not extend their declarations, so a bound that names
    // one of them would refuse the type that stands for the Java type, as TypeVariable<Class<T>> would (BL133).
    private Set<String> helperSupertypes() {
        if (helperSupertypes == null) {
            Set<String> found = new TreeSet<>();
            Deque<String> pending = new ArrayDeque<>(HELPER_TYPES.keySet());
            SIMPLE_TYPES.forEach((name, value) -> {
                if (!value.equals(ANY) && !value.equals("void")) {
                    pending.add(name);
                }
            });
            while (!pending.isEmpty()) {
                ClassModel model = jdkModel(pending.poll());
                if (model == null) {
                    continue;
                }
                model.superclass().map(superclass -> superclass.asInternalName().replace('/', '.')).filter(found::add).ifPresent(pending::add);
                for (ClassEntry entry : model.interfaces()) {
                    String name = entry.asInternalName().replace('/', '.');
                    if (found.add(name)) {
                        pending.add(name);
                    }
                }
            }
            helperSupertypes = found;
        }
        return helperSupertypes;
    }

    private static boolean visible(boolean isPublic, boolean isProtected, boolean synthetic) {
        return (isPublic || isProtected) && !synthetic;
    }

    private static void collectTypes(Signature type, Set<String> names, Predicate<String> accepted) {
        switch (type) {
            case Signature.ArrayTypeSig array -> collectTypes(array.componentSignature(), names, accepted);
            case Signature.ClassTypeSig classType -> {
                String name = binaryName(classType);
                if (accepted.test(name)) {
                    names.add(name);
                }
                classType.outerType().ifPresent(outer -> collectTypes(outer, names, accepted));
                for (Signature.TypeArg argument : classType.typeArgs()) {
                    if (argument instanceof Signature.TypeArg.Bounded bounded) {
                        collectTypes(bounded.boundType(), names, accepted);
                    }
                }
            }
            default -> {
                // a primitive type or a type variable names no class
            }
        }
    }

    // A class that extends a class of the JDK has the members of that class, getMessage of an exception among
    // them, only where the class is declared. So the classes of the JDK that a declared class extends are declared
    // too, up to Object. An enum and a record are declared without what they extend, as before.
    private void declareJdkSuperclasses() throws IOException {
        Deque<ClassModel> pending = new ArrayDeque<>(classes.values());
        while (!pending.isEmpty()) {
            ClassModel model = pending.poll();
            List<String> extended = new ArrayList<>();
            model.superclass().map(ClassEntry::asInternalName).filter(superclass -> superclass.startsWith("java/") && !JDK_ROOTS.contains(superclass))
                .ifPresent(extended::add);
            // and what can be closed says so, an upload among them
            model.interfaces().stream().map(ClassEntry::asInternalName).filter(JDK_CLOSEABLE::contains).forEach(extended::add);
            for (String supertype : extended) {
                if (classes.containsKey(supertype.replace('/', '.'))) {
                    continue;
                }
                try (InputStream stream = ClassLoader.getSystemResourceAsStream(supertype + ".class")) {
                    if (stream != null) {
                        accept(stream.readAllBytes());
                        ClassModel added = classes.get(supertype.replace('/', '.'));
                        if (added != null) {
                            pending.add(added);
                        }
                    }
                }
            }
        }
    }

    private void read(Path entry) throws IOException {
        if (Files.isDirectory(entry)) {
            try (Stream<Path> files = Files.walk(entry)) {
                for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                    if (!elsewhere(entry.relativize(file).toString().replace(java.io.File.separatorChar, '/'), file)) {
                        accept(Files.readAllBytes(file), file, false);
                    }
                }
            }
        } else if (entry.toString().endsWith(".jar") && Files.isRegularFile(entry)) {
            try (JarFile jar = new JarFile(entry.toFile())) {
                for (JarEntry jarEntry : (Iterable<JarEntry>) jar.stream()::iterator) {
                    if (jarEntry.getName().endsWith(".class") && !jarEntry.getName().startsWith("META-INF/") && !elsewhere(jarEntry.getName(), entry)) {
                        try (InputStream stream = jar.getInputStream(jarEntry)) {
                            accept(stream.readAllBytes(), entry, false);
                        }
                    }
                }
            }
        }
    }

    // Remembers a class of a package that is not selected where it was read from, by the path of its class file, which
    // is that of its package: it is parsed if a member of the declared API names it, and not before
    private boolean elsewhere(String path, Path location) {
        String name = path.substring(0, path.length() - ".class".length()).replace('/', '.');
        String packageName = packageOf(name);
        if (packages.test(packageName)) {
            return false;
        }
        present.add(name);
        String simpleName = name.substring(name.lastIndexOf('.') + 1);
        if (!simpleName.equals("package-info") && !simpleName.equals("module-info") && !(packageName + ".").contains(".internal.")
            && !(packageName + ".").contains(".impl.")) {
            elsewhere.putIfAbsent(name, location);
        }
        return true;
    }

    private void accept(byte[] bytes) {
        accept(bytes, null, false);
    }

    // A class of a package that is not selected is remembered where it was read from, unless it is named anyway
    private void accept(byte[] bytes, @Nullable Path location, boolean named) {
        ClassModel model = ClassFile.of().parse(bytes);
        String name = model.thisClass().asInternalName().replace('/', '.');
        present.add(name);
        String simpleName = name.substring(name.lastIndexOf('.') + 1);
        if (!model.flags().has(AccessFlag.PUBLIC) || model.flags().has(AccessFlag.SYNTHETIC)
            || simpleName.equals("package-info") || simpleName.equals("module-info")) {
            return;
        }
        String packageName = packageOf(name);
        if ((packageName + ".").contains(".internal.") || (packageName + ".").contains(".impl.")) {
            return;
        }
        if (!named && !packages.test(packageName)) {
            if (location != null) {
                elsewhere.putIfAbsent(name, location);
            }
            return;
        }
        for (String segment : simpleName.split("\\$")) {
            // an anonymous or local class
            if (segment.isEmpty() || Character.isDigit(segment.charAt(0))) {
                return;
            }
        }
        if (hasAnnotation(model, INTERNAL)) {
            return;
        }
        classes.putIfAbsent(name, model);
    }

    private Result write() {
        // A nested type is only declared inside its enclosing type
        classes.keySet().removeIf(name -> {
            for (int nested = name.lastIndexOf('$'); nested > 0; nested = name.lastIndexOf('$', nested - 1)) {
                if (!classes.containsKey(name.substring(0, nested))) {
                    return true;
                }
            }
            return false;
        });
        Map<String, List<String>> byPackage = new TreeMap<>();
        for (String name : classes.keySet()) {
            if (name.indexOf('$') < 0) {
                byPackage.computeIfAbsent(packageOf(name), ignored -> new ArrayList<>()).add(name);
            }
        }
        Map<String, String> files = new TreeMap<>();
        for (Map.Entry<String, List<String>> entry : byPackage.entrySet()) {
            ModuleWriter module = new ModuleWriter(entry.getKey());
            for (String name : entry.getValue()) {
                module.writeType(name, 1);
            }
            files.put("java/" + entry.getKey() + ".d.ts", module.finish());
        }
        return new Result(files, byPackage.size(), classes.size(), members, List.copyOf(leftOut), List.copyOf(narrowed), Map.copyOf(functions));
    }

    private static String packageOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(0, dot);
    }

    private static boolean hasAnnotation(ClassModel model, String descriptor) {
        return Stream.concat(
            model.findAttribute(Attributes.runtimeVisibleAnnotations()).stream().flatMap(a -> a.annotations().stream()),
            model.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream().flatMap(a -> a.annotations().stream())
        ).anyMatch(annotation -> annotation.className().stringValue().equals(descriptor));
    }

    private static boolean isAnnotation(ClassModel model) {
        return model.flags().has(AccessFlag.ANNOTATION);
    }

    private static List<Signature.TypeParam> typeParametersOf(ClassModel model) {
        return classSignature(model).map(ClassSignature::typeParameters).orElse(List.of());
    }

    private static Optional<ClassSignature> classSignature(ClassModel model) {
        return model.findAttribute(Attributes.signature()).map(attribute -> attribute.asClassSignature());
    }

    private static String binaryName(Signature.ClassTypeSig type) {
        return type.outerType()
            .map(outer -> binaryName(outer) + "$" + type.className())
            .orElseGet(() -> type.className().replace('/', '.'));
    }

    /** Whether GraalJS turns a JavaScript function into this interface: it has a single abstract method. */
    private boolean isFunctional(String name) {
        Boolean known = functional.get(name);
        if (known == null) {
            ClassModel model = classes.get(name);
            known = model != null && model.flags().has(AccessFlag.INTERFACE) && !isAnnotation(model)
                && (hasAnnotation(model, FUNCTIONAL_INTERFACE) || FunctionalInterfaces.abstractCount(model, classes) == 1);
            functional.put(name, known);
        }
        return known;
    }

    // Whether generated Java code can name a type: it and the types it is nested in are public
    private boolean isPublic(String name) {
        for (String current = name; ; current = current.substring(0, current.lastIndexOf('$'))) {
            ClassModel model = classes.get(current);
            if (model == null || !model.flags().has(AccessFlag.PUBLIC)) {
                return false;
            }
            if (current.indexOf('$') < 0) {
                return true;
            }
            // the flags of a nested class say public for a protected one: what it was declared as is said beside
            String internalName = current.replace('.', '/');
            boolean declaredPublic = model.findAttribute(java.lang.classfile.Attributes.innerClasses())
                .map(inner -> inner.classes().stream().anyMatch(info -> info.innerClass().asInternalName().equals(internalName) && info.has(AccessFlag.PUBLIC)))
                .orElse(false);
            if (!declaredPublic) {
                return false;
            }
        }
    }

    private static String erasure(java.lang.constant.ClassDesc type) {
        if (type.isPrimitive()) {
            return type.displayName();
        }
        String descriptor = type.descriptorString();
        return type.isArray() ? descriptor.replace('/', '.') : descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
    }

    private ParameterKind kind(Signature signature) {
        if (!(signature instanceof Signature.ClassTypeSig type)) {
            return ParameterKind.OTHER;
        }
        String name = binaryName(type);
        if (MAPS.contains(name)) {
            return ParameterKind.MAP;
        }
        if (name.equals(FUNCTION)) {
            return ParameterKind.FUNCTION;
        }
        return JDK_FUNCTIONS.containsKey(name) || isFunctional(name) ? ParameterKind.FUNCTIONAL : ParameterKind.OTHER;
    }

    private static String parameterName(String name) {
        return RESERVED.contains(name) ? name + "_" : name;
    }

    /**
     * Writes the declarations of {@code micronaut/test}, the module a test written against Vitest asks the
     * application through. They refer to the declarations of {@code vitest}, so they are written only for a project
     * that has the package: elsewhere the compiler would report that it cannot find it.
     *
     * @param directory The directory, typically {@code .micronaut/types}
     * @throws IOException If the file cannot be written
     */
    public static void writeTestModule(Path directory) throws IOException {
        Files.createDirectories(directory);
        writeModule(directory, "micronaut-test.d.ts", true);
    }

    private static void writeModule(Path directory, String module, boolean streams) throws IOException {
        try (InputStream helper = JavaApiTypings.class.getResourceAsStream(module)) {
            if (helper == null) {
                throw new IOException("The helper module " + module + " is missing");
            }
            String text = new String(helper.readAllBytes(), StandardCharsets.UTF_8);
            // a collection has a stream where the type of one is declared
            NodeTypings.write(directory.resolve(module), (streams ? text : text.lines().filter(line -> !line.contains(STREAMS)).collect(Collectors.joining("\n", "", "\n"))).getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * The generated files and what they contain.
     *
     * @param files The declaration files by path, relative to the directory they are written to
     * @param packageCount The number of ambient modules
     * @param typeCount The number of Java types declared
     * @param memberCount The number of constructors, methods and fields declared
     * @param overloadsLeftOut The overloads that are not declared, because GraalJS gives a function to another one
     * @param overloadsNarrowed The overloads that are declared without the function they would otherwise take
     * @param functions The functional interfaces a parameter is declared to take a function for, by binary name.
     *     The run time hands a function to each of them as an object that calls it on its event loop.
     */
    public record Result(Map<String, String> files, int packageCount, int typeCount, int memberCount,
                         List<String> overloadsLeftOut, List<String> overloadsNarrowed, Map<String, FunctionType> functions) {

        /**
         * Writes the files, and the helper module beside them.
         *
         * @param directory The directory, typically {@code .micronaut/types}
         * @throws IOException If a file cannot be written
         */
        public void writeTo(Path directory) throws IOException {
            for (Map.Entry<String, String> file : files.entrySet()) {
                Path target = directory.resolve(file.getKey());
                Files.createDirectories(target.getParent());
                Files.writeString(target, file.getValue());
            }
            // a package that is no longer declared, an import of which has to be refused, left by a compilation before
            Path declared = directory.resolve("java");
            if (Files.isDirectory(declared)) {
                try (Stream<Path> present = Files.list(declared)) {
                    for (Path file : (Iterable<Path>) present.filter(f -> f.toString().endsWith(".d.ts"))::iterator) {
                        if (!files.containsKey("java/" + file.getFileName())) {
                            Files.delete(file);
                        }
                    }
                }
            }
            String streams = files.get("java/java.util.stream.d.ts");
            writeModule(directory, "micronaut.d.ts", streams != null && streams.contains("class Stream<"));
        }

        /**
         * @return The size of the generated declarations in characters
         */
        public long size() {
            return files.values().stream().mapToLong(String::length).sum();
        }
    }

    private record HelperType(String name, int typeArguments) {
    }

    /**
     * What the run time is told of a functional interface.
     *
     * @param parameters The number of parameters of its method, by which a function is given to one of two
     *     overloads that take functions
     * @param returns The binary name of the type its method returns, without type arguments, or {@code void}
     */
    public record FunctionType(int parameters, String returns) {
    }

    // What GraalJS can turn a JavaScript function into, in the order it prefers them
    private enum ParameterKind {
        MAP, FUNCTION, FUNCTIONAL, OTHER
    }

    // One overload: what distinguishes it, where it was declared and what it returns.
    private record Member(String declaringType, String name, boolean isStatic, String typeParameters, String parameters, String returns,
                          @Nullable String returnClass, @Nullable String documentation, boolean blocking, boolean isAbstract, String overrideKey,
                          boolean isProtected, @Nullable String alsoReturned) {
        // What a method marked as giving one result returns is awaited, whatever kind of publisher it declares
        Member single() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, SINGLE_PUBLISHER_OF + returns.substring(PUBLISHER_OF.length()),
                returnClass, documentation, blocking, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        // What a class that implements the method may return: an array where Java returns a list or a collection, a Set
        // or a Map of JavaScript where it returns one, which the generated type copies (BL127), and what implements the
        // Required type of an interface where Java returns the interface, whose default methods Java calls (BL114), and a
        // function where Java returns a functional interface, which the run time makes the interface of (BL127)
        Member implementable() {
            String own = alsoReturned != null ? alsoReturned : returnClass == null || !returns.endsWith(">") ? null : switch (returnClass) {
                case "java.util.List", "java.util.Collection" -> returns.startsWith("JavaList<") || returns.startsWith("JavaCollection<")
                    ? elementArray(returns.substring(returns.indexOf('<') + 1, returns.length() - 1)) : null;
                case "java.util.Set" -> returns.startsWith("JavaSet<") ? "Set<" + returns.substring(returns.indexOf('<') + 1) : null;
                case "java.util.Map" -> returns.startsWith("JavaMap<") ? "Map<" + returns.substring(returns.indexOf('<') + 1) : null;
                default -> null;
            };
            return own == null ? this : new Member(declaringType, name, isStatic, typeParameters, parameters, returns + " | " + own, returnClass, documentation,
                blocking, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        private static String elementArray(String element) {
            return (element.contains(" | ") || element.contains("=>") ? "(" + element + ")" : element) + "[]";
        }

        // What a method returns without the null it may return, where it overrides one that does not (BL133)
        Member notNull() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, returns.substring(0, returns.length() - OR_NULL.length()),
                returnClass, documentation, blocking, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        Member notBlocking() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, returns, returnClass, documentation, false, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        Member asPublic() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, returns, returnClass, documentation, blocking, isAbstract, overrideKey, false, alsoReturned);
        }

        String key() {
            return (isStatic ? "static " : "") + name + "(" + JavaOverloads.types(parameters) + ")";
        }

        String render() {
            // A Java method may be called constructor, which TypeScript only takes for a method as a computed name
            String declared = name.equals("constructor") ? "[\"constructor\"]" : name;
            // A blocking method is awaited: given to a TypeScript class, the object runs it off the event loop
            return (isProtected ? "protected " : "") + (isStatic ? "static " : "") + declared + typeParameters + "(" + parameters + "): "
                + (blocking ? "Promise<" + returns + ">" : returns) + ";";
        }
    }

    // The type variables that are in scope, with what each is written as.
    private record Scope(Map<String, String> variables) {
        static final Scope EMPTY = new Scope(Map.of());

        Scope with(List<Signature.TypeParam> parameters) {
            if (parameters.isEmpty()) {
                return this;
            }
            Map<String, String> extended = new LinkedHashMap<>(variables);
            parameters.forEach(parameter -> extended.put(parameter.identifier(), parameter.identifier()));
            return new Scope(extended);
        }
    }

    /** Writes the ambient module of one package. */
    private final class ModuleWriter {
        private final String packageName;
        private final StringBuilder body = new StringBuilder();
        private final Set<String> helperImports = new TreeSet<>();
        /** Imported top-level types by qualified name, with the local name of each. */
        private final Map<String, String> imports = new TreeMap<>();
        private final Set<String> localNames = new TreeSet<>();
        // the simple names of every type of the package, nested ones among them: ClassTypeDef.JavaClass of
        // sourcegen hides the helper type JavaClass inside its namespace, so the helper is imported by another name
        private final Set<String> declaredNames = new TreeSet<>();
        private int functionDepth;

        ModuleWriter(String packageName) {
            this.packageName = packageName;
            for (String name : classes.keySet()) {
                if (packageOf(name).equals(packageName)) {
                    String simpleName = packageName.isEmpty() ? name : name.substring(packageName.length() + 1);
                    if (simpleName.indexOf('$') < 0) {
                        localNames.add(simpleName);
                    }
                    declaredNames.addAll(List.of(simpleName.split("\\$")));
                }
            }
        }

        String finish() {
            StringBuilder file = new StringBuilder();
            file.append("// Generated from the Java API on the class path. Do not edit.\n");
            file.append("declare module \"java:").append(packageName).append("\" {\n");
            if (!helperImports.isEmpty()) {
                List<String> names = helperImports.stream().map(name -> declaredNames.contains(name) ? name + " as " + HELPER_ALIAS + name : name).toList();
                file.append("    import type { ").append(String.join(", ", names)).append(" } from \"").append(HELPER_MODULE).append("\";\n");
            }
            Map<String, List<String>> byPackage = new TreeMap<>();
            imports.forEach((qualified, local) -> {
                String simple = qualified.substring(qualified.lastIndexOf('.') + 1);
                byPackage.computeIfAbsent(packageOf(qualified), ignored -> new ArrayList<>()).add(simple.equals(local) ? simple : simple + " as " + local);
            });
            byPackage.forEach((from, names) -> file.append("    import type { ").append(String.join(", ", names)).append(" } from \"java:").append(from).append("\";\n"));
            file.append(JavadocReader.overloads(body)).append("}\n");
            return file.toString();
        }

        void writeType(String name, int depth) {
            ClassModel model = classes.get(name);
            if (model == null) {
                return;
            }
            String simpleName = name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
            String indent = "    ".repeat(depth);
            line(indent, documentation(name, ""));
            if (isAnnotation(model)) {
                writeAnnotation(model, simpleName, indent);
            } else {
                writeClass(model, name, simpleName, indent);
            }
            String value = SIMPLE_TYPES.get(name);
            // a class that is a value has no namespace to hold nested types
            List<String> nested = value != null && !value.equals(ANY) && !value.equals("void") ? List.of() : classes.keySet().stream()
                .filter(candidate -> candidate.startsWith(name + "$") && candidate.indexOf('$', name.length() + 1) < 0)
                .toList();
            if (!nested.isEmpty()) {
                body.append(indent).append("export namespace ").append(simpleName).append(" {\n");
                nested.forEach(candidate -> writeType(candidate, depth + 1));
                body.append(indent).append("}\n");
            }
        }

        private void writeAnnotation(ClassModel model, String simpleName, String indent) {
            List<String> properties = new ArrayList<>();
            String value = null;
            for (MethodModel member : model.methods()) {
                if (!member.flags().has(AccessFlag.ABSTRACT)) {
                    continue;
                }
                Signature type = MethodSignature.of(member.methodTypeSymbol()).result();
                String mapped = type instanceof Signature.ArrayTypeSig array
                    ? union(annotationMemberType(array.componentSignature())) + " | " + arrayOf(annotationMemberType(array.componentSignature()))
                    : annotationMemberType(type);
                boolean optional = member.findAttribute(Attributes.annotationDefault()).isPresent();
                String memberName = member.methodName().stringValue();
                properties.add(memberName + (optional ? "?" : "") + ": " + mapped);
                if (memberName.equals("value")) {
                    value = mapped;
                }
                members++;
            }
            Set<String> targets = targets(model);
            String decorator = decoratorType(targets);
            boolean bare = properties.stream().allMatch(property -> property.substring(0, property.indexOf(':')).endsWith("?"));
            if (bare) {
                // Applied as it is. A class cannot be told from a class given as the value, so an annotation whose
                // value is a class has to be called to be applied to one.
                String name = "export function " + simpleName;
                if (targets.contains("TYPE") && (value == null || !value.contains("JavaClass"))) {
                    body.append(indent).append(name).append("<T extends ").append(helper("JavaDecoratorTarget")).append(">(target: T): void;\n");
                }
                if (targets.contains("METHOD")) {
                    body.append(indent).append(name).append("(target: object, propertyKey: string | symbol, descriptor: ").append(helper("JavaPropertyDescriptor")).append("): void;\n");
                }
                if (targets.contains("FIELD")) {
                    body.append(indent).append(name).append("(target: object, propertyKey: string | symbol): void;\n");
                }
                if (targets.contains("PARAMETER") || targets.contains("FIELD")) {
                    body.append(indent).append(name).append("(target: object, propertyKey: ").append(targets.contains("PARAMETER") ? "string | symbol | undefined" : "undefined").append(", parameterIndex: number): void;\n");
                }
            }
            if (value != null) {
                body.append(indent).append("export function ").append(simpleName).append("(value: ").append(value).append("): ").append(decorator).append(";\n");
            }
            boolean allOptional = properties.stream().allMatch(property -> property.substring(0, property.indexOf(':')).endsWith("?"));
            String argument = properties.isEmpty() ? "" : "members" + (allOptional ? "?" : "") + ": { " + String.join("; ", properties) + " }";
            body.append(indent).append("export function ").append(simpleName).append("(").append(argument).append("): ").append(decorator).append(";\n");
        }

        private String decoratorType(Set<String> targets) {
            List<String> types = new ArrayList<>();
            for (String target : targets) {
                types.add(helper(switch (target) {
                    case "TYPE" -> "JavaClassDecorator";
                    case "METHOD" -> "JavaMethodDecorator";
                    case "FIELD" -> targets.contains("PARAMETER") ? "JavaPropertyDecorator" : "JavaFieldDecorator";
                    default -> "JavaParameterDecorator";
                }));
            }
            return String.join(" & ", types);
        }

        /** What the annotation may be applied to, of the places a decorator can sit on. */
        private Set<String> targets(ClassModel model) {
            Set<String> targets = new LinkedHashSet<>();
            for (Annotation annotation : model.findAttribute(Attributes.runtimeVisibleAnnotations()).map(a -> a.annotations()).orElse(List.of())) {
                if (annotation.className().stringValue().equals(TARGET)) {
                    for (AnnotationElement element : annotation.elements()) {
                        if (element.value() instanceof AnnotationValue.OfArray array) {
                            for (AnnotationValue target : array.values()) {
                                if (target instanceof AnnotationValue.OfEnum constant) {
                                    String elementType = constant.constantName().stringValue();
                                    // not a constructor or a type use: no decorator can sit there
                                    if (Set.of("TYPE", "METHOD", "FIELD", "PARAMETER").contains(elementType)) {
                                        targets.add(elementType);
                                    } else if (elementType.equals("ANNOTATION_TYPE")) {
                                        // an annotation is declared by a class of its members, which carries what
                                        // Java writes on the annotation type
                                        targets.add("TYPE");
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (targets.isEmpty()) {
                targets.addAll(List.of("TYPE", "METHOD", "FIELD", "PARAMETER"));
            }
            if (MEMBER_ANNOTATIONS.contains(model.thisClass().asInternalName())) {
                // a member of an annotation is a method in Java, and a property of the class that declares it in TypeScript
                targets.add("FIELD");
            }
            return targets;
        }

        private String annotationMemberType(Signature type) {
            if (type instanceof Signature.ClassTypeSig classType) {
                String name = binaryName(classType);
                if (name.equals("java.lang.Class")) {
                    // a class of the application is given as it is, a Java class as its declaration
                    return helper("JavaClassLiteral");
                }
                ClassModel referenced = classes.get(name);
                if (referenced != null && isAnnotation(referenced)) {
                    return ANY;
                }
            }
            return type(type, Scope.EMPTY);
        }

        // A class whose objects are values to TypeScript, a string or a number: java.lang.String, Long. Its name is
        // the type of the value, and the class itself is a java.lang.Class of that value with the static members of
        // the Java class. So find("name", String) gives an optional of string, and Long.TYPE and Long.max are there.
        private void writeValueClass(ClassModel model, String name, String simpleName, String value, String indent) {
            String valueType = value.equals("int") || value.equals("long") ? helper(value) : value;
            body.append(indent).append("export type ").append(simpleName).append(" = ").append(valueType).append(";\n");
            body.append(indent).append("export const ").append(simpleName).append(": ").append(helper("JavaClass")).append('<').append(valueType).append("> & {\n");
            writeStatics(model, name, "", indent + "    ");
            body.append(indent).append("};\n");
        }

        // A type of the JDK that has a helper type, java.util.Set, is the helper type where a source imports it by
        // its name, since that is what the Java API returns: Set.of() is a JavaSet, and so is a Set (BL114). The
        // class has the static members of the Java type and no members of its own, and its objects are the helper
        // type, so value instanceof Set narrows to it, and a namespace of the name holds what the type nests: Map.Entry.
        private void writeHelperClass(ClassModel model, String name, String simpleName, HelperType helperType, String indent) {
            List<Signature.TypeParam> parameters = typeParametersOf(model);
            String typeParameters = typeParameters(parameters, Scope.EMPTY.with(parameters));
            List<String> names = parameters.stream().map(Signature.TypeParam::identifier).toList();
            String arguments = names.isEmpty() ? "" : "<" + String.join(", ", names) + ">";
            body.append(indent).append("export abstract class ").append(simpleName).append(typeParameters).append(" {\n");
            body.append(indent).append("    private constructor();\n");
            writeStatics(model, name, "static ", indent + "    ");
            body.append(indent).append("}\n");
            body.append(indent).append("export interface ").append(simpleName).append(typeParameters).append(" extends ")
                .append(helper(helperType.name())).append(arguments).append(" {}\n");
        }

        // The public static fields and methods of a class, each prefixed as given
        private void writeStatics(ClassModel model, String name, String prefix, String inner) {
            Set<String> methodNames = new TreeSet<>();
            List<Member> methods = new ArrayList<>();
            Set<String> keys = new TreeSet<>();
            for (Member member : membersOf(model, name, Scope.EMPTY)) {
                if (member.isStatic() && !member.isProtected() && keys.add(member.key())) {
                    methods.add(member);
                    methodNames.add(member.name());
                }
            }
            for (FieldModel field : model.fields()) {
                String fieldName = field.fieldName().stringValue();
                if (!field.flags().has(AccessFlag.PUBLIC) || !field.flags().has(AccessFlag.STATIC) || field.flags().has(AccessFlag.SYNTHETIC)
                    || methodNames.contains(fieldName)) {
                    continue;
                }
                Signature signature = field.findAttribute(Attributes.signature())
                    .map(attribute -> attribute.asTypeSignature())
                    .orElseGet(() -> Signature.of(field.fieldTypeSymbol()));
                body.append(inner).append(prefix).append("readonly ").append(fieldName).append(": ").append(type(signature, Scope.EMPTY))
                    .append(JavaNullability.isNullable(field) ? OR_NULL : "").append(";\n");
                members++;
            }
            for (Member member : methods) {
                line(inner, member.documentation());
                body.append(inner).append(prefix).append(member.render().substring("static ".length())).append('\n');
                members++;
            }
        }

        // Whether a class has a constructor others may call: Optional has none
        private static boolean canBeCreated(ClassModel model) {
            return model.methods().stream().anyMatch(method -> method.methodName().equalsString("<init>") && method.flags().has(AccessFlag.PUBLIC));
        }

        private void writeClass(ClassModel model, String name, String simpleName, String indent) {
            String value = SIMPLE_TYPES.get(name);
            if (value != null && !value.equals(ANY) && !value.equals("void")) {
                writeValueClass(model, name, simpleName, value, indent);
                return;
            }
            HelperType helperType = HELPER_TYPES.get(name);
            // a class that can be created, CompletableFuture, stays a class, which has its constructors
            if (helperType != null && helperType.typeArguments() == typeParametersOf(model).size()
                && (model.flags().has(AccessFlag.INTERFACE) || model.flags().has(AccessFlag.ABSTRACT) || !canBeCreated(model))) {
                writeHelperClass(model, name, simpleName, helperType, indent);
                return;
            }
            Scope scope = Scope.EMPTY.with(typeParametersOf(model));
            String typeParameters = typeParameters(typeParametersOf(model), scope);
            boolean isInterface = model.flags().has(AccessFlag.INTERFACE);
            boolean isEnum = model.flags().has(AccessFlag.ENUM);
            String inner = indent + "    ";

            // The methods this type declares, then the overloads it inherits for the same names: TypeScript replaces
            // the inherited overloads of a name the subtype declares, where Java adds to them
            Map<String, Member> declared = new LinkedHashMap<>();
            Set<String> declaredNames = new TreeSet<>();
            for (Member member : membersOf(model, name, scope)) {
                declared.putIfAbsent(member.key(), member);
                if (!member.isStatic()) {
                    declaredNames.add(member.name());
                }
            }
            Map<String, Set<Integer>> origins = new TreeMap<>();
            List<Member> inherited = new ArrayList<>();
            List<Signature.ClassTypeSig> supertypes = supertypes(model);
            for (int i = 0; i < supertypes.size(); i++) {
                List<Member> fromSupertype = new ArrayList<>();
                collectInherited(supertypes.get(i), scope, fromSupertype, new TreeSet<>());
                for (Member member : fromSupertype) {
                    origins.computeIfAbsent(member.name(), ignored -> new TreeSet<>()).add(i);
                    inherited.add(member);
                }
            }
            for (Member member : inherited) {
                // also where two supertypes declare the name, which TypeScript only accepts if the subtype settles it
                if (declaredNames.contains(member.name()) || origins.getOrDefault(member.name(), Set.of()).size() > 1) {
                    Member existing = declared.get(member.key());
                    if (existing == null || (!existing.declaringType().equals(name) && isMoreSpecific(member, existing))) {
                        declared.put(member.key(), member);
                    }
                }
            }
            // A method that overrides one that does not block keeps the return type it overrides, as TypeScript requires
            Set<String> plain = new TreeSet<>();
            for (Member member : inherited) {
                if (!member.blocking()) {
                    plain.add(member.key());
                }
            }
            declared.replaceAll((key, member) -> member.blocking() && plain.contains(key) ? member.notBlocking() : member);
            // and one that may return null where the method it overrides does not returns what that one does, since
            // TypeScript refuses the wider type: getMessage() of an exception, which Throwable declares without the mark
            Set<String> notNull = new TreeSet<>();
            for (Member member : inherited) {
                if (!member.returns().endsWith(OR_NULL)) {
                    notNull.add(member.key());
                }
            }
            declared.replaceAll((key, member) -> member.returns().endsWith(OR_NULL) && notNull.contains(key) ? member.notNull() : member);
            // and one that overrides a method marked as giving one result gives one result too
            Set<String> single = new TreeSet<>();
            for (Member member : inherited) {
                if (member.returns().startsWith(SINGLE_PUBLISHER_OF)) {
                    single.add(member.key());
                }
            }
            declared.replaceAll((key, member) -> member.returns().startsWith(PUBLISHER_OF) && single.contains(key) ? single(member) : member);
            // The overloads of a name are all public or all protected to TypeScript. Where Java has both, or a subtype
            // makes public what it inherits as protected, the name is public.
            Set<String> publicNames = new TreeSet<>();
            for (Member member : declared.values()) {
                if (!member.isProtected()) {
                    publicNames.add((member.isStatic() ? "static " : "") + member.name());
                }
            }
            declared.replaceAll((key, member) -> member.isProtected() && publicNames.contains((member.isStatic() ? "static " : "") + member.name()) ? member.asPublic() : member);

            body.append(indent).append("export ").append(isInterface || model.flags().has(AccessFlag.ABSTRACT) ? "abstract " : "")
                .append("class ").append(simpleName).append(typeParameters).append(" {\n");
            Set<String> methodNames = new TreeSet<>();
            declared.values().forEach(member -> methodNames.add((member.isStatic() ? "static " : "") + member.name()));
            for (FieldModel field : model.fields()) {
                if (!field.flags().has(AccessFlag.PUBLIC) || field.flags().has(AccessFlag.SYNTHETIC)) {
                    continue;
                }
                boolean isStatic = field.flags().has(AccessFlag.STATIC);
                String fieldName = field.fieldName().stringValue();
                if (methodNames.contains((isStatic ? "static " : "") + fieldName) || classes.containsKey(name + "$" + fieldName)) {
                    continue;
                }
                Signature signature = field.findAttribute(Attributes.signature())
                    .map(attribute -> attribute.asTypeSignature())
                    .orElseGet(() -> Signature.of(field.fieldTypeSymbol()));
                String fieldType = type(signature, isStatic ? Scope.EMPTY : scope) + (JavaNullability.isNullable(field) ? OR_NULL : "");
                body.append(inner).append(isStatic ? "static " : "").append(field.flags().has(AccessFlag.FINAL) ? "readonly " : "")
                    .append(fieldName).append(": ").append(fieldType).append(";\n");
                members++;
            }
            boolean constructible = false;
            if (!isInterface && !isEnum && !model.flags().has(AccessFlag.ABSTRACT)) {
                Set<String> constructors = new LinkedHashSet<>();
                for (MethodModel method : model.methods()) {
                    if (method.methodName().equalsString("<init>") && method.flags().has(AccessFlag.PUBLIC)) {
                        String constructor = parameters(method, signature(method), scope, null);
                        if (constructor != null) {
                            constructors.add(constructor);
                        }
                    }
                }
                for (String constructor : constructors) {
                    body.append(inner).append("constructor(").append(constructor).append(");\n");
                    members++;
                    constructible = true;
                }
            }
            if (!constructible) {
                // A class that cannot be created with new can still be extended: it has the constructors a subclass
                // may call, which are protected to TypeScript whatever they are to Java
                Set<String> forSubclasses = new LinkedHashSet<>();
                if (!isInterface && !isEnum && !model.flags().has(AccessFlag.FINAL)) {
                    for (MethodModel method : model.methods()) {
                        if (method.methodName().equalsString("<init>") && (method.flags().has(AccessFlag.PUBLIC) || method.flags().has(AccessFlag.PROTECTED))) {
                            String constructor = parameters(method, signature(method), scope, null);
                            if (constructor != null) {
                                forSubclasses.add(constructor);
                            }
                        }
                    }
                }
                if (forSubclasses.isEmpty()) {
                    body.append(inner).append("private constructor();\n");
                }
                for (String constructor : forSubclasses) {
                    body.append(inner).append("protected constructor(").append(constructor).append(");\n");
                }
            }
            if (isEnum) {
                body.append(inner).append("name(): string;\n").append(inner).append("ordinal(): ").append(helper("int")).append(";\n");
            }
            for (Member member : declared.values()) {
                line(inner, member.documentation());
                body.append(inner).append(member.render()).append('\n');
                members++;
            }
            body.append(indent).append("}\n");

            List<String> heritage = new ArrayList<>();
            for (Signature.ClassTypeSig supertype : supertypes) {
                String supertypeName = binaryName(supertype);
                ClassModel referenced = classes.get(supertypeName);
                if (SIMPLE_TYPES.containsKey(supertypeName)) {
                    // a value of TypeScript, which nothing extends
                    continue;
                }
                if (referenced != null && !isAnnotation(referenced) && !supertypeName.equals(name)) {
                    heritage.add(classType(supertype, scope));
                } else if (supertypeName.equals("org.reactivestreams.Publisher") || COLLECTIONS.contains(supertypeName)) {
                    // a type that is a publisher is iterated as one, and a collection of the JDK is the helper type of
                    // its kind: an ArrayList is a JavaList, indexed and iterated as an array, where a method takes one
                    heritage.add(type(supertype, scope));
                }
            }
            if (name.equals("java.lang.Throwable")) {
                // a Java exception that TypeScript catches is an Error of JavaScript too, with its message, the name
                // of its class and a stack: so the compiler knows of e.message where e is narrowed to a Java class
                heritage.add("globalThis.Error");
            }
            if (!heritage.isEmpty()) {
                // Heritage goes on an interface that merges with the class, which lets a class extend several types
                body.append(indent).append("export interface ").append(simpleName).append(typeParameters)
                    .append(" extends ").append(String.join(", ", heritage)).append(" {}\n");
            }
            if (isInterface) {
                writeRequired(model, name, simpleName, typeParameters, membersOf(model, name, scope), inherited, indent);
            }
        }

        private List<Signature.ClassTypeSig> supertypes(ClassModel model) {
            List<Signature.ClassTypeSig> supertypes = new ArrayList<>();
            Optional<ClassSignature> signature = classSignature(model);
            if (signature.isPresent()) {
                supertypes.add(signature.get().superclassSignature());
                supertypes.addAll(signature.get().superinterfaceSignatures());
            } else {
                model.superclass().ifPresent(superclass -> supertypes.add(Signature.ClassTypeSig.of(superclass.asSymbol())));
                model.interfaces().forEach(type -> supertypes.add(Signature.ClassTypeSig.of(type.asSymbol())));
            }
            return supertypes;
        }

        /** Collects the instance methods of a supertype and of its supertypes, written for the subtype's scope. */
        private void collectInherited(Signature.ClassTypeSig supertype, Scope scope, List<Member> into, Set<String> visited) {
            String name = binaryName(supertype);
            // A collection of the JDK is its helper type, which is not declared, but a method a subtype declares
            // replaces the methods of its name: Queue.remove() would hide remove(Object) of Collection (BL133)
            ClassModel model = classes.containsKey(name) ? classes.get(name) : HELPER_TYPES.containsKey(name) ? jdkModel(name) : null;
            // the methods of Object are not those of an interface, which names it as its superclass in its class file: a
            // class that implements it would have to write them where a source imports Object (BL114)
            if (model == null || isAnnotation(model) || name.equals(OBJECT) || !visited.add(name)) {
                return;
            }
            // The supertype's own type variables stand for the arguments the subtype gives them
            Map<String, String> variables = new LinkedHashMap<>();
            List<Signature.TypeParam> parameters = typeParametersOf(model);
            List<Signature.TypeArg> arguments = supertype.typeArgs();
            for (int i = 0; i < parameters.size(); i++) {
                variables.put(parameters.get(i).identifier(), i < arguments.size() ? typeArgument(arguments.get(i), scope) : ANY);
            }
            Scope supertypeScope = new Scope(variables);
            for (Member member : membersOf(model, name, supertypeScope)) {
                if (!member.isStatic()) {
                    into.add(member);
                }
            }
            for (Signature.ClassTypeSig next : supertypes(model)) {
                collectInherited(next, supertypeScope, into, visited);
            }
        }

        // What a method overrides by: its name and the erased types of its parameters
        private static String overrideKey(MethodModel method) {
            String descriptor = method.methodTypeSymbol().descriptorString();
            return method.methodName().stringValue() + descriptor.substring(0, descriptor.indexOf(')') + 1);
        }

        // The instance methods an interface or one it extends gives a body, a bridge the compiler wrote included
        private void implementedBy(ClassModel model, Set<String> visited, Set<String> implemented) {
            if (!visited.add(model.thisClass().asInternalName())) {
                return;
            }
            for (MethodModel method : model.methods()) {
                if (!method.flags().has(AccessFlag.ABSTRACT) && !method.flags().has(AccessFlag.STATIC) && !method.methodName().stringValue().startsWith("<")) {
                    implemented.add(overrideKey(method));
                }
            }
            for (Signature.ClassTypeSig supertype : supertypes(model)) {
                ClassModel extended = classes.get(binaryName(supertype));
                if (extended != null) {
                    implementedBy(extended, visited, implemented);
                }
            }
        }

        /**
         * Writes the type a TypeScript class implements in place of a Java interface that has default methods: the
         * methods the class has to write, and none of those the interface or one it extends gives a body. It is
         * declared beside the interface as {@code Interface.Required}, or {@code Interface.Required$} where the
         * interface has a nested type named {@code Required} (BL8). An interface without default methods has
         * none, since a class implements it as it is, unless a method returns a collection or an interface that has
         * the type: what implements it may return the collection of TypeScript, or what implements the type of the
         * interface it returns, which only the type it implements in place of the interface says.
         */
        private void writeRequired(ClassModel model, String name, String simpleName, String typeParameters, List<Member> own, List<Member> inherited, String indent) {
            if (!hasRequired(name)) {
                return;
            }
            Set<String> implemented = new TreeSet<>();
            implementedBy(model, new TreeSet<>(), implemented);
            // what every object has, which an interface may declare again without a body
            implemented.addAll(OBJECT_METHODS);
            Map<String, Member> required = new LinkedHashMap<>();
            for (List<Member> members : List.of(own, inherited)) {
                for (Member member : members) {
                    if (!member.isStatic() && member.isAbstract() && !implemented.contains(member.overrideKey())) {
                        required.putIfAbsent(member.overrideKey(), member);
                    }
                }
            }
            String inner = indent + "    ";
            body.append(indent).append("export namespace ").append(simpleName).append(" {\n");
            body.append(inner).append("/** What a class that implements ").append(simpleName).append(" has to write: the methods without a default. */\n");
            body.append(inner).append("export interface ").append(requiredName(name)).append(typeParameters).append(" {\n");
            for (Member member : required.values()) {
                body.append(inner).append("    ").append(member.implementable().render()).append('\n');
            }
            body.append(inner).append("}\n").append(indent).append("}\n");
        }

        /**
         * Whether an interface has the type a TypeScript class implements in place of it: the interface, or one it
         * extends, gives a method a body, or a method without one returns a collection, an interface that has the type
         * or a functional interface, any of which what implements the method may return in place of what Java declares.
         */
        private boolean hasRequired(String name) {
            Boolean known = required.get(name);
            if (known != null) {
                return known;
            }
            // an interface whose method returns the interface again is decided by what else it has
            required.put(name, false);
            ClassModel model = classes.get(name);
            boolean has = false;
            if (model != null && model.flags().has(AccessFlag.INTERFACE) && !isAnnotation(model)) {
                Set<String> implemented = new TreeSet<>();
                implementedBy(model, new TreeSet<>(), implemented);
                has = !implemented.isEmpty();
                for (Iterator<MethodModel> methods = model.methods().iterator(); !has && methods.hasNext();) {
                    MethodModel method = methods.next();
                    if (method.flags().has(AccessFlag.ABSTRACT) && !method.flags().has(AccessFlag.STATIC)
                        && signature(method).result() instanceof Signature.ClassTypeSig result) {
                        String returned = binaryName(result);
                        has = COLLECTION_RETURNS.contains(returned) || hasRequiredType(returned) || kind(result) == ParameterKind.FUNCTIONAL || kind(result) == ParameterKind.FUNCTION;
                    }
                }
                for (Iterator<Signature.ClassTypeSig> supertypes = supertypes(model).iterator(); !has && supertypes.hasNext();) {
                    has = hasRequired(binaryName(supertypes.next()));
                }
            }
            required.put(name, has);
            return has;
        }

        // The name of the Required type of an interface: Required$ where the interface has a nested type named Required
        private String requiredName(String name) {
            return classes.containsKey(name + "$" + REQUIRED) ? REQUIRED_RENAMED : REQUIRED;
        }

        // Whether a type is a Java interface of its own declaration, not a value of TypeScript, with a Required type
        private boolean hasRequiredType(String name) {
            return !SIMPLE_TYPES.containsKey(name) && !HELPER_TYPES.containsKey(name) && hasRequired(name);
        }

        // What a class that implements a method may return beside what Java declares: what implements the Required type
        // of the interface it returns, and a function where that interface is functional, which an abstract method only
        // is given, since a class writes no other
        private @Nullable String alsoReturned(MethodModel method, Signature result, String returns, Scope scope) {
            String required = requiredReturn(result, scope);
            boolean functional = kind(result) == ParameterKind.FUNCTIONAL || kind(result) == ParameterKind.FUNCTION;
            if (!functional || !method.flags().has(AccessFlag.ABSTRACT) || method.flags().has(AccessFlag.STATIC) || returns.equals(ANY)) {
                return required;
            }
            String function = functionType((Signature.ClassTypeSig) result, scope);
            if (function == null) {
                return required;
            }
            return (required == null ? "" : required + " | ") + "(" + function + ")";
        }

        // The Required type of the interface a method returns or takes, which what implements it may stand in for
        private @Nullable String requiredReturn(Signature result, Scope scope) {
            if (!(result instanceof Signature.ClassTypeSig type)) {
                return null;
            }
            String name = binaryName(type);
            ClassModel model = classes.get(name);
            if (model == null || !hasRequiredType(name)) {
                return null;
            }
            return reference(name) + "." + requiredName(name) + typeArguments(type.typeArgs(), typeParametersOf(model).size(), scope);
        }

        private List<Member> membersOf(ClassModel model, String name, Scope scope) {
            List<MethodModel> methods = new ArrayList<>();
            // a class that can be extended also has its protected methods, for the class that extends it
            boolean extensible = !model.flags().has(AccessFlag.INTERFACE) && !model.flags().has(AccessFlag.FINAL);
            for (MethodModel method : model.methods()) {
                String methodName = method.methodName().stringValue();
                if (!methodName.startsWith("<") && (method.flags().has(AccessFlag.PUBLIC) || extensible && method.flags().has(AccessFlag.PROTECTED))
                    && !method.flags().has(AccessFlag.SYNTHETIC) && !method.flags().has(AccessFlag.BRIDGE)) {
                    methods.add(method);
                }
            }
            Map<MethodModel, boolean[]> refused = functionsRefused(methods);
            boolean blockingType = hasAnnotation(model, BLOCKING);
            List<Member> result = new ArrayList<>();
            for (MethodModel method : methods) {
                String methodName = method.methodName().stringValue();
                boolean isStatic = method.flags().has(AccessFlag.STATIC);
                MethodSignature signature = signature(method);
                Scope methodScope = (isStatic ? Scope.EMPTY : scope).with(signature.typeParameters());
                String returns = type(signature.result(), methodScope);
                if (JavaNullability.isNullable(method, TypeAnnotation.TargetType.METHOD_RETURN, -1) && !returns.equals("void") && !returns.equals(ANY)) {
                    returns = returns + OR_NULL;
                }
                String returnClass = signature.result() instanceof Signature.ClassTypeSig classType ? binaryName(classType) : null;
                String parameters = parameters(method, signature, methodScope, refused.get(method));
                String overload = name + "." + methodName + method.methodTypeSymbol().displayDescriptor();
                if (parameters == null) {
                    leftOut.add(overload);
                    continue;
                }
                if (refused.containsKey(method)) {
                    narrowed.add(overload);
                }
                Member member = new Member(name, methodName, isStatic, typeParameters(signature.typeParameters(), methodScope),
                    parameters, returns, returnClass, documentation(name, method), !isStatic && (blockingType || isBlocking(method)),
                    method.flags().has(AccessFlag.ABSTRACT), overrideKey(method), method.flags().has(AccessFlag.PROTECTED),
                    alsoReturned(method, signature.result(), returns, methodScope));
                result.add(!isStatic && returns.startsWith(PUBLISHER_OF) && isMarked(method, SINGLE_RESULT) ? single(member) : member);
            }
            return result;
        }

        // Finds the parameters that must not be offered a function: those of an overload that differs from another
        // in that one parameter only, where GraalJS would give the function to the other overload or to neither.
        private Map<MethodModel, boolean[]> functionsRefused(List<MethodModel> methods) {
            Map<MethodModel, boolean[]> refused = new IdentityHashMap<>();
            List<MethodModel[]> firstOfTwo = new ArrayList<>();
            for (int i = 0; i < methods.size(); i++) {
                for (int j = i + 1; j < methods.size(); j++) {
                    MethodModel first = methods.get(i);
                    MethodModel second = methods.get(j);
                    MethodTypeDesc firstType = first.methodTypeSymbol();
                    MethodTypeDesc secondType = second.methodTypeSymbol();
                    int count = firstType.parameterCount();
                    if (count == 0 || count != secondType.parameterCount() || !first.methodName().equalsString(second.methodName().stringValue())
                        || first.flags().has(AccessFlag.STATIC) != second.flags().has(AccessFlag.STATIC)
                        || signature(first).arguments().size() != count || signature(second).arguments().size() != count) {
                        continue;
                    }
                    int position = -1;
                    int differences = 0;
                    for (int parameter = 0; parameter < count; parameter++) {
                        if (!firstType.parameterType(parameter).equals(secondType.parameterType(parameter))) {
                            position = parameter;
                            differences++;
                        }
                    }
                    if (differences != 1) {
                        // the same parameters, or another parameter that tells the two apart
                        continue;
                    }
                    ParameterKind firstKind = kind(signature(first).arguments().get(position));
                    ParameterKind secondKind = kind(signature(second).arguments().get(position));
                    boolean firstTakesFunction = firstKind == ParameterKind.FUNCTION || firstKind == ParameterKind.FUNCTIONAL;
                    boolean secondTakesFunction = secondKind == ParameterKind.FUNCTION || secondKind == ParameterKind.FUNCTIONAL;
                    if (firstKind == ParameterKind.FUNCTIONAL && secondKind == ParameterKind.FUNCTIONAL) {
                        int firstArity = arity(signature(first).arguments().get(position));
                        int secondArity = arity(signature(second).arguments().get(position));
                        if (firstArity >= 0 && secondArity >= 0 && firstArity != secondArity) {
                            // the run time gives a function to the interface whose method takes as many parameters
                            // as the function declares: both overloads take one, the one of fewer parameters first,
                            // as the compiler takes the first that fits
                            if (firstArity > secondArity) {
                                firstOfTwo.add(new MethodModel[] {second, first});
                            }
                            continue;
                        }
                    }
                    // java.util.function.Function wins a function from another functional interface, and two other
                    // functional interfaces are an ambiguity GraalJS reports as an error. A map takes no function: the
                    // run time copies an object or a Map of JavaScript where Java takes one, and the function goes to
                    // the overload that takes a function (BL100)
                    if (firstKind == ParameterKind.MAP && secondTakesFunction || secondKind == ParameterKind.MAP && firstTakesFunction) {
                        // the compiler gives a function its parameter types from the first overload that fits, which
                        // a map would be: the overload that takes a function comes first
                        firstOfTwo.add(firstKind == ParameterKind.MAP ? new MethodModel[] {second, first} : new MethodModel[] {first, second});
                        continue;
                    }
                    if (secondTakesFunction && firstKind.compareTo(secondKind) <= 0 && firstTakesFunction) {
                        refused.computeIfAbsent(second, ignored -> new boolean[count])[position] = true;
                    }
                    if (firstTakesFunction && secondKind.compareTo(firstKind) <= 0 && secondTakesFunction) {
                        refused.computeIfAbsent(first, ignored -> new boolean[count])[position] = true;
                    }
                }
            }
            for (MethodModel[] pair : firstOfTwo) {
                // the overload the compiler should try first, then the other
                int earlier = methods.indexOf(pair[0]);
                int later = methods.indexOf(pair[1]);
                if (earlier > later) {
                    methods.add(later, methods.remove(earlier));
                }
            }
            return refused;
        }

        /** The function a functional interface stands for, or null if it cannot be written as one. */
        private @Nullable String functionType(Signature.ClassTypeSig type, Scope scope) {
            String name = binaryName(type);
            List<Signature.TypeArg> arguments = type.typeArgs();
            String shape = JDK_FUNCTIONS.get(name);
            if (shape != null) {
                int arrow = shape.indexOf('>');
                List<String> parameters = new ArrayList<>();
                for (int i = 0; i < arrow; i += 2) {
                    parameters.add("arg" + parameters.size() + ": " + functionTypeArgument(arguments, shape.charAt(i) - '0', scope));
                }
                String result = shape.substring(arrow + 1);
                String returns = switch (result) {
                    case "void", "boolean" -> result;
                    case "int" -> helper("int");
                    default -> later(functionTypeArgument(arguments, result.charAt(0) - '0', scope));
                };
                return "(" + String.join(", ", parameters) + ") => " + returns;
            }
            ClassModel model = classes.get(name);
            FunctionalInterfaces.Single single = model == null ? null : FunctionalInterfaces.single(model, classes);
            MethodModel method = single == null ? null : single.method();
            if (model == null || single == null || method == null || functionDepth > 0 || hasAnnotation(model, DEPRECATED)) {
                // a deprecated interface is offered no function: the run time would name it, which a build warns of
                return null;
            }
            MethodSignature signature = signature(method);
            if (!signature.typeParameters().isEmpty()) {
                return null;
            }
            Map<String, String> variables = new LinkedHashMap<>();
            List<Signature.TypeParam> parameters = typeParametersOf(model);
            for (int i = 0; i < parameters.size(); i++) {
                variables.put(parameters.get(i).identifier(), i < arguments.size() ? typeArgument(arguments.get(i), scope) : ANY);
            }
            // an interface it extends declares the method in the type variables of its own
            ClassModel owner = model;
            for (Signature.ClassTypeSig extended : single.path()) {
                Scope extending = new Scope(variables);
                owner = classes.get(binaryName(extended));
                List<Signature.TypeParam> declared = owner == null ? List.of() : typeParametersOf(owner);
                variables = new LinkedHashMap<>();
                for (int i = 0; i < declared.size(); i++) {
                    variables.put(declared.get(i).identifier(), i < extended.typeArgs().size() ? typeArgument(extended.typeArgs().get(i), extending) : ANY);
                }
            }
            Scope functionScope = new Scope(variables);
            functionDepth++;
            try {
                String rendered = parameters(method, signature, functionScope, null);
                if (rendered == null) {
                    return null;
                }
                if (isPublic(name)) {
                    functions.put(name, new FunctionType(method.methodTypeSymbol().parameterCount(), erasure(method.methodTypeSymbol().returnType())));
                }
                String returned = later(type(signature.result(), functionScope));
                if (JavaNullability.isNullable(method, TypeAnnotation.TargetType.METHOD_RETURN, -1) && !returned.equals("void") && !returned.equals(ANY)) {
                    returned = returned + OR_NULL;
                }
                return "(" + rendered + ") => " + returned;
            } finally {
                functionDepth--;
            }
        }

        // A function that gives its result later may be an async one: Java is handed a stage for its promise
        private String later(String returned) {
            String future = "JavaFuture<";
            return returned.startsWith(future) ? "PromiseLike<" + returned.substring(future.length()) : returned;
        }

        // The number of parameters of the method of a functional interface, or -1 where it is not known
        private int arity(Signature signature) {
            if (!(signature instanceof Signature.ClassTypeSig type)) {
                return -1;
            }
            String name = binaryName(type);
            String shape = JDK_FUNCTIONS.get(name);
            if (shape != null) {
                return (shape.indexOf('>') + 1) / 2;
            }
            ClassModel model = classes.get(name);
            FunctionalInterfaces.Single single = model == null ? null : FunctionalInterfaces.single(model, classes);
            MethodModel method = single == null ? null : single.method();
            return method == null ? -1 : method.methodTypeSymbol().parameterCount();
        }

        private String functionTypeArgument(List<Signature.TypeArg> arguments, int index, Scope scope) {
            return index < arguments.size() ? typeArgument(arguments.get(index), scope) : ANY;
        }

        /** Whether one inherited signature overrides another: it returns a subtype, or is declared by a subtype. */
        private boolean isMoreSpecific(Member candidate, Member existing) {
            String candidateReturn = candidate.returnClass();
            String existingReturn = existing.returnClass();
            if (candidateReturn != null && existingReturn != null && !candidateReturn.equals(existingReturn)) {
                return isSubtype(candidateReturn, existingReturn, new TreeSet<>());
            }
            return !candidate.declaringType().equals(existing.declaringType())
                && isSubtype(candidate.declaringType(), existing.declaringType(), new TreeSet<>());
        }

        private boolean isSubtype(String type, String supertype, Set<String> visited) {
            if (type.equals(supertype)) {
                return true;
            }
            ClassModel model = classes.get(type);
            if (model == null || !visited.add(type)) {
                return false;
            }
            for (Signature.ClassTypeSig next : supertypes(model)) {
                if (isSubtype(binaryName(next), supertype, visited)) {
                    return true;
                }
            }
            return false;
        }

        private MethodSignature signature(MethodModel method) {
            return method.findAttribute(Attributes.signature())
                .map(attribute -> attribute.asMethodSignature())
                .orElseGet(() -> MethodSignature.of(method.methodTypeSymbol()));
        }

        // The parameters, or null if the method is only reachable with a function GraalJS gives to another overload
        private @Nullable String parameters(MethodModel method, MethodSignature signature, Scope scope, boolean @Nullable [] functionRefused) {
            List<Signature> arguments = signature.arguments();
            List<String> names = method.findAttribute(Attributes.methodParameters())
                .map(attribute -> attribute.parameters().stream()
                    // the parameters the compiler adds, such as the enclosing instance, are not in the signature
                    .filter(parameter -> !parameter.has(AccessFlag.SYNTHETIC) && !parameter.has(AccessFlag.MANDATED))
                    .map(MethodParameterInfo::name)
                    .map(parameterName -> parameterName.map(utf8 -> utf8.stringValue()).orElse(""))
                    .toList())
                .orElse(List.of());
            boolean varargs = method.flags().has(AccessFlag.VARARGS);
            List<String> parameters = new ArrayList<>();
            for (int i = 0; i < arguments.size(); i++) {
                String parameterName = names.size() == arguments.size() && !names.get(i).isEmpty() ? parameterName(names.get(i)) : "arg" + i;
                String parameterType = type(arguments.get(i), scope);
                boolean rest = varargs && i == arguments.size() - 1 && arguments.get(i) instanceof Signature.ArrayTypeSig;
                ParameterKind kind = kind(arguments.get(i));
                if ((kind == ParameterKind.FUNCTION || kind == ParameterKind.FUNCTIONAL) && arguments.get(i) instanceof Signature.ClassTypeSig functional) {
                    boolean refused = functionRefused != null && functionRefused[i];
                    String function = refused ? null : functionType(functional, scope);
                    if (parameterType.equals(ANY)) {
                        // a functional interface of the JDK has no declaration of its own: it is a function or nothing
                        if (refused) {
                            return null;
                        }
                        if (function != null) {
                            parameterType = function;
                        }
                    } else if (function != null) {
                        parameterType = parameterType + " | (" + function + ")";
                    }
                }
                if (!rest && arguments.get(i) instanceof Signature.ClassTypeSig collection) {
                    // where Java takes a collection, TypeScript hands over its own, which the run time copies (BL101)
                    String own = ownCollection(collection, scope);
                    if (own != null) {
                        parameterType = parameterType + " | " + own;
                    }
                }
                String required = rest || functionDepth > 0 || parameterType.equals(ANY) ? null : requiredReturn(arguments.get(i), scope);
                if (required != null) {
                    // what implements the Required type of an interface is one, with the default methods, to Java, where
                    // TypeScript calls the method; a method Java calls, of a function or one TypeScript writes, is given one (BL114)
                    parameterType = parameterType + " | " + required;
                }
                if (THROWN.contains(parameterType) && functionDepth == 0) {
                    // an error of JavaScript is an exception where Java takes one
                    parameterType = parameterType + " | " + helper("ThrownError");
                }
                if (parameterType.startsWith(CLASS_OF)) {
                    // where Java takes a class, TypeScript may hand over one of its own, or a Java type it imports
                    parameterType = helper("JavaClassOf") + parameterType.substring(CLASS_OF.length() - 1);
                }
                if (!rest && JavaNullability.isNullable(method, TypeAnnotation.TargetType.METHOD_FORMAL_PARAMETER, i) && !parameterType.equals(ANY)) {
                    parameterType = union(parameterType) + " | null";
                }
                if (rest && parameterType.equals("bytes")) {
                    // byte... is given byte by byte, each a number
                    parameterType = arrayOf(helper("int"));
                }
                parameters.add((rest ? "..." : "") + parameterName + ": " + parameterType);
            }
            return String.join(", ", parameters);
        }

        private Member single(Member member) {
            helperImports.add(SINGLE_PUBLISHER_OF.substring(0, SINGLE_PUBLISHER_OF.length() - 1));
            return member.single();
        }

        private static boolean isBlocking(MethodModel method) {
            return isMarked(method, BLOCKING);
        }

        private static boolean isMarked(MethodModel method, String descriptor) {
            return method.findAttribute(Attributes.runtimeVisibleAnnotations()).stream().flatMap(a -> a.annotations().stream())
                .anyMatch(annotation -> annotation.className().stringValue().equals(descriptor));
        }

        // A bound TypeScript can use names a class or an interface: by its name, or by the name it is imported by where
        // another type has the name, pkg_Type, as a helper type is imported as micronaut_Type. A primitive is none.
        private static boolean isClassBound(String bound) {
            int end = 0;
            while (end < bound.length() && Character.isJavaIdentifierPart(bound.charAt(end))) {
                end++;
            }
            String name = bound.substring(0, end);
            String simpleName = name.substring(name.lastIndexOf('_') + 1);
            return !name.isEmpty() && (Character.isUpperCase(name.charAt(0)) || !simpleName.isEmpty() && Character.isUpperCase(simpleName.charAt(0)));
        }

        private String typeParameters(List<Signature.TypeParam> parameters, Scope scope) {
            if (parameters.isEmpty()) {
                return "";
            }
            List<String> rendered = new ArrayList<>();
            for (Signature.TypeParam parameter : parameters) {
                String bound = parameter.classBound().or(() -> parameter.interfaceBounds().stream().findFirst())
                    .filter(type -> !(type instanceof Signature.ClassTypeSig classType) || !helperSupertypes().contains(binaryName(classType)))
                    .map(type -> type(type, scope))
                    .orElse(ANY);
                // A bound that maps to a primitive or to anything says nothing TypeScript can use
                boolean useful = !bound.equals(ANY) && isClassBound(bound);
                // an error class of TypeScript is an exception to Java, so it may stand where one is asked for
                String extended = THROWN.contains(bound) ? bound + " | " + helper("ThrownError") : bound;
                rendered.add(parameter.identifier() + (useful ? " extends " + extended : "") + " = any");
            }
            return "<" + String.join(", ", rendered) + ">";
        }

        private String type(Signature signature, Scope scope) {
            return switch (signature) {
                case Signature.BaseTypeSig base -> switch (base.baseType()) {
                    case 'B', 'S', 'I' -> helper("int");
                    case 'J' -> helper("long");
                    case 'F', 'D' -> "number";
                    case 'Z' -> "boolean";
                    case 'C' -> "string";
                    default -> "void";
                };
                case Signature.TypeVarSig variable -> scope.variables().getOrDefault(variable.identifier(), ANY);
                case Signature.ArrayTypeSig array -> array.componentSignature() instanceof Signature.BaseTypeSig component && component.baseType() == 'B'
                    ? helper("bytes") : arrayOf(type(array.componentSignature(), scope));
                case Signature.ClassTypeSig classType -> classType(classType, scope);
            };
        }

        private String classType(Signature.ClassTypeSig type, Scope scope) {
            String name = binaryName(type);
            String simple = SIMPLE_TYPES.get(name);
            if (simple != null) {
                return simple.equals("int") || simple.equals("long") ? helper(simple) : simple;
            }
            HelperType helperType = HELPER_TYPES.get(name);
            if (helperType != null) {
                return helper(helperType.name()) + typeArguments(type.typeArgs(), helperType.typeArguments(), scope);
            }
            ClassModel model = classes.get(name);
            if (model == null || isAnnotation(model)) {
                return ANY;
            }
            return reference(name) + typeArguments(type.typeArgs(), typeParametersOf(model).size(), scope);
        }

        private String typeArguments(List<Signature.TypeArg> arguments, int expected, Scope scope) {
            if (expected == 0) {
                return "";
            }
            List<String> rendered = new ArrayList<>();
            for (int i = 0; i < expected; i++) {
                rendered.add(i < arguments.size() ? typeArgument(arguments.get(i), scope) : ANY);
            }
            return "<" + String.join(", ", rendered) + ">";
        }

        private String typeArgument(Signature.TypeArg argument, Scope scope) {
            return switch (argument) {
                case Signature.TypeArg.Unbounded ignored -> ANY;
                case Signature.TypeArg.Bounded bounded -> type(bounded.boundType(), scope);
            };
        }

        /** The name a type is referred to by in this module, importing its top-level type if it is in another. */
        private String reference(String name) {
            String typePackage = packageOf(name);
            String path = typePackage.isEmpty() ? name : name.substring(typePackage.length() + 1);
            int nested = path.indexOf('$');
            String topLevel = nested < 0 ? path : path.substring(0, nested);
            String rest = nested < 0 ? "" : path.substring(nested).replace('$', '.');
            if (typePackage.equals(packageName)) {
                return topLevel + rest;
            }
            String qualified = typePackage + "." + topLevel;
            String local = imports.get(qualified);
            if (local == null) {
                local = topLevel;
                if (localNames.contains(local) || imports.containsValue(local)) {
                    local = typePackage.replace('.', '_') + "_" + topLevel;
                }
                imports.put(qualified, local);
            }
            return local + rest;
        }

        // The collection of JavaScript that a parameter of a collection of Java also takes, or null for another type
        private @Nullable String ownCollection(Signature.ClassTypeSig collection, Scope scope) {
            List<Signature.TypeArg> arguments = collection.typeArgs();
            String first = arguments.isEmpty() ? ANY : typeArgument(arguments.get(0), scope);
            return switch (binaryName(collection)) {
                case "java.util.List", "java.util.Collection" -> "readonly " + arrayOf(first);
                case "java.util.Set" -> "ReadonlySet<" + first + ">";
                case "java.util.Map" -> {
                    String values = arguments.size() > 1 ? typeArgument(arguments.get(1), scope) : ANY;
                    // an object of string keys is a map too
                    yield "ReadonlyMap<" + first + ", " + values + ">" + (first.equals("string") ? " | { readonly [key: string]: " + values + " }" : "");
                }
                default -> null;
            };
        }

        private String helper(String name) {
            helperImports.add(name);
            return declaredNames.contains(name) ? HELPER_ALIAS + name : name;
        }

        private @Nullable String documentation(String type, String member) {
            Map<String, String> ofType = documentation.get(type.replace('$', '.'));
            return ofType == null ? null : ofType.get(member);
        }

        // The documentation of an overload: by its parameter types, then by their number, then by the name (BL27)
        private @Nullable String documentation(String type, MethodModel method) {
            Map<String, String> ofType = documentation.get(type.replace('$', '.'));
            if (ofType == null) {
                return null;
            }
            String name = method.methodName().stringValue();
            List<String> parameters = new ArrayList<>();
            for (ClassDesc parameter : method.methodTypeSymbol().parameterList()) {
                String simple = parameter.displayName();
                parameters.add(simple.substring(simple.lastIndexOf('$') + 1));
            }
            String found = ofType.get(JavadocReader.signatureKey(name, parameters));
            if (found == null) {
                found = ofType.get(JavadocReader.arityKey(name, parameters.size()));
            }
            return found == null ? ofType.get(name) : found;
        }

        private void line(String indent, @Nullable String documentation) {
            JavadocReader.comment(body, indent, documentation);
        }

        private static String arrayOf(String component) {
            return union(component) + "[]";
        }

        private static String union(String type) {
            return type.contains(" | ") || type.contains("=>") ? "(" + type + ")" : type;
        }
    }
}
