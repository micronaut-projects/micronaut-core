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

import io.micronaut.aop.Around;
import io.micronaut.context.annotation.Bean;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.python.processing.element.PythonClassElement;
import io.micronaut.python.processing.element.PythonMethodElement;
import io.micronaut.python.processing.staticcompile.StaticCompilationPlan;
import io.micronaut.python.processing.staticcompile.StaticBodyGenerator;
import io.micronaut.python.processing.staticcompile.Ir;
import io.micronaut.python.processing.element.AbstractPythonClassElement;
import io.micronaut.core.util.StringUtils;
import io.micronaut.python.processing.element.PythonScriptElement;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static io.micronaut.polyglot.processing.JavaSignatures.erasedType;
import static io.micronaut.python.processing.PythonStubGenerator.AS_POLYGLOT_VALUE;
import static io.micronaut.python.processing.PythonStubGenerator.PYTHON_CONTEXT_RUNTIME;
import static io.micronaut.python.processing.PythonStubGenerator.FROM_POLYGLOT_VALUE;
import static io.micronaut.python.processing.PythonStubGenerator.POLYGLOT_VALUE;
import static io.micronaut.python.processing.PythonStubGenerator.PYTHON_ASYNCIO_RUNTIME;
import static io.micronaut.python.processing.PythonStubGenerator.PYTHON_CONVERSION;
import static io.micronaut.python.processing.PythonStubGenerator.PYTHON_INVOCATION;
import static io.micronaut.python.processing.PythonStubGenerator.WITH_VARARGS;
import static io.micronaut.python.processing.PythonStubGenerator.addReferencedPythonClassReferenceFields;
import static io.micronaut.python.processing.PythonStubGenerator.convertedElementPublisher;
import static io.micronaut.python.processing.PythonStubGenerator.returnConvertedValue;
import static io.micronaut.python.processing.PythonStubGenerator.PUBLISHER;
import static io.micronaut.python.processing.PythonStubGenerator.isAsyncGeneratorPythonMethod;
import static io.micronaut.python.processing.PythonStubGenerator.isAsyncPythonMethod;
import static io.micronaut.python.processing.PythonStubGenerator.pythonClassReference;
import static io.micronaut.python.processing.PythonStubGenerator.pythonClassAnnotation;
import static io.micronaut.python.processing.PythonStubGenerator.pythonClassReferenceField;
import static io.micronaut.python.processing.PythonStubGenerator.propertyType;
import static io.micronaut.python.processing.PythonStubGenerator.spreadsJavaVarargs;
import static io.micronaut.python.processing.PythonStubGenerator.spreadsVarargs;

final class PythonPooledStubGenerator {
    /**
     * The option naming the dependencies whose pooling cost this compilation already accepts, or
     * {@code false} to report none of them. Camel case in the tail because javac accepts only a
     * dot-separated sequence of identifiers as the key of a {@code -A} option. Under the prefix of
     * {@code PythonPoolConfiguration}, which declares it, so the configuration validation of an
     * application that sets it in its own configuration knows the property.
     */
    static final String IGNORE_OPTION = "micronaut.python.pool.ignoreDependencies";
    /** The name {@link #IGNORE_OPTION} was released under (5.2.11), still read when it is not set. */
    static final String LEGACY_IGNORE_OPTION = "micronaut.python.pooled.ignoreDependencies";

    private static final ClassTypeDef POLYGLOT_CONTEXT = ClassTypeDef.of("org.graalvm.polyglot.Context");
    private static final String CONTEXT_POOLED = "io.micronaut.context.python.scope.ContextPooled";
    private static final ClassTypeDef POOLED_INSTANCE = ClassTypeDef.of("io.micronaut.context.python.PythonPooledInstance");
    /** The entry points a pooled bean that owns its per-context values is generated against. */
    private static final ClassTypeDef PYTHON_POOLED_RUNTIME = ClassTypeDef.of("io.micronaut.context.python.PythonPooledRuntime");
    private static final String POOLED_INSTANCE_FIELD = "graalpyPooledInstance";
    private static final String FROM_POOLED_VALUE_FACTORY = "fromPooledValueFactory";
    private static final String NO_SUPER_VALUE_METHOD = "graalpyNoSuperValue";
    private static final TypeDef VALUE_FACTORY = TypeDef.parameterized(
        ClassTypeDef.of("java.util.function.Function"), POLYGLOT_CONTEXT, POLYGLOT_VALUE);
    private static final String REPORTED_POOLED_DEPENDENCIES = "micronaut.python.reported-pooled-dependencies";

    /** The marker for "report nothing", which {@code false} selects. */
    private static final String ALL = "*";

    /** The supertypes of every array type. */
    private static final Set<String> ARRAY_SUPERTYPES = Set.of(
        Object.class.getName(), Cloneable.class.getName(), Serializable.class.getName());

    /**
     * Warns about a pooled type whose Python dependency is pinned to a single context.
     *
     * <p>A pooled type exists once per context, so it gains from holding only references that
     * can exist in whichever context serves a call. A singleton Python bean cannot: it is one
     * instance living in one context, and a pooled instance elsewhere holding a reference to it
     * puts that context's work back through the owning one. That is the cost pooling is there
     * to avoid, and nothing else reports it -- the application runs, and is only slower under
     * concurrency, by more the more contexts there are.
     *
     * <p>A dependency that is not a Python type is unrestricted: a Java bean has no context
     * affinity and no interpreter lock to contend for, so a pooled type may hold as many as it
     * likes.
     *
     * <p>This is a warning rather than an error on purpose. The shape already exists and works:
     * a route module is pooled and commonly injects singleton services, so rejecting it would
     * break code that compiles today for the sake of a performance characteristic. The warning
     * names the cost and leaves the choice.
     *
     * @param context The visitor context, for reporting
     * @param element The pooled Python type
     * @param dependencies Its injected dependencies
     */
    private static void warnAboutContextBoundDependencies(VisitorContext context,
                                                          ClassElement element,
                                                          List<? extends TypedElement> dependencies) {
        Set<String> ignored = ignoredPooledDependencies(context);
        if (ignored.contains(ALL)) {
            return;
        }
        for (TypedElement dependency : dependencies) {
            ClassElement dependencyType = dependency.getGenericType();
            if (!isPythonType(dependencyType) || dependencyType.hasStereotype(CONTEXT_POOLED)) {
                continue;
            }
            if (ignored.contains(dependencyType.getSimpleName()) || ignored.contains(dependencyType.getName())) {
                continue;
            }
            if (dependencyType.hasStereotype(AnnotationUtil.SINGLETON)) {
                if (!alreadyReported(context, element, dependency)) {
                    context.warn("The pooled type [" + element.getSimpleName() + "] depends on the singleton Python bean ["
                        + dependencyType.getSimpleName() + "] through [" + dependency.getName() + "]. A pooled type exists "
                        + "once per context and a singleton Python bean exists once in one context, so calls through this "
                        + "dependency run in that one context however many the pool has, and the gain from pooling is lost "
                        + "for them. Make [" + dependencyType.getSimpleName() + "] pooled as well, or give it a scope that "
                        + "allows an instance per context. A dependency on a Java type has no such cost.", element);
                }
            }
        }
    }

    /**
     * The dependencies this compilation does not want reported.
     *
     * <p>The warning names a cost, not a fault, and the shape it names is sometimes the one the
     * application wants: a bean that is reached once per request rather than per row, or one whose
     * work is a Java call anyway, loses little by living in a single context. Until this option
     * existed there was no way to say so, and a warning that cannot be acted on or silenced is one
     * that gets ignored wholesale -- including the pairing that does matter.
     *
     * <p>Read from {@code -A}{@value #IGNORE_OPTION}{@code =...}, a comma-separated list of the
     * dependency types to leave unreported, by simple or qualified name. The value {@code false}
     * turns the warning off altogether. Following {@code PythonReflectionGate}, the same name is
     * accepted as a system property of the compiler JVM, so a build that cannot pass {@code -A}
     * options has a way in. The name it was released under, {@value #LEGACY_IGNORE_OPTION}, is read
     * the same ways when the current one is not set.
     *
     * @param context The visitor context
     * @return The dependency names to skip, or a set containing {@link #ALL}
     */
    private static Set<String> ignoredPooledDependencies(VisitorContext context) {
        String value = ignoreOptionValue(context, IGNORE_OPTION);
        if (StringUtils.isEmpty(value)) {
            value = ignoreOptionValue(context, LEGACY_IGNORE_OPTION);
        }
        if (StringUtils.isEmpty(value)) {
            return Set.of();
        }
        if (StringUtils.FALSE.equalsIgnoreCase(value.trim())) {
            return Set.of(ALL);
        }
        Set<String> names = new HashSet<>();
        for (String name : value.split(",")) {
            String trimmed = name.trim();
            if (!trimmed.isEmpty()) {
                names.add(trimmed);
            }
        }
        return names;
    }

    private static @Nullable String ignoreOptionValue(VisitorContext context, String option) {
        String value = context.getOptions().get(option);
        return StringUtils.isEmpty(value) ? System.getProperty(option) : value;
    }

    /**
     * Whether this pairing has already been reported during this compilation.
     *
     * <p>Main and test sources are processed in separate rounds that visit the same modules, so
     * without this every warning is emitted twice. Recorded on the visitor context rather than in
     * static state, so the set belongs to the compilation and cannot outlive it in a daemon.
     *
     * @param context The visitor context
     * @param element The pooled type
     * @param dependency The dependency warned about
     * @return Whether the pairing was reported before this call
     */
    @SuppressWarnings("unchecked")
    private static boolean alreadyReported(VisitorContext context, ClassElement element, TypedElement dependency) {
        Set<String> reported = context.get(REPORTED_POOLED_DEPENDENCIES, Set.class)
            .map(set -> (Set<String>) set)
            .orElse(null);
        if (reported == null) {
            reported = ConcurrentHashMap.newKeySet();
            context.put(REPORTED_POOLED_DEPENDENCIES, reported);
        }
        return !reported.add(element.getName() + " -> " + dependency.getName());
    }

    /**
     * A module's injected members.
     *
     * <p>Queried as members rather than through {@code ALL_FIELDS}, which returns none of them:
     * a module-level {@code Annotated[T, Inject]} is the shape {@code PythonScriptElement} looks
     * for when it decides the module is a bean, so this asks the same way.
     *
     * @param scriptElement The module
     * @return Its injected members, those of them that have a type
     */
    private static List<TypedElement> injectedMembers(PythonScriptElement scriptElement) {
        return scriptElement.getEnclosedElements(ElementQuery.of(MemberElement.class))
            .stream()
            .filter(member -> member.hasStereotype(AnnotationUtil.INJECT))
            .filter(TypedElement.class::isInstance)
            .map(TypedElement.class::cast)
            .toList();
    }

    /**
     * Whether a type has a Python implementation, and so belongs to a context.
     *
     * <p>Being declared in Python is not enough. A {@code Protocol} or an otherwise abstract
     * Python type -- a Micronaut Data repository, a bean mapper, any introduction interface -- is
     * implemented by generated Java. It has no Python instance, so no context it lives in and no
     * interpreter lock to contend for, and warning about one would be noise. It also cannot be
     * pooled: a pooled type is instantiated once per context, and a {@code Protocol} refuses
     * instantiation outright.
     *
     * @param type The type
     * @return Whether it is a Python type with a Python implementation
     */
    private static boolean isPythonType(ClassElement type) {
        if (!(type instanceof AbstractPythonClassElement) && !(type instanceof PythonScriptElement)) {
            return false;
        }
        return !type.isInterface() && !type.isAbstract();
    }

    /**
     * The method of the pooled class, or of a Python class it extends, that a call of a method of a Java
     * interface it implements runs: one of the name that takes as many positional arguments, counting
     * parameters with a default and {@code *args}. The elements of a Java varargs method are spread into a
     * method declaring {@code *args}, so a call of {@code join(String prefix, String... parts)} supplies any
     * number of arguments from one on, and {@code def join(self, prefix, first, second, *rest)} implements it:
     * a call too short for it raises Python's missing-argument error, as a Python call does.
     *
     * @param element         The pooled class
     * @param interfaceMethod The method of the interface
     * @return The Python method, or {@code null} when none implements it
     */
    private static @Nullable MethodElement pythonImplementation(AbstractPythonClassElement element, MethodElement interfaceMethod) {
        int arity = interfaceMethod.getParameters().length;
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().named(interfaceMethod.getName()))) {
            if (!(method.getDeclaringType() instanceof AbstractPythonClassElement)) {
                continue;
            }
            ParameterElement[] parameters = method.getParameters();
            boolean varargs = method instanceof PythonMethodElement pythonMethod && pythonMethod.isVarArgs();
            int positional = varargs ? parameters.length - 1 : parameters.length;
            int required = 0;
            for (int i = 0; i < positional; i++) {
                if (!parameters[i].hasDefault()) {
                    required++;
                }
            }
            if (varargs && interfaceMethod.isVarArgs() || required <= arity && (varargs || arity <= positional)) {
                return method;
            }
        }
        return null;
    }

    /**
     * The erased type of a parameter or the return type of a bridge, as javac erases it: a {@code T[]} is an
     * array of the erasure of {@code T}, not the erasure of {@code T} alone, so {@code <T> send(T[])} is
     * overridden by {@code send(Object[])} and {@code <T> T[] copy(T[])} by {@code Object[] copy(Object[])}.
     */
    private static TypeDef erasedBridgeType(ClassElement type) {
        TypeDef erased = erasedType(type);
        if (type instanceof GenericPlaceholderElement && type.isArray() && !(erased instanceof TypeDef.Array)) {
            return erased.array(type.getArrayDimensions());
        }
        return erased;
    }

    /**
     * Whether a method of an interface is one of the public methods of {@code Object}, which every class
     * implements ({@code Comparator.equals(Object)}).
     */
    private static boolean isObjectMethod(MethodElement method) {
        ParameterElement[] parameters = method.getParameters();
        return switch (method.getName()) {
            // the name of an Object[] is java.lang.Object too: only equals(Object) is Object's
            case "equals" -> parameters.length == 1 && !parameters[0].getType().isArray()
                && Object.class.getName().equals(parameters[0].getType().getName());
            case "hashCode", "toString" -> parameters.length == 0;
            default -> false;
        };
    }

    /**
     * Whether another Java interface of the class gives an abstract method of the given one a default body that
     * overrides it, which Java inherits in its place ({@code interface Child extends Parent { default greet() }}).
     * As in Java, the default overrides the abstract method when the interface declaring the default extends the
     * one declaring the abstract method, whichever interfaces of the class they are reached through: a class of
     * {@code Alias extends Parent} and {@code Child} inherits the default too. The signatures are compared as the
     * type arguments the class gives each interface resolve them, as Java compares them: a class of
     * {@code Alias extends Parent<String>} and {@code Defaults<String> extends Parent<T>} inherits the default
     * {@code accept(T)} for the {@code accept(String)} of {@code Alias}.
     *
     * @param element The pooled class
     * @param anInterface The interface of the class declaring or inheriting the abstract method
     * @param method The abstract method, as the interface declares it
     * @param resolved The abstract method, as the type arguments the class gives the interface resolve it
     */
    private static boolean hasInheritedDefault(ClassElement element, ClassElement anInterface, MethodElement method, MethodElement resolved) {
        List<JavaSignature> signatures = List.of(JavaSignature.of(method), JavaSignature.of(resolved));
        String declaringType = method.getDeclaringType().getName();
        for (ClassElement other : element.getInterfaces()) {
            if (other.getName().equals(anInterface.getName())) {
                continue;
            }
            List<MethodElement> rawCandidates = other.getRawClassElement().getMethods();
            List<MethodElement> resolvedCandidates = other.getMethods();
            for (int i = 0; i < rawCandidates.size(); i++) {
                MethodElement candidate = rawCandidates.get(i);
                ClassElement candidateType = candidate.getDeclaringType();
                if (!candidate.isAbstract() && !candidate.isStatic() && !candidate.isPrivate()
                    && !candidateType.getName().equals(declaringType) && candidateType.isAssignable(declaringType)
                    && (signatures.contains(JavaSignature.of(candidate))
                    || signatures.contains(JavaSignature.of(PythonStubGenerator.resolvedInterfaceMethod(candidate, resolvedCandidates, i))))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a method of an interface returns a narrower type than another of the same signature, so that
     * a bridge returning it overrides both.
     */
    private static boolean narrowerReturnType(MethodElement candidate, MethodElement existing) {
        ClassElement candidateType = interfaceBridgeReturnType(candidate);
        ClassElement existingType = interfaceBridgeReturnType(existing);
        // the name of an array type is that of its component (Object and Object[] are both java.lang.Object),
        // so the dimensions are compared too
        boolean same = candidateType.getName().equals(existingType.getName())
            && candidateType.getArrayDimensions() == existingType.getArrayDimensions();
        return !same && returnTypeAssignable(candidateType, existingType);
    }

    /**
     * Whether a value of one return type is a value of another, arrays included: an {@code Object[]} is an
     * {@code Object}, a {@code String[]} an {@code Object[]} and an {@code Object[][]} an {@code Object[]}, but
     * an {@code Object} is not an {@code Object[]}.
     */
    private static boolean returnTypeAssignable(ClassElement type, ClassElement to) {
        int dimensions = type.getArrayDimensions();
        int toDimensions = to.getArrayDimensions();
        if (dimensions == 0 && toDimensions == 0) {
            return type.isAssignable(to);
        }
        if (dimensions < toDimensions) {
            return false;
        }
        ClassElement component = type;
        while (component.isArray()) {
            component = component.fromArray();
        }
        ClassElement toComponent = to;
        while (toComponent.isArray()) {
            toComponent = toComponent.fromArray();
        }
        if (dimensions > toDimensions) {
            // what an array is beyond the dimensions of the other: an Object, Cloneable or Serializable
            return ARRAY_SUPERTYPES.contains(toComponent.getName());
        }
        return !component.isPrimitive() && !toComponent.isPrimitive() && component.isAssignable(toComponent)
            || component.isPrimitive() && component.getName().equals(toComponent.getName());
    }

    /**
     * The return type of the bridge of a method of a Java interface: its generic return type, with a type
     * variable the interface's type arguments resolve (the T of a {@code Supplier[str]}) resolved.
     */
    private static ClassElement interfaceBridgeReturnType(MethodElement interfaceMethod) {
        ClassElement genericReturnType = interfaceMethod.getGenericReturnType();
        return genericReturnType instanceof GenericPlaceholderElement placeholder
            ? placeholder.getResolved().map(resolved -> withUseSiteDimensions(placeholder, resolved)).orElse(genericReturnType)
            : genericReturnType;
    }

    /**
     * The type a type variable stands for at a use site: the {@code T[]} of a {@code Source[str]} is a
     * {@code String[]}, and that of a {@code Source<String[]>} a {@code String[][]}; the dimensions of the
     * placeholder count those of the type it resolves to.
     */
    private static ClassElement withUseSiteDimensions(GenericPlaceholderElement placeholder, ClassElement resolved) {
        if (resolved.getArrayDimensions() >= placeholder.getArrayDimensions()) {
            return resolved;
        }
        // built up from the component: an array type made from an array type keeps the dimensions it had
        ClassElement type = resolved;
        while (type.isArray()) {
            type = type.fromArray();
        }
        for (int i = 0; i < placeholder.getArrayDimensions(); i++) {
            type = type.toArray();
        }
        return type;
    }

    private static ExpressionDef convertedToArray(ExpressionDef value, TypeDef.Array arrayType) {
        return PYTHON_CONVERSION.invokeStatic("convertValue", TypeDef.OBJECT, value, ExpressionDef.constant(classLiteralType(arrayType)))
            .cast(arrayType);
    }

    /**
     * The type of the class literal of an array type. Sourcegen writes the literal of an array as its component
     * and one pair of brackets, whatever its dimensions: the literal of a {@code String[][]} is written as an array
     * of the class named {@code java.lang.String[]}.
     */
    private static TypeDef classLiteralType(TypeDef.Array arrayType) {
        if (arrayType.dimensions() == 1) {
            return arrayType;
        }
        String componentName = switch (arrayType.componentType()) {
            case TypeDef.Primitive primitive -> primitive.name();
            case ClassTypeDef classType -> classType.getName();
            default -> arrayType.componentType().toString();
        };
        return ClassTypeDef.of(componentName + "[]".repeat(arrayType.dimensions() - 1)).array();
    }

    /**
     * The parameters of a method typed with the array of type variable the method returns ({@code input} of
     * {@code <T> T[] copy(T[] input)}): the classes of the arrays they are given decide the class of the array
     * to return.
     *
     * @param method The method
     * @param returnType The return type of its bridge
     * @return The indexes of the parameters, empty if the return type is no such array
     */
    private static List<Integer> parametersOfReturnedArrayType(MethodElement method, ClassElement returnType) {
        if (!(returnType instanceof GenericPlaceholderElement returned) || !returned.isArray() || returned.getResolved().isPresent()) {
            return List.of();
        }
        List<Integer> indexes = new ArrayList<>();
        ParameterElement[] parameters = method.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            if (parameters[i].getGenericType() instanceof GenericPlaceholderElement placeholder
                && placeholder.getVariableName().equals(returned.getVariableName())
                && placeholder.getArrayDimensions() == returned.getArrayDimensions()) {
                indexes.add(i);
            }
        }
        return indexes;
    }

    static ClassDef.ClassDefBuilder generatePooledClass(AbstractPythonClassElement element,
                                                        VisitorContext context,
                                                        Map<String, ClassElement> allClasses) {
        String typeName = element.getName();
        var builder = ClassDef.builder(typeName).addModifiers(Modifier.PUBLIC);
        FieldDef pythonClassReference = pythonClassReferenceField("__PYTHON_CLASS_REFERENCE", element);
        builder.addField(pythonClassReference);
        builder.addAnnotation(Vetoed.class);
        builder.addAnnotation(pythonClassAnnotation(element));
        builder.addSuperinterface(ClassTypeDef.of("io.micronaut.context.python.PooledValueCoercible"));

        ClassElement superType = element.getSuperType().orElse(null);
        if (superType instanceof AbstractPythonClassElement) {
            builder.superclass(ClassTypeDef.of(JavaSignatures.javaTypeName(superType)));
        }
        // The Java interfaces of the class, by which the bean is injected and looked up and to which a
        // Java caller casts it. The methods of the class implementing them are bridged below; a default
        // method the class does not override keeps its Java body.
        // Each method of an interface gets a bridge of its own Java signature, as the type arguments of
        // the interface resolve it (each overload of a name and arity too), which runs the Python method
        // implementing it; a Python bridge of the same Java signature is left out.
        // Two interfaces declaring one signature (Object get(), String get()) get one bridge, returning
        // the narrower type, which overrides both.
        Map<JavaSignature, InterfaceBridge> interfaceBridges = new LinkedHashMap<>();
        Set<String> implementedInterfaces = new HashSet<>();
        for (ClassElement anInterface : element.getInterfaces()) {
            // an interface of @Introduction advice alone is implemented by the proxy alone, as in Java; one the
            // class also declares as a base is the class's own, and listed once
            if (element instanceof PythonClassElement pythonClass && pythonClass.isIntroducedOnly(anInterface)
                || !implementedInterfaces.add(anInterface.getName())) {
                continue;
            }
            builder.addSuperinterface(PythonStubGenerator.parameterizedTypeDef(anInterface));
            List<MethodElement> rawMethods = anInterface.getRawClassElement().getMethods();
            List<MethodElement> resolvedMethods = anInterface.getMethods();
            for (int i = 0; i < rawMethods.size(); i++) {
                MethodElement method = rawMethods.get(i);
                // a static or private method of the interface is neither inherited nor implemented: a default
                // method may use a private one
                MethodElement python = method.isStatic() || method.isPrivate() ? null : pythonImplementation(element, method);
                if (python != null) {
                    MethodElement resolved = PythonStubGenerator.resolvedInterfaceMethod(method, resolvedMethods, i);
                    interfaceBridges.merge(JavaSignature.of(resolved), new InterfaceBridge(python, resolved),
                        (existing, candidate) -> narrowerReturnType(candidate.signature(), existing.signature()) ? candidate : existing);
                } else if (method.isAbstract() && !isObjectMethod(method)
                    && !hasInheritedDefault(element, anInterface, method, PythonStubGenerator.resolvedInterfaceMethod(method, resolvedMethods, i))) {
                    // a default method keeps its Java body, as does one a more specific interface of the class
                    // gives a default body; Comparator's equals(Object) is Object's
                    throw new ProcessingException(element, "The pooled class [" + element.getSimpleName() + "] implements the Java interface ["
                        + anInterface.getName() + "] but has no method [" + method.getName() + "] for it.");
                }
            }
        }
        // The stub of a Python superclass is constructed from the Python object it wraps, or creates
        // one itself; this class has no single object to give it (it serves one per context) and
        // overrides asPolyglotValue(), which the inherited bridge methods call. So it is constructed
        // with no value, rather than through a no-argument constructor it may not have (it does not
        // when the inherited __init__ takes arguments) and that would create an object of the
        // superclass nothing uses.
        boolean constructsSuperWithoutValue = superType instanceof AbstractPythonClassElement
            && PythonStubGenerator.hasValueConstructorChain(superType);
        if (constructsSuperWithoutValue) {
            // A null literal, even cast, is generated as a bare null, which the (Value) and the
            // (PythonClassReference) constructors of the superclass stub would both accept.
            builder.addMethod(MethodDef.builder(NO_SUPER_VALUE_METHOD)
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                .returns(POLYGLOT_VALUE)
                .build((aThis, params) -> ExpressionDef.nullValue().returning()));
        }

        Map<String, FieldDef> injectedParameterFields = addInjectedParameterFields(element, builder);
        List<PropertyElement> beanProperties = element.getBeanProperties().stream()
            .filter(property -> !injectedParameterFields.containsKey(property.getName()))
            .toList();
        if (!beanProperties.isEmpty()) {
            throw new ProcessingException(element, "@Pooled does not support introspected bean properties on Python classes.");
        }
        var pythonConstructor = element.getPrimaryConstructor().orElse(null);
        if (pythonConstructor != null) {
            warnAboutContextBoundDependencies(context, element, List.of(pythonConstructor.getParameters()));
        }

        ClassTypeDef thisType = ClassTypeDef.of(typeName);
        ParameterElement[] constructorParameters = pythonConstructor == null
            ? new ParameterElement[0]
            : pythonConstructor.getParameters();
        boolean hasConstructorArguments = constructorParameters.length > 0;

        // Both shapes carry the holder and the factory: with constructor arguments it holds the
        // per-context instances the bean owns, and without them it is null unless the bean is
        // AOP-proxied, when it holds one Python proxy per context. Only what they do with it differs.
        FieldDef pooledInstanceField = pooledInstanceField();
        builder.addField(pooledInstanceField);
        addPooledValueFactory(builder, thisType, pooledInstanceField, typeName, constructsSuperWithoutValue);
        FieldDef pooledInstance = pooledInstanceField;
        if (hasConstructorArguments) {
            // The bean owns its per-context instances, because the pool's cache is keyed by class
            // and two pooled beans of one class can hold different dependencies. The arguments are
            // captured once, at injection, and used to construct in whichever context serves a call.
            MethodDef.MethodDefBuilder ctor = MethodDef.constructor();
            for (ParameterElement parameter : constructorParameters) {
                ctor.addParameter(ParameterDef.builder(parameter.getName(), erasedType(parameter.getGenericType())).build());
            }
            builder.addMethod(ctor.build(((aThis, params) -> constructorBody(constructsSuperWithoutValue, thisType, aThis, aThis.field(pooledInstance).assign(
                POOLED_INSTANCE.instantiate(
                    List.of(
                        pythonClassReference(element, pythonClassReference),
                        aThis,
                        TypeDef.OBJECT.array().instantiate(params)
                    )
                )
            )))));

            builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE)
                .addModifiers(Modifier.PUBLIC)
                .returns(POLYGLOT_VALUE)
                .build(((aThis, params) -> PYTHON_POOLED_RUNTIME
                    .invokeStatic("findPooledInstance", POLYGLOT_VALUE, List.of(aThis.field(pooledInstance))).returning())));

            builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE)
                .addModifiers(Modifier.PUBLIC)
                .addParameter(POLYGLOT_CONTEXT)
                .returns(POLYGLOT_VALUE)
                .build(((aThis, params) -> PYTHON_POOLED_RUNTIME
                    .invokeStatic("findPooledInstance", POLYGLOT_VALUE, List.of(
                        aThis.field(pooledInstance),
                        params.getFirst()
                    )).returning())));

            // A wrapper for a value rather than for injected dependencies. The AOP machinery needs
            // this: a proxy target is a Python object created for one context and handed to Java to
            // be wrapped, and `box` looks for exactly this constructor. The wrapper stands for that
            // object in that context and is not asked for another, which is why the holder may
            // carry no arguments.
            MethodDef.MethodDefBuilder valueCtor = MethodDef.constructor()
                .addModifiers(Modifier.PUBLIC)
                .addParameter(ParameterDef.builder("value", POLYGLOT_VALUE).build());
            builder.addMethod(valueCtor.build(((aThis, params) -> constructorBody(constructsSuperWithoutValue, thisType, aThis, aThis.field(pooledInstance).assign(
                POOLED_INSTANCE.invokeStatic("seeded", POOLED_INSTANCE, List.of(
                    pythonClassReference(element, pythonClassReference),
                    params.getFirst()
                ))
            )))));

            builder.addMethod(MethodDef.builder(FROM_POLYGLOT_VALUE)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addParameter(POLYGLOT_VALUE)
                .returns(thisType)
                .build(((aThis, methodParameters) -> thisType.instantiate(methodParameters.getFirst()).returning())));

        } else {
            // The pool's per-class cache serves this bean, so the holder stays null.
            MethodDef.MethodDefBuilder ctor = MethodDef.constructor();
            builder.addMethod(ctor.build(((aThis, params) -> constructorBody(constructsSuperWithoutValue, thisType, aThis,
                aThis.field(pooledInstance).assign(ExpressionDef.nullValue())))));

            builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE)
                .addModifiers(Modifier.PUBLIC)
                .returns(POLYGLOT_VALUE)
                .build(((aThis, params) -> PYTHON_POOLED_RUNTIME
                    .invokeStatic("findPooledClass", POLYGLOT_VALUE, List.of(
                        aThis.field(pooledInstance),
                        pythonClassReference(element, pythonClassReference)
                    )).returning())));

            builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE)
                .addModifiers(Modifier.PUBLIC)
                .addParameter(POLYGLOT_CONTEXT)
                .returns(POLYGLOT_VALUE)
                .build(((aThis, params) -> PYTHON_POOLED_RUNTIME
                    .invokeStatic("findPooledClass", POLYGLOT_VALUE, List.of(
                        aThis.field(pooledInstance),
                        pythonClassReference(element, pythonClassReference),
                        params.getFirst()
                    )).returning())));

            builder.addMethod(MethodDef.builder(FROM_POLYGLOT_VALUE)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addParameter(POLYGLOT_VALUE)
                .returns(thisType)
                .build(((aThis, methodParameters) -> thisType.instantiate().returning())));
        }

        // The methods inherited from a Python superclass are bridged here too: the bridge of the
        // superclass stub reaches the object through asPolyglotValue(), which releases the context it
        // leased before returning, so the arguments would be converted and the method run in a context
        // no longer leased to the call. The pooled bridge converts and runs both under one lease.
        List<MethodElement> methodsToBridge = element.getEnclosedElements(
            ElementQuery.ALL_METHODS
                .onlyAccessible()
                .onlyInstance()
                .filter(method -> method.getDeclaringType() instanceof AbstractPythonClassElement)
                .annotated(ann -> ann.hasStereotype(Around.class)
                    || ann.hasStereotype(AnnotationUtil.SCOPE)
                    || isDeclaredBeanMethod(ann)
                    || ann.hasStereotype("io.micronaut.context.annotation.Executable"))
        );
        List<MethodElement> pythonMethods = new ArrayList<>(methodsToBridge);
        interfaceBridges.values().forEach(bridge -> pythonMethods.add(bridge.python()));
        addReferencedPythonClassReferenceFields(builder, element, pythonMethods);

        for (InterfaceBridge bridge : interfaceBridges.values()) {
            addBridgeMethodPooledClass(bridge.python(), bridge.signature(), builder, element, allClasses,
                pooledInstanceField, hasConstructorArguments, injectedParameterFields);
        }
        for (MethodElement methodElement : methodsToBridge) {
            if (!interfaceBridges.containsKey(JavaSignature.of(methodElement))) {
                addBridgeMethodPooledClass(methodElement, null, builder, element, allClasses,
                    pooledInstanceField, hasConstructorArguments, injectedParameterFields);
            }
        }

        return builder;
    }

    static ClassDef.ClassDefBuilder generatePooledScript(PythonScriptElement scriptElement,
                                                         VisitorContext context,
                                                         Map<String, ClassElement> allClasses) {
        String typeName = scriptElement.getName();
        var builder = ClassDef.builder(scriptElement.getPackageName() + "." + scriptElement.getSimpleName())
            .addModifiers(Modifier.PUBLIC);
        builder.addAnnotation(Vetoed.class);
        builder.addSuperinterface(ClassTypeDef.of("io.micronaut.context.python.PooledValueCoercible"));

        // A route module is the common pooled type with dependencies, and typically injects
        // services. Those are what the warning is about.
        warnAboutContextBoundDependencies(context, scriptElement, injectedMembers(scriptElement));

        // Null unless the module is AOP-proxied, in which case it holds one Python proxy per
        // context and every bridged call goes through that rather than the pool's module cache.
        FieldDef pooledInstanceField = pooledInstanceField();
        builder.addField(pooledInstanceField);

        MethodDef.MethodDefBuilder ctor = MethodDef.constructor();
        builder.addMethod(ctor.build(((aThis, params) ->
            aThis.field(pooledInstanceField).assign(ExpressionDef.nullValue()))));

        ClassTypeDef thisType = ClassTypeDef.of(typeName);
        String name = scriptElement.getNativeType().name();
        if (name.endsWith(".py")) {
            name = name.substring(0, name.length() - 3);
        }

        String pkg = scriptElement.getPackageName();
        String script = name;

        builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE)
            .addModifiers(Modifier.PUBLIC)
            .returns(POLYGLOT_VALUE)
            .build(((aThis, params) -> PYTHON_POOLED_RUNTIME
                .invokeStatic("findPooledScript", POLYGLOT_VALUE,
                    List.of(aThis.field(pooledInstanceField), ExpressionDef.constant(pkg), ExpressionDef.constant(script)))
                .returning())));

        builder.addMethod(MethodDef.builder(AS_POLYGLOT_VALUE)
            .addModifiers(Modifier.PUBLIC)
            .addParameter(POLYGLOT_CONTEXT)
            .returns(POLYGLOT_VALUE)
            .build(((aThis, params) -> PYTHON_POOLED_RUNTIME
                .invokeStatic("findPooledScript", POLYGLOT_VALUE,
                    List.of(aThis.field(pooledInstanceField), ExpressionDef.constant(pkg), ExpressionDef.constant(script), params.getFirst()))
                .returning())));

        builder.addMethod(MethodDef.builder(FROM_POLYGLOT_VALUE)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addParameter(POLYGLOT_VALUE)
            .returns(thisType)
            .build(((aThis, methodParameters) -> thisType.instantiate().returning())));

        addPooledValueFactory(builder, thisType, pooledInstanceField, typeName, false);

        List<MethodElement> methodsToBridge = scriptElement.getEnclosedElements(
            ElementQuery.ALL_METHODS
                .onlyAccessible()
                .onlyInstance()
                .onlyDeclared()
                .annotated(ann -> ann.hasStereotype(Around.class)
                    || ann.hasStereotype(AnnotationUtil.SCOPE)
                    || isDeclaredBeanMethod(ann)
                    || ann.hasStereotype("io.micronaut.context.annotation.Executable"))
        );
        boolean hasAsyncBridgeMethod = methodsToBridge.stream().anyMatch(PythonStubGenerator::isAsyncPythonMethod);

        Set<String> bridged = new HashSet<>();
        for (MethodElement methodElement : methodsToBridge) {
            addBridgeMethodPooledScript(scriptElement, methodElement, builder, pkg, script, allClasses, context, pooledInstanceField);
            bridged.add(methodElement.getName());
        }
        // the plain functions the plan compiled: static methods, reaching no instance and no context
        PythonStubGenerator.addCompiledModuleFunctions(builder, typeName, bridged, context, PythonStubGenerator.pooledStaticAccess(context));

        List<PropertyElement> beanProperties = scriptElement.getBeanProperties();
        for (PropertyElement beanProperty : beanProperties) {
            if (beanProperty.hasStereotype(AnnotationUtil.INJECT)) {
                FieldDef injected = PythonStubGenerator.injectedField(builder, beanProperty, propertyType(beanProperty));
                addSetterScriptPooled(beanProperty, builder, pkg, script, hasAsyncBridgeMethod, injected);
            }
            if (beanProperty.hasStereotype(Bean.class)) {
                addGetterScriptPooled(beanProperty, builder, pkg, script, allClasses);
            }
        }

        return builder;
    }

    /**
     * Stores the beans of the parameters injected with a bean ({@code ctx: ApplicationContext = Inject()}) in fields of
     * the generated class, not in a Python instance: a pooled class has one instance per context, and the bridge passes
     * the field to whichever instance a call runs on, as it passes the constructor arguments. The bean definition
     * injects the attribute the processor declares for the parameter through the setter written here.
     *
     * @param element The pooled class
     * @param builder The generated class
     * @return The field of each injected attribute, by its name
     */
    private static Map<String, FieldDef> addInjectedParameterFields(AbstractPythonClassElement element,
                                                                    ClassDef.ClassDefBuilder builder) {
        Map<String, FieldDef> fields = new LinkedHashMap<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
            if (!(method instanceof PythonMethodElement pythonMethod)) {
                continue;
            }
            for (PythonMethodElement.InjectedArgument injected : pythonMethod.injectedArguments()) {
                PropertyElement property = element.getBeanProperties().stream()
                    .filter(candidate -> candidate.getName().equals(injected.attribute()))
                    .findFirst()
                    .orElse(null);
                if (property == null || fields.containsKey(injected.attribute())) {
                    continue;
                }
                TypeDef type = erasedType(property.getGenericType());
                FieldDef field = FieldDef.builder(injected.attribute(), type).addModifiers(Modifier.PRIVATE, Modifier.VOLATILE).build();
                builder.addField(field);
                List<String> setterNames = new ArrayList<>();
                setterNames.add(PythonStubGenerator.beanSetterName(injected.attribute()));
                property.getWriteMethod().map(MethodElement::getName)
                    .filter(name -> !setterNames.contains(name))
                    .ifPresent(setterNames::add);
                for (String setterName : setterNames) {
                    builder.addMethod(MethodDef.builder(setterName)
                        .addModifiers(Modifier.PUBLIC)
                        .returns(TypeDef.VOID)
                        .addParameter(ParameterDef.builder(injected.attribute(), type).build())
                        .build((aThis, params) -> aThis.field(field).assign(params.getFirst())));
                }
                fields.put(injected.attribute(), field);
            }
        }
        return fields;
    }

    /**
     * The bridge of a method of a pooled class, run in a context leased to the call.
     *
     * @param methodElement           The Python method
     * @param implemented             The method of a Java interface the Python method implements, as the
     *                                interface's type arguments resolve it, or {@code null}: the Java method then
     *                                declares that method's erased signature, so that it overrides it whatever
     *                                the Python hints, and passes its arguments positionally
     * @param builder                 The generated class
     * @param element                 The pooled class
     * @param allClasses              The classes of the compilation
     * @param pooledInstanceField     The holder of the per-context instances
     * @param ownsInstances           Whether the bean owns its per-context instances
     * @param injectedParameterFields The fields of the parameters injected with a bean
     */
    @SuppressWarnings("java:S107") // the parameters describe one bridge
    private static void addBridgeMethodPooledClass(MethodElement methodElement,
                                                   @Nullable MethodElement implemented,
                                                   ClassDef.ClassDefBuilder builder,
                                                   AbstractPythonClassElement element,
                                                   Map<String, ClassElement> allClasses,
                                                   FieldDef pooledInstanceField,
                                                   boolean ownsInstances,
                                                   Map<String, FieldDef> injectedParameterFields) {
        String pythonFunctionName = methodElement.getName();
        MethodElement javaMethod = implemented != null ? implemented : methodElement;
        // an async def implementing a void Java method (Runnable.run) returns nothing to Java either
        boolean voidJavaMethod = implemented != null && implemented.getReturnType().isVoid();
        // the T of a Supplier[str] resolved: the result is converted to the String the Java method returns
        ClassElement bridgeReturnType = implemented != null ? interfaceBridgeReturnType(implemented) : javaMethod.getGenericReturnType();
        TypeDef javaReturnType = implemented == null ? TypeDef.of(bridgeReturnType) : erasedBridgeType(bridgeReturnType);
        MethodDef.MethodDefBuilder methodBuilder = MethodDef.builder(pythonFunctionName)
            .addModifiers(Modifier.PUBLIC)
            .returns(voidJavaMethod ? TypeDef.VOID : javaReturnType);

        for (ParameterElement parameter : javaMethod.getParameters()) {
            var parameterType = erasedBridgeType(parameter.getGenericType());
            methodBuilder.addParameter(ParameterDef.builder(parameter.getName(), parameterType).build());
        }

        // the arguments of an interface's method are passed positionally, as a Python caller of its signature
        // passes them: the varargs elements of a Java varargs method (String... parts) are spread when the Python
        // method declares *args, while the array of a fixed-arity method (byte[] payload) is one argument
        boolean spreadsVarargs = implemented == null
            ? spreadsVarargs(methodElement, element)
            : spreadsJavaVarargs(implemented, methodElement);
        builder.addMethod(methodBuilder.build(((aThis, methodParameters) -> {
            // a parameter injected with a bean (ctx: ApplicationContext = Inject()): the bean the setter stored
            List<ExpressionDef> parameterExpressions = pythonArguments(methodElement, methodParameters, spreadsVarargs,
                injected -> aThis.field(injectedParameterFields.get(injected.attribute())));
            // A bean that owns its per-context instances is invoked through the holder. One without
            // arguments passes the holder too, so that a proxy takes over when there is one, and
            // otherwise goes through the pool's class cache.
            List<ExpressionDef> args = new ArrayList<>();
            args.add(aThis.field(pooledInstanceField));
            if (!ownsInstances) {
                args.add(pythonClassReference(element, element));
            }
            args.add(ExpressionDef.constant(pythonFunctionName));
            args.addAll(parameterExpressions);
            if (isAsyncGeneratorPythonMethod(methodElement)) {
                return convertedElementPublisher(allClasses, methodElement.getGenericReturnType(),
                    PYTHON_POOLED_RUNTIME.invokeStatic(
                        ownsInstances ? "invokePooledInstancePublisher" : "invokePooledPublisher",
                        ClassTypeDef.of(PUBLISHER), args)).returning();
            }
            if (isAsyncPythonMethod(methodElement)) {
                // the coroutine is driven while the pooled context is still leased to this call
                ExpressionDef stage = PYTHON_POOLED_RUNTIME.invokeStatic(
                    ownsInstances ? "invokePooledInstanceAsync" : "invokePooledAsync",
                    TypeDef.of(CompletionStage.class), args);
                return voidJavaMethod || methodElement.getReturnType().isVoid()
                    ? detached(element, methodElement, stage)
                    : completionStage(methodElement, stage);
            }
            var invoked = PYTHON_POOLED_RUNTIME.invokeStatic(
                ownsInstances ? "invokePooledInstance" : "invokePooled", POLYGLOT_VALUE, args);
            if (voidJavaMethod) {
                return invoked;
            }
            if (implemented != null) {
                List<Integer> arrayParameters = parametersOfReturnedArrayType(implemented, bridgeReturnType);
                if (!arrayParameters.isEmpty()) {
                    // the T[] of <T> T[] copy(T[] input) is the T[] the caller chose, the class of the arrays it
                    // passed (a String[]; the Number[] an Integer[] and a Double[] share), which a Java caller
                    // assigns the result to: a fresh Python list becomes an array of that class
                    TypeDef.Array arrayReturnType = (TypeDef.Array) javaReturnType;
                    List<ExpressionDef> arrays = new ArrayList<>();
                    for (int index : arrayParameters) {
                        arrays.add(methodParameters.get(index));
                    }
                    // the result is converted in the call, with no local a parameter of the method may be named as
                    return PYTHON_CONVERSION.invokeStatic("convertGenericArray", TypeDef.OBJECT, invoked,
                            ExpressionDef.constant(classLiteralType(arrayReturnType)), TypeDef.OBJECT.array().instantiate(arrays))
                        .cast(arrayReturnType)
                        .returning();
                }
                if (javaReturnType instanceof TypeDef.Array arrayReturnType) {
                    // an array of a type variable: converted to the array the bridge declares, its dimensions
                    // those of the use site (the String[][] of the T[] of an ArraySource<String[]>)
                    return convertedToArray(invoked, arrayReturnType).returning();
                }
                // converted to the type the interface's method returns (the Python int of a Supplier[int] to an Integer)
                return returnConvertedValue(allClasses, bridgeReturnType, invoked);
            }
            return bridgeReturnValue(allClasses, methodElement, invoked);
        })));

    }

    private static void addBridgeMethodPooledScript(PythonScriptElement scriptElement,
                                                    MethodElement methodElement,
                                                    ClassDef.ClassDefBuilder builder,
                                                    String pkg,
                                                    String script,
                                                    Map<String, ClassElement> allClasses,
                                                    VisitorContext context,
                                                    FieldDef pooledInstanceField) {
        String pythonFunctionName = methodElement.getName();
        MethodDef.MethodDefBuilder methodBuilder = MethodDef.builder(pythonFunctionName)
            .addModifiers(Modifier.PUBLIC)
            .returns(TypeDef.of(methodElement.getGenericReturnType()));

        for (ParameterElement parameter : methodElement.getParameters()) {
            var parameterType = erasedType(parameter.getGenericType());
            methodBuilder.addParameter(ParameterDef.builder(parameter.getName(), parameterType).build());
        }

        StaticCompilationPlan plan = PythonStubGenerator.staticCompilationPlan(context);
        Ir.CompiledBody compiledBody = plan == null || methodElement.isStatic() || isAsyncPythonMethod(methodElement)
            ? null : plan.body(scriptElement.getName(), pythonFunctionName);
        // a body reaching a Python object needs a leased context: the planner refuses one for a pooled
        // module, and should the two ever disagree on the pooling, the bridge runs it
        if (compiledBody != null && compiledBody.stats().bridgeCalls() == 0
            && compiledBody.parameterNames().size() == methodElement.getParameters().length) {
            // the body runs as Java, outside any Python context: no context is leased for the call
            if (compiledBody.span() != null) {
                methodBuilder.addJavadoc("Compiled from " + compiledBody.span().location());
            }
            builder.addMethod(methodBuilder.build((aThis, methodParameters) ->
                StaticBodyGenerator.generate(compiledBody, methodParameters, PythonStubGenerator.pooledScriptAccess(context, aThis), plan.trace())));
            return;
        }

        boolean spreadsVarargs = spreadsVarargs(methodElement, methodElement.getOwningType());
        builder.addMethod(methodBuilder.build(((aThis, methodParameters) -> {
            // a parameter injected with a bean (ctx: ApplicationContext = Inject()): the bean injected into the
            // module attribute the processor declares, read through the pool's module cache as a property is
            List<ExpressionDef> parameterExpressions = pythonArguments(methodElement, methodParameters, spreadsVarargs,
                injected -> PYTHON_CONTEXT_RUNTIME.invokeStatic("pooledScriptAttribute", POLYGLOT_VALUE,
                    List.of(ExpressionDef.constant(pkg), ExpressionDef.constant(script), ExpressionDef.constant(injected.attribute()))));
            List<ExpressionDef> args = new ArrayList<>();
            // the holder first, so a proxy takes over when the module is advised
            args.add(aThis.field(pooledInstanceField));
            args.add(ExpressionDef.constant(pkg));
            args.add(ExpressionDef.constant(script));
            args.add(ExpressionDef.constant(pythonFunctionName));
            args.addAll(parameterExpressions);
            if (isAsyncGeneratorPythonMethod(methodElement)) {
                return convertedElementPublisher(allClasses, methodElement.getGenericReturnType(),
                    PYTHON_POOLED_RUNTIME.invokeStatic("invokePooledScriptPublisher", ClassTypeDef.of(PUBLISHER), args)).returning();
            }
            if (isAsyncPythonMethod(methodElement)) {
                ExpressionDef stage = PYTHON_POOLED_RUNTIME.invokeStatic("invokePooledScriptAsync", TypeDef.of(CompletionStage.class), args);
                return methodElement.getReturnType().isVoid()
                    ? detached(scriptElement, methodElement, stage)
                    : completionStage(methodElement, stage);
            }
            var invoked = PYTHON_POOLED_RUNTIME.invokeStatic("invokePooledScript", POLYGLOT_VALUE, args);
            return bridgeReturnValue(allClasses, methodElement, invoked);
        })));

    }

    /**
     * The arguments a pooled bridge passes on to the Python method. A method declaring {@code *args}
     * takes the trailing Java array spread into positional arguments when the bridge spreads it, see
     * {@link PythonStubGenerator#spreadsJavaVarargs}, as the bridge of a plain stub passes it; the arguments are converted later, in the context leased to the call, by the pooled
     * runtime. Keyword-only parameters and {@code **kwargs} are not part of the Java signature of either
     * bridge, so the Python method falls back to their defaults through both alike.
     *
     * A parameter injected with a bean is not a parameter of the bridge: the bean goes in at its
     * position among the positional arguments, before any spread {@code *args}.
     *
     * @param methodElement The bridged method
     * @param methodParameters The parameters of the bridge
     * @param spreadsVarargs Whether to spread the trailing Java array into positional arguments
     * @param injectedValue The expression of the bean injected into a parameter
     * @return The arguments
     */
    private static List<ExpressionDef> pythonArguments(MethodElement methodElement,
                                                       List<VariableDef.MethodParameter> methodParameters,
                                                       boolean spreadsVarargs,
                                                       Function<PythonMethodElement.InjectedArgument, ExpressionDef> injectedValue) {
        List<ExpressionDef> positional = new ArrayList<>(spreadsVarargs
            ? methodParameters.subList(0, methodParameters.size() - 1)
            : methodParameters);
        if (methodElement instanceof PythonMethodElement pythonMethod) {
            for (PythonMethodElement.InjectedArgument injected : pythonMethod.injectedArguments()) {
                int index = Math.min(injected.position(), positional.size());
                positional.add(index, injectedValue.apply(injected));
            }
        }
        if (!spreadsVarargs) {
            // one explicit Object[]: a single fixed reference array (send(String[] payload)) would otherwise
            // become the whole Object... of the runtime call, and Python would receive its elements
            return List.of(TypeDef.OBJECT.array().instantiate(positional));
        }
        return List.of(PYTHON_INVOCATION.invokeStatic(
            WITH_VARARGS,
            TypeDef.OBJECT.array(),
            TypeDef.OBJECT.array().instantiate(positional),
            methodParameters.getLast()
        ));
    }

    /**
     * The coroutine of an async def implementing a void Java method, which the caller does not wait
     * for: calling the Python method only creates it, and dropping it would never run its body.
     */
    private static StatementDef detached(ClassElement owner, MethodElement methodElement, ExpressionDef stage) {
        return PYTHON_ASYNCIO_RUNTIME.invokeStatic("runDetached", TypeDef.VOID, stage,
            ExpressionDef.constant(owner.getName() + "." + methodElement.getName()));
    }

    private static StatementDef completionStage(MethodElement methodElement, ExpressionDef stage) {
        return stage.cast(TypeDef.of(methodElement.getGenericReturnType())).returning();
    }

    private static StatementDef bridgeReturnValue(Map<String, ClassElement> allClasses,
                                                  MethodElement methodElement,
                                                  ExpressionDef.InvokeStaticMethod invoked) {
        if (methodElement.getReturnType().isVoid()) {
            return invoked;
        }
        if (isAsyncGeneratorPythonMethod(methodElement)) {
            return invoked.newLocal("pythonAsyncGenerator", pythonAsyncGenerator ->
                convertedElementPublisher(allClasses, methodElement.getGenericReturnType(), PYTHON_ASYNCIO_RUNTIME.invokeStatic(
                    "generatorToPublisher",
                    ClassTypeDef.of(PUBLISHER),
                    pythonAsyncGenerator
                )).returning()
            );
        }
        if (isAsyncPythonMethod(methodElement)) {
            return invoked.newLocal("pythonCoroutine", pythonCoroutine ->
                PYTHON_ASYNCIO_RUNTIME.invokeStatic(
                    "toCompletionStage",
                    TypeDef.of(CompletionStage.class),
                    pythonCoroutine
                ).cast(TypeDef.of(CompletionStage.class)).cast(TypeDef.of(methodElement.getGenericReturnType())).returning()
            );
        }
        return returnConvertedValue(allClasses, methodElement.getGenericReturnType(), invoked);
    }

    private static void addGetterScriptPooled(PropertyElement beanProperty,
                                              ClassDef.ClassDefBuilder builder,
                                              String pkg,
                                              String script,
                                              Map<String, ClassElement> allClasses) {
        TypeDef propertyType = propertyType(beanProperty);
        String getterName = beanProperty.getReadMethod().map(MethodElement::getName).orElse(beanProperty.getName());
        MethodDef.MethodDefBuilder getterBuilder = MethodDef
            .builder(getterName)
            .addModifiers(Modifier.PUBLIC)
            .returns(propertyType);

        builder.addMethod(getterBuilder.build(((aThis, methodParameters) -> {
            // a property read takes no holder, so it stays on the entry point without one: reading a
            // module attribute goes through the pool's module cache, as it did before holders existed
            var invoked = PYTHON_CONTEXT_RUNTIME.invokeStatic("invokePooledScript", POLYGLOT_VALUE,
                List.of(ExpressionDef.constant(pkg), ExpressionDef.constant(script), ExpressionDef.constant(beanProperty.getName())));
            return returnConvertedValue(allClasses, beanProperty.getGenericType(), invoked);
        })));
    }

    private static void addSetterScriptPooled(PropertyElement beanProperty,
                                              ClassDef.ClassDefBuilder builder,
                                              String pkg,
                                              String script,
                                              boolean adaptAsyncMembers,
                                              FieldDef injected) {
        TypeDef returnType = beanProperty.getWriteMethod().map(MethodElement::getReturnType).map(TypeDef::of).orElse(TypeDef.VOID);
        String setterName = beanProperty.getWriteMethod().map(MethodElement::getName).orElse(beanProperty.getName());
        MethodDef.MethodDefBuilder propertySetter = MethodDef
            .builder(setterName)
            .addModifiers(Modifier.PUBLIC)
            .returns(returnType);

        propertySetter.addParameter(propertyType(beanProperty));

        builder.addMethod(propertySetter.build(((aThis, methodParameters) -> {
            List<ExpressionDef> parameters = new ArrayList<>();
            parameters.add(ExpressionDef.constant(pkg));
            parameters.add(ExpressionDef.constant(script));
            parameters.add(ExpressionDef.constant(beanProperty.getName()));
            parameters.add(methodParameters.getFirst());
            var result = PYTHON_CONTEXT_RUNTIME.invokeStatic(adaptAsyncMembers ? "injectPooledScriptAsync" : "injectPooledScript", TypeDef.VOID, parameters);
            StatementDef remember = aThis.field(injected).assign(methodParameters.getFirst());
            if (returnType.equals(TypeDef.VOID)) {
                return StatementDef.multi(remember, result);
            } else {
                return StatementDef.multi(remember, result, ExpressionDef.nullValue().returning());
            }
        })));
    }

    /**
     * The field holding this bean's per-context Python values.
     *
     * <p>Null unless the bean needs values of its own rather than the pool's per-class or
     * per-module cache: it has constructor arguments, so two beans of the class are not
     * interchangeable, or it is AOP-proxied, so its value is one Python proxy per context.
     *
     * @return The field
     */
    private static FieldDef pooledInstanceField() {
        return FieldDef.builder(POOLED_INSTANCE_FIELD, POOLED_INSTANCE)
            .addModifiers(Modifier.PRIVATE, Modifier.FINAL)
            .build();
    }

    /**
     * Adds the constructor and factory an AOP-proxied pooled bean is built through.
     *
     * <p>A Python proxy belongs to the context it was created in, so one proxy cannot serve a bean
     * that exists in every context. The proxy creator hands over a function that builds a proxy in
     * whichever context asks; this is the one wrapper Micronaut injects, and every call it bridges
     * goes through that function's value rather than through the pool's shared instance -- which is
     * what makes the advice run at all.
     *
     * @param builder The class being generated
     * @param thisType Its type
     * @param holder The per-context value field
     * @param displayName What to call the bean in a diagnostic
     */
    private static void addPooledValueFactory(ClassDef.ClassDefBuilder builder,
                                              ClassTypeDef thisType,
                                              FieldDef holder,
                                              String displayName,
                                              boolean constructsSuperWithoutValue) {
        builder.addMethod(MethodDef.constructor()
            .addModifiers(Modifier.PRIVATE)
            .addParameter(ParameterDef.builder("pooledInstance", POOLED_INSTANCE).build())
            .build(((aThis, params) -> constructorBody(constructsSuperWithoutValue, thisType, aThis, aThis.field(holder).assign(params.getFirst())))));

        builder.addMethod(MethodDef.builder(FROM_POOLED_VALUE_FACTORY)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            // The proxy creator looks this up reflectively, as `box` does the (Value) constructor;
            // see the note there about what a native image would need.
            .addParameter(ParameterDef.builder("valueFactory", VALUE_FACTORY).build())
            .returns(thisType)
            .build(((aThis, methodParameters) -> thisType.instantiate(
                POOLED_INSTANCE.invokeStatic("producedBy", POOLED_INSTANCE, List.of(
                    ExpressionDef.constant(displayName),
                    methodParameters.getFirst()
                ))
            ).returning())));
    }

    /**
     * The body of a constructor of a pooled class, preceded by {@code super(graalpyNoSuperValue())},
     * a {@code null} {@code Value}, when the class extends a Python class whose stub is constructed
     * without a value, see {@link PythonStubGenerator#hasValueConstructorChain}.
     */
    private static StatementDef constructorBody(boolean constructsSuperWithoutValue, ClassTypeDef thisType, VariableDef.This aThis, StatementDef body) {
        if (!constructsSuperWithoutValue) {
            return body;
        }
        return StatementDef.multi(
            aThis.superRef().invokeSuperConstructor(thisType.invokeStatic(NO_SUPER_VALUE_METHOD, POLYGLOT_VALUE, List.of())),
            body
        );
    }

    private static boolean isDeclaredBeanMethod(AnnotationMetadata annotationMetadata) {
        // Visitors can add @Bean directly to Python methods after metadata parsing. Those
        // methods still need Java bridge methods so generated bean definitions can call them.
        return annotationMetadata.hasDeclaredAnnotation(Bean.class)
            || annotationMetadata.hasDeclaredStereotype(Bean.class);
    }

    /**
     * The Java signature of a method of a pooled stub: its name and erased parameter types.
     *
     * @param name       The name
     * @param parameters The names of the erased parameter types
     */
    private record JavaSignature(String name, List<String> parameters) {

        static JavaSignature of(MethodElement method) {
            List<String> parameters = new ArrayList<>();
            for (ParameterElement parameter : method.getParameters()) {
                parameters.add(typeName(erasedBridgeType(parameter.getGenericType())));
            }
            return new JavaSignature(method.getName(), parameters);
        }

        // the types are compared by name: a type of an element and one named are different TypeDefs
        private static String typeName(TypeDef type) {
            return switch (type) {
                case TypeDef.Array array -> typeName(array.componentType()) + "[]".repeat(array.dimensions());
                case TypeDef.Primitive primitive -> primitive.name();
                case ClassTypeDef classType -> classType.getName();
                default -> type.toString();
            };
        }
    }

    /**
     * A method of a Java interface the pooled class implements and the Python method a call of it runs.
     *
     * @param python    The Python method
     * @param signature The method of the interface, as the interface's type arguments resolve it
     */
    private record InterfaceBridge(MethodElement python, MethodElement signature) {
    }
}
