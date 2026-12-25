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

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Holds the scanned Java class models, shared type-mapping tables, analysis caches, and internal model records
 * used while rendering TypeScript declarations.
 */
@Internal
final class JavaApiModel {

    static final String DEPRECATED = "Ljava/lang/Deprecated;";
    static final String INTERNAL = "Lio/micronaut/core/annotation/Internal;";
    static final String TARGET = "Ljava/lang/annotation/Target;";
    // the prefix of a helper type imported where a Java type of its name is declared
    static final String HELPER_ALIAS = "micronaut_";
    static final String OR_NULL = " | null";
    static final String BLOCKING = "Lio/micronaut/core/annotation/Blocking;";
    static final String SINGLE_RESULT = "Lio/micronaut/core/async/annotation/SingleResult;";
    static final String PUBLISHER_OF = "JavaPublisher<";
    static final String CLASS_OF = "JavaClass<";
    static final String CLASS_TYPE = "java.lang.Class";
    // the exceptions of Java that an error of JavaScript is handed over as
    static final Set<String> THROWN = Set.of("Throwable", "Exception", "RuntimeException");
    static final String SINGLE_PUBLISHER_OF = "JavaSinglePublisher<";
    static final String ANY = "any";
    static final String OBJECT = "java.lang.Object";
    static final Set<String> OBJECT_METHODS = Set.of("equals(Ljava/lang/Object;)", "hashCode()", "toString()");
    // The annotations that are written on the members of an annotation
    static final String COLLECTION_TYPE = "java.util.Collection";
    static final String LIST_TYPE = "java.util.List";
    static final String SET_TYPE = "java.util.Set";
    static final String MAP_TYPE = "java.util.Map";
    static final String PUBLISHER = "org.reactivestreams.Publisher";
    static final String TS_STRING = "string";
    static final String TS_NUMBER = "number";
    static final Set<String> MEMBER_ANNOTATIONS = Set.of(
        "io/micronaut/context/annotation/NonBinding", "io/micronaut/context/annotation/AliasFor",
        "io/micronaut/context/annotation/Aliases", "jakarta/enterprise/util/Nonbinding",
        "jakarta/validation/OverridesAttribute", "jakarta/validation/OverridesAttribute$List",
        "io/micronaut/context/annotation/AnnotationExpressionContext"
    );

    /** The JDK types that have a declaration in the helper module, with the number of type arguments each takes. */
    static final Map<String, HelperType> HELPER_TYPES = Map.ofEntries(
        Map.entry("java.lang.Class", new HelperType("JavaClass", 1)),
        Map.entry("java.lang.Iterable", new HelperType("JavaIterable", 1)),
        Map.entry(COLLECTION_TYPE, new HelperType("JavaCollection", 1)),
        Map.entry(LIST_TYPE, new HelperType("JavaList", 1)),
        Map.entry(SET_TYPE, new HelperType("JavaSet", 1)),
        Map.entry(MAP_TYPE, new HelperType("JavaMap", 2)),
        Map.entry("java.util.Optional", new HelperType("JavaOptional", 1)),
        Map.entry("java.util.concurrent.CompletionStage", new HelperType("JavaFuture", 1)),
        Map.entry("java.util.concurrent.CompletableFuture", new HelperType("JavaFuture", 1)),
        Map.entry(PUBLISHER, new HelperType("JavaPublisher", 1)),
        // Reactor: the members of the two are kept from JavaScript, which awaits a Mono and iterates a Flux
        Map.entry("reactor.core.publisher.Mono", new HelperType("JavaSinglePublisher", 1)),
        Map.entry("reactor.core.publisher.Flux", new HelperType("JavaPublisher", 1))
    );

    /** The collections of the JDK whose helper type a class that implements one extends. */
    static final Set<String> COLLECTIONS = Set.of("java.lang.Iterable", COLLECTION_TYPE, LIST_TYPE, SET_TYPE, MAP_TYPE);
    // what a method returns that what implements it may return as the collection of TypeScript
    static final Set<String> COLLECTION_RETURNS = Set.of(LIST_TYPE, COLLECTION_TYPE, SET_TYPE, MAP_TYPE);
    // what a method returns that an async method may implement: Java is handed a stage or a publisher of the promise
    static final Set<String> FUTURE_RETURNS = Set.of("java.util.concurrent.CompletionStage", "java.util.concurrent.CompletableFuture");
    static final String FUTURE_OF = "JavaFuture<";

    static final String FUNCTION = "java.util.function.Function";

    /**
     * The functional interfaces of the JDK as functions: the type arguments that are the parameters, then what the
     * function returns, a type argument or a type.
     */
    static final Map<String, String> JDK_FUNCTIONS = Map.ofEntries(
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

    static final Map<String, String> SIMPLE_TYPES = Map.ofEntries(
        Map.entry("java.lang.String", TS_STRING),
        Map.entry("java.lang.CharSequence", TS_STRING),
        Map.entry("java.lang.Character", TS_STRING),
        Map.entry("java.lang.Boolean", "boolean"),
        Map.entry("java.lang.Byte", "int"),
        Map.entry("java.lang.Short", "int"),
        Map.entry("java.lang.Integer", "int"),
        Map.entry("java.lang.Long", "long"),
        Map.entry("java.lang.Float", TS_NUMBER),
        Map.entry("java.lang.Double", TS_NUMBER),
        Map.entry("java.lang.Number", TS_NUMBER),
        Map.entry("java.lang.Void", "void"),
        Map.entry(OBJECT, ANY)
    );

    private static final String FUNCTIONAL_INTERFACE = "Ljava/lang/FunctionalInterface;";
    private static final Set<String> MAPS = Set.of(
        MAP_TYPE, "java.util.HashMap", "java.util.LinkedHashMap", "java.util.SortedMap", "java.util.NavigableMap",
        "java.util.TreeMap", "java.util.concurrent.ConcurrentMap", "java.util.concurrent.ConcurrentHashMap"
    );
    private static final Set<String> RESERVED = Set.of(
        "arguments", "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete",
        "do", "else", "enum", "eval", "export", "extends", "false", "finally", "for", "function", "if", "implements",
        "import", "in", "instanceof", "interface", "let", "new", "null", "package", "private", "protected", "public",
        "return", "static", "super", "switch", "this", "throw", "true", "try", "typeof", "var", "void", "while",
        "with", "yield"
    );

    private final Map<String, ClassModel> classes;
    private final Map<String, ClassModel> hidden;
    private final Map<String, Map<String, String>> documentation;
    private final Map<String, Boolean> functional = new HashMap<>();
    // whether an interface has the type a TypeScript class implements in place of it, Interface.Required
    private final Map<String, Boolean> required = new HashMap<>();
    // the functional interfaces a function is offered for, with the type their method returns
    private final Map<String, JavaApiTypings.FunctionType> functions = new TreeMap<>();
    private final Set<String> leftOut = new TreeSet<>();
    private final Set<String> narrowed = new TreeSet<>();
    // the class files of the JDK read for what they declare, not to be declared themselves
    private final Map<String, Optional<ClassModel>> jdkModels = new HashMap<>();
    private @Nullable Set<String> helperSupertypes;
    private int members;

    JavaApiModel(Map<String, ClassModel> classes, Map<String, ClassModel> hidden, Map<String, Map<String, String>> documentation) {
        this.classes = classes;
        this.hidden = hidden;
        this.documentation = documentation;
    }

    Map<String, ClassModel> classes() {
        return classes;
    }

    @Nullable ClassModel classModel(String name) {
        return classes.get(name);
    }

    // A class that a declared one extends and no source can import, or null if it is not such a class
    @Nullable ClassModel hiddenModel(String name) {
        return hidden.get(name);
    }

    boolean hasClass(String name) {
        return classes.containsKey(name);
    }

    // A class of the JDK as it is on the class path of the build, without declaring it
    @Nullable ClassModel jdkModel(String name) {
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
    // one of them would refuse the type that stands for the Java type, as TypeVariable<Class<T>> would.
    Set<String> helperSupertypes() {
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

    /** Whether GraalJS turns a JavaScript function into this interface: it has a single abstract method. */
    boolean isFunctional(String name) {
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
    boolean isPublic(String name) {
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
            boolean declaredPublic = model.findAttribute(Attributes.innerClasses())
                .map(inner -> inner.classes().stream().anyMatch(info -> info.innerClass().asInternalName().equals(internalName) && info.has(AccessFlag.PUBLIC)))
                .orElse(false);
            if (!declaredPublic) {
                return false;
            }
        }
    }

    ParameterKind kind(Signature signature) {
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

    // The number of parameters of the method of a functional interface, or -1 where it is not known
    int arity(Signature signature) {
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

    /**
     * Whether an interface has the type a TypeScript class implements in place of it: the interface, or one it
     * extends, gives a method a body, or a method without one returns a collection, a class, an interface that has the type,
     * a functional interface, a future or a publisher of one result, for any of which what implements the method may
     * return something else than what Java declares.
     */
    boolean hasRequired(String name) {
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
                    has = COLLECTION_RETURNS.contains(returned) || CLASS_TYPE.equals(returned) || hasRequiredType(returned) || kind(result) == ParameterKind.FUNCTIONAL || kind(result) == ParameterKind.FUNCTION
                        || FUTURE_RETURNS.contains(returned) || PUBLISHER.equals(returned) && isMarked(method, SINGLE_RESULT);
                }
            }
            for (Iterator<Signature.ClassTypeSig> supertypes = supertypes(model).iterator(); !has && supertypes.hasNext();) {
                has = hasRequired(binaryName(supertypes.next()));
            }
        }
        required.put(name, has);
        return has;
    }

    // Whether a type is a Java interface of its own declaration, not a value of TypeScript, with a Required type
    boolean hasRequiredType(String name) {
        return !SIMPLE_TYPES.containsKey(name) && !HELPER_TYPES.containsKey(name) && hasRequired(name);
    }

    // The name of the Required type of an interface: Required$ where the interface has a nested type named Required
    String requiredName(String name) {
        return classes.containsKey(name + "$" + JavaApiTypings.REQUIRED) ? JavaApiTypings.REQUIRED_RENAMED : JavaApiTypings.REQUIRED;
    }

    // The instance methods an interface or one it extends gives a body, a bridge the compiler wrote included
    void implementedBy(ClassModel model, Set<String> visited, Set<String> implemented) {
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

    /** Whether one inherited signature overrides another: it returns a subtype, or is declared by a subtype. */
    boolean isMoreSpecific(Member candidate, Member existing) {
        String candidateReturn = candidate.returnClass();
        String existingReturn = existing.returnClass();
        if (candidateReturn != null && existingReturn != null && !candidateReturn.equals(existingReturn)) {
            return isSubtype(candidateReturn, existingReturn, new TreeSet<>());
        }
        return !candidate.declaringType().equals(existing.declaringType())
            && isSubtype(candidate.declaringType(), existing.declaringType(), new TreeSet<>());
    }

    // The members in their order, but for an overload that takes subtypes of what another takes, which comes before it: the
    // compiler takes the first that fits, and Java the most specific. A map counts as a supertype of a class and of a
    // collection, see fitsMap.
    List<Member> mostSpecificFirst(Collection<Member> members) {
        List<Member> ordered = new ArrayList<>(members.size());
        for (Member member : members) {
            int place = 0;
            while (place < ordered.size() && !takesSubtypes(member, ordered.get(place))) {
                place++;
            }
            ordered.add(place, member);
        }
        return ordered;
    }

    private boolean takesSubtypes(Member member, Member other) {
        if (member.isStatic() != other.isStatic() || !member.name().equals(other.name()) || member.overrideKey().equals(other.overrideKey())) {
            return false;
        }
        List<ClassDesc> types = member.erasedParameters();
        List<ClassDesc> otherTypes = other.erasedParameters();
        List<String> declared = JavaOverloads.typesOf(member.parameters());
        if (types.size() != otherTypes.size() || declared.size() != types.size()) {
            return false;
        }
        for (int i = 0; i < types.size(); i++) {
            // a type that is not declared is any, which would take what is meant for the other
            if (!types.get(i).equals(otherTypes.get(i)) && (declared.get(i).equals(ANY)
                || !isAssignable(types.get(i), otherTypes.get(i)) && !fitsMap(types.get(i), otherTypes.get(i)))) {
                return false;
            }
        }
        return true;
    }

    // Whether what is of one type may be given where Java takes the other, a primitive type where it takes any object
    private boolean isAssignable(ClassDesc type, ClassDesc supertype) {
        if (type.equals(supertype) || supertype.equals(ConstantDescs.CD_Object)) {
            return true;
        }
        if (type.isArray()) {
            return supertype.isArray() && !type.componentType().isPrimitive() && isAssignable(type.componentType(), supertype.componentType());
        }
        return type.isClassOrInterface() && supertype.isClassOrInterface() && extendsType(binaryName(type), binaryName(supertype), new TreeSet<>());
    }

    // Whether the compiler would take what is of the type for the map that the other overload takes: a map may be given as an
    // object, and any object has the shape of one that holds anything, a class and an array too. Neither is a map to Java.
    private boolean fitsMap(ClassDesc type, ClassDesc map) {
        return map.isClassOrInterface() && binaryName(map).equals(MAP_TYPE)
            && (type.isArray() || type.equals(ConstantDescs.CD_Class) || isAssignable(type, ConstantDescs.CD_Collection));
    }

    // As isSubtype, by way of the classes of the JDK as well
    private boolean extendsType(String type, String supertype, Set<String> visited) {
        if (type.equals(supertype)) {
            return true;
        }
        ClassModel found = read(type);
        if (found == null) {
            found = jdkModel(type);
        }
        return found != null && visited.add(type)
            && supertypes(found).stream().anyMatch(next -> extendsType(binaryName(next), supertype, visited));
    }

    // A type of the classpath, public or not
    private @Nullable ClassModel read(String type) {
        ClassModel model = classes.get(type);
        return model == null ? hidden.get(type) : model;
    }

    private static String binaryName(ClassDesc type) {
        String descriptor = type.descriptorString();
        return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
    }

    boolean isSubtype(String type, String supertype, Set<String> visited) {
        if (type.equals(supertype)) {
            return true;
        }
        ClassModel model = read(type);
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

    @Nullable String documentation(String type, String member) {
        Map<String, String> ofType = documentation.get(type.replace('$', '.'));
        return ofType == null ? null : ofType.get(member);
    }

    // The documentation of an overload: by its parameter types, then by their number, then by the name
    @Nullable String documentation(String type, MethodModel method) {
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

    void incrementMembers() {
        members++;
    }

    void addLeftOut(String overload) {
        leftOut.add(overload);
    }

    void addNarrowed(String overload) {
        narrowed.add(overload);
    }

    void putFunction(String name, JavaApiTypings.FunctionType functionType) {
        functions.put(name, functionType);
    }

    JavaApiTypings.Result toResult(Map<String, String> files, int packageCount) {
        return new JavaApiTypings.Result(files, packageCount, classes.size(), members, List.copyOf(leftOut), List.copyOf(narrowed), Map.copyOf(functions));
    }

    static String packageOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(0, dot);
    }

    static boolean hasAnnotation(ClassModel model, String descriptor) {
        return Stream.concat(
            model.findAttribute(Attributes.runtimeVisibleAnnotations()).stream().flatMap(a -> a.annotations().stream()),
            model.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream().flatMap(a -> a.annotations().stream())
        ).anyMatch(annotation -> annotation.className().stringValue().equals(descriptor));
    }

    static boolean isAnnotation(ClassModel model) {
        return model.flags().has(AccessFlag.ANNOTATION);
    }

    static List<Signature.TypeParam> typeParametersOf(ClassModel model) {
        return classSignature(model).map(ClassSignature::typeParameters).orElse(List.of());
    }

    static Optional<ClassSignature> classSignature(ClassModel model) {
        return model.findAttribute(Attributes.signature()).map(attribute -> attribute.asClassSignature());
    }

    static List<Signature.ClassTypeSig> supertypes(ClassModel model) {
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

    static MethodSignature signature(MethodModel method) {
        return method.findAttribute(Attributes.signature())
            .map(attribute -> attribute.asMethodSignature())
            .orElseGet(() -> MethodSignature.of(method.methodTypeSymbol()));
    }

    // What a method overrides by: its name and the erased types of its parameters
    static String overrideKey(MethodModel method) {
        String descriptor = method.methodTypeSymbol().descriptorString();
        return method.methodName().stringValue() + descriptor.substring(0, descriptor.indexOf(')') + 1);
    }

    static String binaryName(Signature.ClassTypeSig type) {
        return type.outerType()
            .map(outer -> binaryName(outer) + "$" + type.className())
            .orElseGet(() -> type.className().replace('/', '.'));
    }

    static String erasure(ClassDesc type) {
        if (type.isPrimitive()) {
            return type.displayName();
        }
        String descriptor = type.descriptorString();
        return type.isArray() ? descriptor.replace('/', '.') : descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
    }

    // Whether TypeScript can write a name of a class file as it is. Kotlin gives names that Java cannot write either to
    // what Java is not to use: -deprecated_url, or the class -Util
    static boolean isIdentifier(String name) {
        // $ and _ are the only ones of the characters Java takes beside those of Unicode that TypeScript takes too
        return !name.isEmpty() && (Character.isUnicodeIdentifierStart(name.codePointAt(0)) || name.charAt(0) == '$' || name.charAt(0) == '_')
            && name.codePoints().allMatch(point -> point == '$' || Character.isUnicodeIdentifierPart(point) && !Character.isIdentifierIgnorable(point));
    }

    // How a member of a class is declared: a name that is no identifier is written in quotes
    static String memberName(String name) {
        return isIdentifier(name) ? name : '"' + name.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    static String parameterName(String name) {
        return RESERVED.contains(name) ? name + "_" : name;
    }

    // Whether a class has a constructor others may call: Optional has none
    static boolean canBeCreated(ClassModel model) {
        return model.methods().stream().anyMatch(method -> method.methodName().equalsString("<init>") && method.flags().has(AccessFlag.PUBLIC));
    }

    static boolean isBlocking(MethodModel method) {
        return isMarked(method, BLOCKING);
    }

    static boolean isMarked(MethodModel method, String descriptor) {
        return method.findAttribute(Attributes.runtimeVisibleAnnotations()).stream().flatMap(a -> a.annotations().stream())
            .anyMatch(annotation -> annotation.className().stringValue().equals(descriptor));
    }

    record HelperType(String name, int typeArguments) {
    }

    // What GraalJS can turn a JavaScript function into, in the order it prefers them
    enum ParameterKind {
        MAP, FUNCTION, FUNCTIONAL, OTHER
    }

    // One overload: what distinguishes it, where it was declared and what it returns.
    record Member(String declaringType, String name, boolean isStatic, String typeParameters, String parameters, String returns,
                  @Nullable String returnClass, @Nullable String documentation, boolean blocking, boolean isAbstract, String overrideKey,
                  boolean isProtected, @Nullable String alsoReturned) {
        // What a method marked as giving one result returns is awaited, whatever kind of publisher it declares
        Member single() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, SINGLE_PUBLISHER_OF + returns.substring(PUBLISHER_OF.length()),
                returnClass, documentation, blocking, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        // What a class that implements the method may return: an array where Java returns a list or a collection, a Set
        // or a Map of JavaScript where it returns one, which the generated type copies, and what implements the
        // Required type of an interface where Java returns the interface, whose default methods Java calls, and a
        // function where Java returns a functional interface, which the run time makes the interface of. Where Java
        // returns a future or a publisher of one result, the method may be async
        Member implementable() {
            String own = alsoReturned != null ? alsoReturned : returnClass == null || !returns.endsWith(">") ? null : switch (returnClass) {
                case LIST_TYPE, COLLECTION_TYPE -> returns.startsWith("JavaList<") || returns.startsWith("JavaCollection<")
                    ? elementArray(returns.substring(returns.indexOf('<') + 1, returns.length() - 1)) : null;
                case SET_TYPE -> returns.startsWith("JavaSet<") ? "Set<" + returns.substring(returns.indexOf('<') + 1) : null;
                case MAP_TYPE -> returns.startsWith("JavaMap<") ? "Map<" + returns.substring(returns.indexOf('<') + 1) : null;
                default -> null;
            };
            String promised = promised();
            return own == null && promised == null ? this : new Member(declaringType, name, isStatic, typeParameters, parameters,
                returns + (own == null ? "" : " | " + own) + (promised == null ? "" : " | " + promised), returnClass, documentation,
                blocking, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        // The promise an async method returns, or null if the run time does not make one what Java declares. PromiseLike
        // is a type no Java package has, where a package such as Netty's declares a Promise of its own
        private @Nullable String promised() {
            String declared = returns.endsWith(OR_NULL) ? returns.substring(0, returns.length() - OR_NULL.length()) : returns;
            if (returnClass == null || !declared.endsWith(">")) {
                return null;
            }
            if (FUTURE_RETURNS.contains(returnClass) && declared.startsWith(FUTURE_OF)) {
                return "PromiseLike<" + declared.substring(FUTURE_OF.length());
            }
            if (returnClass.equals(PUBLISHER) && declared.startsWith(SINGLE_PUBLISHER_OF)) {
                String item = declared.substring(SINGLE_PUBLISHER_OF.length(), declared.length() - 1);
                // a promise of null is a publisher that completes without an item
                return "PromiseLike<" + (item.equals(ANY) || item.endsWith(OR_NULL) ? item : item + OR_NULL) + ">";
            }
            return null;
        }

        private static String elementArray(String element) {
            return (element.contains(" | ") || element.contains("=>") ? "(" + element + ")" : element) + "[]";
        }

        // What a method returns without the null it may return, where it overrides one that does not
        Member notNull() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, returns.substring(0, returns.length() - OR_NULL.length()),
                returnClass, documentation, blocking, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        // Whether what the method returns names one of its own type parameters
        boolean returnsTypeParameter() {
            return !typeParameters.isEmpty() && JavaOverloads.split(typeParameters.substring(1, typeParameters.length() - 1)).stream()
                .anyMatch(parameter -> names(returns, parameter.strip().split(" ", 2)[0]));
        }

        private static boolean names(String type, String variable) {
            return Pattern.compile("(?<![\\w$.])" + Pattern.quote(variable) + "(?![\\w$])").matcher(type).find();
        }

        Member notBlocking() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, returns, returnClass, documentation, false, isAbstract, overrideKey, isProtected, alsoReturned);
        }

        Member asPublic() {
            return new Member(declaringType, name, isStatic, typeParameters, parameters, returns, returnClass, documentation, blocking, isAbstract, overrideKey, false, alsoReturned);
        }

        // The types of the parameters without their type arguments, which the key it overrides by names
        List<ClassDesc> erasedParameters() {
            return MethodTypeDesc.ofDescriptor(overrideKey.substring(overrideKey.indexOf('(')) + "V").parameterList();
        }

        String key() {
            return (isStatic ? "static " : "") + name + "(" + JavaOverloads.types(parameters) + ")";
        }

        String render() {
            // A Java method may be called constructor, which TypeScript only takes for a method as a computed name
            String declared = name.equals("constructor") ? "[\"constructor\"]" : memberName(name);
            // A blocking method is awaited: given to a TypeScript class, the object runs it off the event loop
            return (isProtected ? "protected " : "") + (isStatic ? "static " : "") + declared + typeParameters + "(" + parameters + "): "
                + (blocking ? "Promise<" + returns + ">" : returns) + ";";
        }
    }

    // The type variables that are in scope, with what each is written as.
    record Scope(Map<String, String> variables) {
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
}
