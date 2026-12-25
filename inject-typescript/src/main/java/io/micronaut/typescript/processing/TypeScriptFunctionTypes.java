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
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.typings.JavaApiTypings.FunctionType;

import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Writes the list of the functional interfaces of Java that the TypeScript of a compilation may hand a function to:
 * those the declarations of the Java types offer a function for. The run time hands each of them a function as an
 * object that calls it on the event loop it was created on, and can neither find them nor make such an object by
 * itself: the class has a lambda of each.
 *
 * <p>The class is a bean, as the mappings of the data classes are. It is named by what it lists, so the application
 * and its tests, which are compiled apart, write one class where they list the same and two where they differ.</p>
 */
@Internal
final class TypeScriptFunctionTypes {

    private static final String PACKAGE = "io.micronaut.typescript.functions";
    private static final ClassTypeDef FUNCTION_TYPES = ClassTypeDef.of("io.micronaut.context.typescript.JsFunctionTypes");
    private static final ClassTypeDef LISTED = ClassTypeDef.of("io.micronaut.context.typescript.JsFunctionTypes.Listed");
    private static final ClassTypeDef CALL = ClassTypeDef.of("io.micronaut.context.typescript.JsFunctionTypes.Call");
    private static final ClassTypeDef SINGLETON = ClassTypeDef.of("jakarta.inject.Singleton");
    private static final ClassTypeDef CLASS = ClassTypeDef.of(Class.class);

    private TypeScriptFunctionTypes() {
    }

    /**
     * @param elements The elements of the compilation
     * @param types The types of the compilation
     * @param functions The interfaces by binary name
     * @param viewed The binary names of the Java types TypeScript is given a view of, with what they extend and
     *     implement: a view handed to a Java method that declares one of them is the Java object again
     * @return The class that lists them
     */
    static ObjectDef generate(Elements elements, Types types, Map<String, FunctionType> functions, Set<String> viewed) {
        Map<String, Implemented> ordered = new TreeMap<>();
        functions.keySet().forEach(name -> {
            Implemented implemented = implemented(elements, types, name);
            if (implemented != null) {
                ordered.put(name, implemented);
            }
        });
        Set<String> views = new TreeSet<>(viewed);
        MethodDef list = MethodDef.builder("list").addModifiers(Modifier.PUBLIC).overrides().addParameter("to", LISTED).returns(TypeDef.VOID)
            .build((aThis, parameters) -> {
                List<StatementDef> statements = new ArrayList<>();
                ordered.forEach((name, implemented) -> statements.add(
                    // the class path of the application may lack what that of the build had: the next one is still listed
                    parameters.get(0).invoke("add", TypeDef.VOID, new ExpressionDef.Constant(CLASS, implemented.type()),
                            ExpressionDef.constant(implemented.parameters()), new ExpressionDef.Constant(CLASS, implemented.returns()))
                        .doTry().doCatch(LinkageError.class, missing -> StatementDef.multi())));
                views.forEach(type -> statements.add(
                    parameters.get(0).invoke("view", TypeDef.VOID, new ExpressionDef.Constant(CLASS, JavaTypeNames.of(type.replace('$', '.'))))
                        .doTry().doCatch(LinkageError.class, missing -> StatementDef.multi())));
                return StatementDef.multi(statements);
            });
        MethodDef function = MethodDef.builder("function").addModifiers(Modifier.PUBLIC).overrides()
            .addParameter("type", TypeDef.STRING).addParameter("call", CALL).returns(TypeDef.OBJECT)
            .build((aThis, parameters) -> {
                StatementDef none = ExpressionDef.nullValue().returning();
                if (ordered.isEmpty()) {
                    return none;
                }
                // the source generator has a lambda capture a local variable, and no parameter of the method
                return parameters.get(1).newLocal("called", called -> {
                    Map<ExpressionDef.Constant, StatementDef> cases = new LinkedHashMap<>();
                    ordered.forEach((name, implemented) -> cases.put(ExpressionDef.constant(name),
                        // the variable says which interface the lambda is one of
                        implemented.lambda(called).newLocal("made" + cases.size(), made -> made.returning())));
                    return parameters.get(0).asStatementSwitch(TypeDef.OBJECT, cases, none);
                });
            });
        return ClassDef.builder(PACKAGE + ".$JsFunctionTypes$" + hash(ordered, views)).addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addAnnotation(SINGLETON)
            .addAnnotation(TypeScriptMappingStubs.BOOTSTRAP_CONTEXT_COMPATIBLE)
            // the interfaces are named without type arguments
            .addAnnotation(AnnotationDef.builder(ClassTypeDef.of(SuppressWarnings.class)).addMember("value", List.of("rawtypes", "unchecked")).build())
            .addSuperinterface(FUNCTION_TYPES).addMethod(list).addMethod(function).build();
    }

    // What a lambda of an interface is made of, or null where the sources of an application cannot have one: the
    // class path of the build lacks a type the interface names, or one of them is not public.
    private static @Nullable Implemented implemented(Elements elements, Types types, String name) {
        TypeElement type = elements.getTypeElement(name.replace('$', '.'));
        if (type == null || !isNamed(type) || !isComplete(types, type.asType()) || describesType(elements, types, type) || !elements.isFunctionalInterface(type)) {
            return null;
        }
        TypeElement object = elements.getTypeElement(Object.class.getName());
        ExecutableElement method = ElementFilter.methodsIn(elements.getAllMembers(type)).stream()
            .filter(member -> member.getModifiers().contains(Modifier.ABSTRACT) && ElementFilter.methodsIn(object.getEnclosedElements()).stream()
                .noneMatch(known -> known.getSimpleName().equals(member.getSimpleName()) && types.isSubsignature((ExecutableType) member.asType(), (ExecutableType) known.asType())))
            .findFirst().orElse(null);
        if (method == null || !method.getTypeParameters().isEmpty()) {
            return null;
        }
        // what the type makes of a type variable of an interface it extends counts, as Long of an extended Supplier<Long>
        ExecutableType member = (ExecutableType) types.asMemberOf((DeclaredType) type.asType(), method);
        TypeDef returns = named(types, member.getReturnType());
        ClassTypeDef raw = JavaTypeNames.of(type.getQualifiedName().toString());
        ClassTypeDef made = made(types, type, raw);
        if (returns == null || made == null || member.getParameterTypes().stream().anyMatch(parameter -> named(types, parameter) == null)) {
            return null;
        }
        return new Implemented(raw, made, method.getSimpleName().toString(), member.getParameterTypes().size(), returns);
    }

    // The type a lambda of an interface is made as, or null where Java has none. The raw type of an interface with type
    // parameters is no functional interface where the interface overrides, by its own type variables, the method of one
    // it extends: the two take different types once erased. With wildcards it is one, but Java refuses that where a
    // type parameter has another, or itself, in its bound.
    private static @Nullable ClassTypeDef made(Types types, TypeElement type, ClassTypeDef raw) {
        List<? extends TypeParameterElement> parameters = type.getTypeParameters();
        if (parameters.isEmpty()) {
            return raw;
        }
        if (parameters.stream().flatMap(parameter -> parameter.getBounds().stream()).noneMatch(TypeScriptFunctionTypes::namesVariable)) {
            return TypeDef.parameterized(raw, Collections.nCopies(parameters.size(), TypeDef.wildcard()));
        }
        Map<String, Boolean> abstracts = new HashMap<>();
        collectErased(types, type, abstracts);
        // every object has these
        abstracts.keySet().removeAll(Set.of("equals[java.lang.Object]", "hashCode[]", "toString[]"));
        return abstracts.values().stream().filter(Boolean::booleanValue).count() == 1 ? raw : null;
    }

    // Whether a bound is written with a type variable
    private static boolean namesVariable(@Nullable TypeMirror type) {
        return type != null && (type.getKind() == TypeKind.TYPEVAR
            || type instanceof WildcardType wildcard && (namesVariable(wildcard.getExtendsBound()) || namesVariable(wildcard.getSuperBound()))
            || type instanceof ArrayType array && namesVariable(array.getComponentType())
            || type instanceof IntersectionType both && both.getBounds().stream().anyMatch(TypeScriptFunctionTypes::namesVariable)
            || type instanceof DeclaredType declared && declared.getTypeArguments().stream().anyMatch(TypeScriptFunctionTypes::namesVariable));
    }

    // The methods of an interface and of those it extends by their erased signatures, and whether each is abstract as
    // the nearest interface says that has it
    private static void collectErased(Types types, TypeElement type, Map<String, Boolean> found) {
        for (ExecutableElement method : ElementFilter.methodsIn(type.getEnclosedElements())) {
            if (!method.getModifiers().contains(Modifier.STATIC) && !method.getModifiers().contains(Modifier.PRIVATE)) {
                List<String> erased = method.getParameters().stream().map(parameter -> types.erasure(parameter.asType()).toString()).toList();
                found.putIfAbsent(method.getSimpleName() + erased.toString(), method.getModifiers().contains(Modifier.ABSTRACT));
            }
        }
        for (TypeMirror extended : type.getInterfaces()) {
            if (types.asElement(extended) instanceof TypeElement element) {
                collectErased(types, element, found);
            }
        }
    }

    // Whether the class path has all that a type extends
    private static boolean isComplete(Types types, TypeMirror type) {
        return type.getKind() != TypeKind.ERROR && types.directSupertypes(type).stream().allMatch(extended -> isComplete(types, extended));
    }

    /**
     * Whether an interface is one of those of reflection that describe a type. No function is handed over as one,
     * and a class of one that calls a function breaks the build of a native image: the engine asks a generic array
     * type for the type of its components in the code it compiles as the application runs, and that code would reach
     * all that such a call does. The build of an image refuses that ("Blocklisted methods are reachable for runtime
     * compilation").
     */
    static boolean describesType(Elements elements, Types types, TypeElement type) {
        TypeElement described = elements.getTypeElement(java.lang.reflect.Type.class.getName());
        return described != null && types.isSubtype(types.erasure(type.asType()), types.erasure(described.asType()));
    }

    // The erasure of a type as generated code names it, or null where it cannot
    private static @Nullable TypeDef named(Types types, TypeMirror type) {
        TypeMirror erased = types.erasure(type);
        if (erased.getKind() == TypeKind.VOID) {
            return TypeDef.VOID;
        }
        if (erased.getKind().isPrimitive()) {
            return TypeDef.primitive(erased.getKind().name().toLowerCase(Locale.ROOT));
        }
        if (erased instanceof ArrayType array) {
            TypeDef component = named(types, array.getComponentType());
            return component == null ? null : TypeDef.array(component);
        }
        return erased.getKind() == TypeKind.DECLARED && types.asElement(erased) instanceof TypeElement element && isNamed(element)
            ? JavaTypeNames.of(element.getQualifiedName().toString()) : null;
    }

    private static boolean isNamed(TypeElement type) {
        for (Element current = type; current instanceof TypeElement; current = current.getEnclosingElement()) {
            if (!current.getModifiers().contains(Modifier.PUBLIC)) {
                return false;
            }
        }
        return true;
    }

    private static String hash(Map<String, Implemented> functions, Set<String> views) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            functions.forEach((type, function) -> digest.update((type + " " + function.method() + " " + function.parameters() + " " + function.returns() + "\n").getBytes(StandardCharsets.UTF_8)));
            views.forEach(type -> digest.update(("view " + type + "\n").getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest(), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * An interface as the generated class implements it.
     *
     * @param type The interface, without type arguments
     * @param made The type a lambda of it is made as
     * @param method The name of its method
     * @param parameters The number of parameters of the method
     * @param returns What the method returns, without type arguments
     */
    private record Implemented(ClassTypeDef type, ClassTypeDef made, String method, int parameters, TypeDef returns) {

        // (arg0, arg1) -> call.call(new Object[] {arg0, arg1})
        ExpressionDef lambda(ExpressionDef call) {
            MethodDef.MethodDefBuilder declared = MethodDef.builder(method).addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(returns);
            for (int i = 0; i < parameters; i++) {
                declared.addParameter("arg" + i, TypeDef.OBJECT);
            }
            MethodDef target = declared.build();
            // the call is the body also where the method returns nothing: Java allows a call there
            return new ExpressionDef.Lambda(made, target, MethodDef.override(target)
                .build((aThis, given) -> call.invoke("call", returns, TypeDef.OBJECT.array().instantiate(given)).returning()));
        }
    }
}
