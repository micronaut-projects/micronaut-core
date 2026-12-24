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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 * Scans classpath directories, JARs, and JDK class files to assemble the set of loadable public Java types
 * to declare for TypeScript.
 */
@Internal
final class JavaClasspathScanner {

    private static final String CLASS_SUFFIX = ".class";
    // import { A, type B, C as D } from "java:java.util", of a package of the JDK
    private static final Pattern JDK_IMPORT = Pattern.compile("import\\s+(?:type\\s+)?\\{([^}]*)}\\s*from\\s*[\"']java:(javax?\\.[\\w.]+)[\"']");
    // a string that names a Java package as a module, wherever a source imports or exports it
    private static final Pattern JAVA_MODULE = Pattern.compile("(?:from|import)\\s*\\(?\\s*[\"']java:([\\w.]+)[\"']");
    // where the chain of superclasses of the JDK is not followed further
    private static final Set<String> JDK_ROOTS = Set.of("java/lang/Object", "java/lang/Enum", "java/lang/Record");
    private static final Set<String> JDK_CLOSEABLE = Set.of("java/io/Closeable", "java/lang/AutoCloseable");
    // interfaces of the JDK that say something of a type and give it nothing to call
    private static final Set<String> JDK_MARKERS = Set.of("java.lang.Comparable", "java.lang.Cloneable", "java.io.Serializable",
        "java.lang.constant.Constable", "java.lang.constant.ConstantDesc");
    // types of the JDK the API names that are not declared for it: an annotation the sources declare is no Annotation
    // to the compiler, so a bound of Annotation stays any
    private static final Set<String> JDK_UNDECLARED = Set.of("java.lang.annotation.Annotation");

    private final Predicate<String> packages;
    private final Set<String> imported;
    private final Map<String, ClassModel> classes = new TreeMap<>();
    // The classes no source can import that a declared one extends, whose public members it has
    private final Map<String, ClassModel> hidden = new TreeMap<>();
    // The classes that are not public, by name, with the jar or the class file each is read from
    private final Map<String, Path> notPublic = new HashMap<>();
    // Those of them that are given as they are, and read from nowhere
    private final Map<String, ClassModel> notPublicGiven = new HashMap<>();
    // The public types of packages that are not selected, by name, with the jar or the class file each is read from
    private final TreeMap<String, Path> elsewhere = new TreeMap<>();
    // The names of all classes that were read, declared or not, and whether a class of another name is of the JDK
    private final Set<String> present = new HashSet<>();
    private final Map<String, Boolean> ofTheJdk = new HashMap<>();

    private JavaClasspathScanner(Predicate<String> packages, Set<String> imported) {
        this.packages = name -> imported.contains(name) || packages.test(name);
        this.imported = imported;
    }

    static Set<String> importedPackages(Collection<String> sources) {
        Set<String> packages = new TreeSet<>();
        for (String source : sources) {
            Matcher imported = JAVA_MODULE.matcher(source);
            while (imported.find()) {
                packages.add(imported.group(1));
            }
        }
        return packages;
    }

    static Map<String, byte[]> jdkTypes(Collection<String> sources, Collection<String> always) throws IOException {
        Set<String> names = jdkNames(sources, always);
        Map<String, byte[]> classFiles = new LinkedHashMap<>();
        Deque<String> pending = new ArrayDeque<>(names);
        while (!pending.isEmpty()) {
            String name = pending.poll();
            if (classFiles.containsKey(name)) {
                continue;
            }
            try (InputStream stream = ClassLoader.getSystemResourceAsStream(name.replace('.', '/') + CLASS_SUFFIX)) {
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

    // the JDK types the sources import, and those that are always there
    private static Set<String> jdkNames(Collection<String> sources, Collection<String> always) {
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
        return names;
    }

    static Scanned scan(List<Path> classpath, List<byte[]> classFiles, Predicate<String> packages, Set<String> imported) throws IOException {
        JavaClasspathScanner scanner = new JavaClasspathScanner(packages, imported);
        for (Path entry : classpath) {
            scanner.read(entry);
        }
        classFiles.forEach(scanner::accept);
        scanner.declareLibraryReferences();
        scanner.leaveOutUnloadable();
        scanner.declareJdkReferences();
        scanner.declareJdkSuperclasses();
        scanner.pruneOrphanNested();
        return new Scanned(scanner.classes, scanner.hidden);
    }

    // A type of the JDK that a member of the declared API names, Stream where BeanProvider.stream() returns one, is
    // declared too, so that what TypeScript calls on it is checked and not any. Only the types the API of the
    // class path names directly: what those name in turn stays any, since the JDK is too large to follow.
    private void declareJdkReferences() throws IOException {
        Set<String> referenced = referencedTypes(name -> name.startsWith("java.") && !name.contains("$"));
        for (String name : referenced) {
            if (classes.containsKey(name) || !isDeclarable(name)) {
                continue;
            }
            try (InputStream stream = ClassLoader.getSystemResourceAsStream(name.replace('.', '/') + CLASS_SUFFIX)) {
                if (stream != null) {
                    accept(stream.readAllBytes());
                }
            }
        }
    }

    // Whether a type of the JDK is declared where the API leads to it: some have a type of TypeScript in place of them
    private static boolean isDeclarable(String name) {
        return !JavaApiModel.SIMPLE_TYPES.containsKey(name) && !JavaApiModel.HELPER_TYPES.containsKey(name) && !JavaApiModel.JDK_FUNCTIONS.containsKey(name)
            && !JDK_ROOTS.contains(name.replace('.', '/')) && !JDK_UNDECLARED.contains(name);
    }

    // A type of a package that is not selected, which a member of the declared API names, is declared with the types
    // nested in it, so that HttpRequest.getBody() of a Netty request is checked where no source imports Netty.
    // As with the JDK only the types the selected packages name: what those name in turn stays any. But what they
    // extend is declared up to the top, wherever it is: a type has no trace of the members of a supertype that is
    // not declared, and the methods all builders of a library share are often a few packages away.
    private void declareLibraryReferences() throws IOException {
        Set<String> asked = new HashSet<>();
        readHidden();
        Set<String> names = referencedTypes(name -> !name.startsWith("java."));
        while (asked.addAll(names)) {
            declareLibraryTypes(names);
            readHidden();
            names = undeclaredSupertypes();
            // one that was read and is not offered, as it is internal, is not read again
            names.removeAll(asked);
        }
    }

    // The types that declared ones extend and implement directly, where they are not declared themselves
    private Set<String> undeclaredSupertypes() {
        return Stream.concat(classes.values().stream(), hidden.values().stream()).flatMap(JavaClasspathScanner::supertypeNames)
            .filter(name -> !name.startsWith("java.") && !classes.containsKey(name) && !hidden.containsKey(name))
            .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Stream<String> supertypeNames(ClassModel model) {
        return Stream.concat(model.superclass().stream(), model.interfaces().stream()).map(type -> type.asInternalName().replace('/', '.'));
    }

    // Reads the classes that are not public and that declared ones extend, up to the first that is: a public class has
    // the public members of such a class, as a builder has those that all builders of its library share
    private void readHidden() throws IOException {
        Deque<ClassModel> pending = new ArrayDeque<>(classes.values());
        pending.addAll(hidden.values());
        while (!pending.isEmpty()) {
            for (String name : supertypeNames(pending.poll()).toList()) {
                if (classes.containsKey(name) || hidden.containsKey(name)) {
                    continue;
                }
                ClassModel model = readNotPublic(name);
                if (model != null) {
                    hidden.put(name, model);
                    pending.add(model);
                }
            }
        }
    }

    private @Nullable ClassModel readNotPublic(String name) throws IOException {
        ClassModel given = notPublicGiven.get(name);
        if (given != null) {
            return given;
        }
        Path location = notPublic.get(name);
        if (location == null) {
            location = elsewhere.get(name);
        }
        String classFile = name.replace('.', '/') + CLASS_SUFFIX;
        byte[] bytes = null;
        if (location == null) {
            if (name.startsWith("java.")) {
                try (InputStream stream = ClassLoader.getSystemResourceAsStream(classFile)) {
                    bytes = stream == null ? null : stream.readAllBytes();
                }
            }
        } else if (location.toString().endsWith(CLASS_SUFFIX)) {
            bytes = Files.readAllBytes(location);
        } else {
            try (JarFile jar = new JarFile(location.toFile())) {
                JarEntry entry = jar.getJarEntry(classFile);
                if (entry != null) {
                    try (InputStream stream = jar.getInputStream(entry)) {
                        bytes = stream.readAllBytes();
                    }
                }
            }
        }
        ClassModel model = bytes == null ? null : ClassFile.of().parse(bytes);
        return model == null || model.flags().has(AccessFlag.PUBLIC) ? null : model;
    }

    private void declareLibraryTypes(Set<String> names) throws IOException {
        Map<Path, Set<String>> byEntry = new HashMap<>();
        for (String name : names) {
            String outer = name.indexOf('$') < 0 ? name : name.substring(0, name.indexOf('$'));
            if (classes.containsKey(outer) || JavaApiModel.HELPER_TYPES.containsKey(outer) || JavaApiModel.SIMPLE_TYPES.containsKey(outer)) {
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
                    JarEntry classFile = jar.getJarEntry(name.replace('.', '/') + CLASS_SUFFIX);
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
    // another where that is there, cannot be loaded, so TypeScript is not offered it. Nor is one that extends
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
        return ofTheJdk.computeIfAbsent(name, type -> ClassLoader.getPlatformClassLoader().getResource(type.replace('.', '/') + CLASS_SUFFIX) != null);
    }

    // The classes the public and protected members of the declared types name, and those they extend, that the given
    // predicate accepts
    private Set<String> referencedTypes(Predicate<String> accepted) {
        Set<String> referenced = new TreeSet<>();
        for (ClassModel model : Stream.concat(classes.values().stream(), hidden.values().stream()).toList()) {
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

    // A class that extends a class of the JDK has the members of that class, getMessage of an exception among
    // them, only where the class is declared. So the classes of the JDK that a declared class extends are declared
    // too, up to Object. An enum and a record are declared without what they extend, as before.
    // The same holds for the interfaces a type of the JDK extends or implements: a PreparedStatement is closed by the
    // method of Statement, and a ZonedDateTime is made an Instant by a default method of ChronoZonedDateTime. Those of
    // the other types are declared already, as what they name.
    private void declareJdkSuperclasses() throws IOException {
        Deque<ClassModel> pending = new ArrayDeque<>(classes.values());
        while (!pending.isEmpty()) {
            ClassModel model = pending.poll();
            List<String> extended = new ArrayList<>();
            model.superclass().map(ClassEntry::asInternalName).filter(superclass -> superclass.startsWith("java/") && !JDK_ROOTS.contains(superclass))
                .ifPresent(extended::add);
            // and what can be closed says so, an upload among them
            boolean followed = isFollowed(model.thisClass().asInternalName());
            model.interfaces().stream().map(ClassEntry::asInternalName).filter(name -> JDK_CLOSEABLE.contains(name) || followed && isFollowed(name)).forEach(extended::add);
            for (String supertype : extended) {
                if (classes.containsKey(supertype.replace('/', '.'))) {
                    continue;
                }
                try (InputStream stream = ClassLoader.getSystemResourceAsStream(supertype + CLASS_SUFFIX)) {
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
        readHidden();
    }

    // Whether it is a type of the JDK whose members are its own and those of its interfaces. A List has the members of the
    // type that TypeScript has in place of it
    private static boolean isFollowed(String internalName) {
        String name = internalName.replace('/', '.');
        return name.startsWith("java.") && !JDK_MARKERS.contains(name) && isDeclarable(name);
    }

    // A nested type is only declared inside its enclosing type. One that is public inside a class that is not can be
    // extended by a class that is declared, as the builder of a class by that of the class it extends
    private void pruneOrphanNested() {
        Map<String, ClassModel> read = new HashMap<>(classes);
        classes.keySet().removeIf(name -> {
            for (int nested = name.lastIndexOf('$'); nested > 0; nested = name.lastIndexOf('$', nested - 1)) {
                if (!classes.containsKey(name.substring(0, nested))) {
                    return true;
                }
            }
            return false;
        });
        read.keySet().removeAll(classes.keySet());
        hidden.putAll(read);
    }

    private void read(Path entry) throws IOException {
        if (Files.isDirectory(entry)) {
            try (Stream<Path> files = Files.walk(entry)) {
                for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(CLASS_SUFFIX))::iterator) {
                    if (!elsewhere(entry.relativize(file).toString().replace(File.separatorChar, '/'), file)) {
                        accept(Files.readAllBytes(file), file, false);
                    }
                }
            }
        } else if (entry.toString().endsWith(".jar") && Files.isRegularFile(entry)) {
            try (JarFile jar = new JarFile(entry.toFile())) {
                for (JarEntry jarEntry : (Iterable<JarEntry>) jar.stream()::iterator) {
                    if (jarEntry.getName().endsWith(CLASS_SUFFIX) && !jarEntry.getName().startsWith("META-INF/") && !elsewhere(jarEntry.getName(), entry)) {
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
        String name = path.substring(0, path.length() - CLASS_SUFFIX.length()).replace('/', '.');
        String packageName = JavaApiModel.packageOf(name);
        if (packages.test(packageName)) {
            return false;
        }
        present.add(name);
        String simpleName = name.substring(name.lastIndexOf('.') + 1);
        if (!simpleName.equals("package-info") && !simpleName.equals("module-info") && !isImplementation(packageName)) {
            elsewhere.putIfAbsent(name, location);
        }
        return true;
    }

    // Whether a package holds the implementation of a library by its name, whose types are not offered
    private static boolean isImplementation(String packageName) {
        return (packageName + ".").contains(".internal.") || (packageName + ".").contains(".impl.");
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
        if (!model.flags().has(AccessFlag.PUBLIC)) {
            if (location != null) {
                notPublic.putIfAbsent(name, location);
            } else {
                notPublicGiven.putIfAbsent(name, model);
            }
        }
        if (!model.flags().has(AccessFlag.PUBLIC) || model.flags().has(AccessFlag.SYNTHETIC)
            || simpleName.equals("package-info") || simpleName.equals("module-info")) {
            return;
        }
        String packageName = JavaApiModel.packageOf(name);
        // a library may keep a public type there that its API names, as the headers of a message are in NATS: a source
        // that imports from such a package gets its types
        if (isImplementation(packageName) && !imported.contains(packageName)) {
            return;
        }
        if (!named && !packages.test(packageName)) {
            if (location != null) {
                elsewhere.putIfAbsent(name, location);
            }
            return;
        }
        for (String segment : simpleName.split("\\$")) {
            // an anonymous or local class, or one with a name nothing can import
            if (!JavaApiModel.isIdentifier(segment)) {
                return;
            }
        }
        if (JavaApiModel.hasAnnotation(model, JavaApiModel.INTERNAL)) {
            return;
        }
        classes.putIfAbsent(name, model);
    }

    private static boolean visible(boolean isPublic, boolean isProtected, boolean synthetic) {
        return (isPublic || isProtected) && !synthetic;
    }

    private static void collectTypes(Signature type, Set<String> names, Predicate<String> accepted) {
        switch (type) {
            case Signature.ArrayTypeSig array -> collectTypes(array.componentSignature(), names, accepted);
            case Signature.ClassTypeSig classType -> {
                String name = JavaApiModel.binaryName(classType);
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

    /**
     * The classes of a class path.
     *
     * @param classes The declared ones, by name
     * @param hidden Those that declared ones extend and no source can import
     */
    record Scanned(Map<String, ClassModel> classes, Map<String, ClassModel> hidden) {
    }
}
