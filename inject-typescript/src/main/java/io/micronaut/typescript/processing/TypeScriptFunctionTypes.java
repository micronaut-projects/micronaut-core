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
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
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
                    parameters.get(0).invoke("view", TypeDef.VOID, new ExpressionDef.Constant(CLASS, ClassTypeDef.of(type.replace('$', '.'))))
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
        // of an interface with type parameters the raw type is implemented, whose method has none of its own either
        DeclaredType implemented = type.getTypeParameters().isEmpty() ? (DeclaredType) type.asType() : types.getDeclaredType(type);
        ExecutableType member = (ExecutableType) types.asMemberOf(implemented, method);
        TypeDef returns = named(types, member.getReturnType());
        if (returns == null || member.getParameterTypes().stream().anyMatch(parameter -> named(types, parameter) == null)) {
            return null;
        }
        return new Implemented(ClassTypeDef.of(type.getQualifiedName().toString()), method.getSimpleName().toString(), member.getParameterTypes().size(), returns);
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
    private static boolean describesType(Elements elements, Types types, TypeElement type) {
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
            ? ClassTypeDef.of(element.getQualifiedName().toString()) : null;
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
     * @param method The name of its method
     * @param parameters The number of parameters of the method
     * @param returns What the method returns, without type arguments
     */
    private record Implemented(ClassTypeDef type, String method, int parameters, TypeDef returns) {

        // (arg0, arg1) -> call.call(new Object[] {arg0, arg1})
        ExpressionDef lambda(ExpressionDef call) {
            MethodDef.MethodDefBuilder declared = MethodDef.builder(method).addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT).returns(returns);
            for (int i = 0; i < parameters; i++) {
                declared.addParameter("arg" + i, TypeDef.OBJECT);
            }
            MethodDef target = declared.build();
            // the call is the body also where the method returns nothing: Java allows a call there
            return new ExpressionDef.Lambda(type, target, MethodDef.override(target)
                .build((aThis, given) -> call.invoke("call", returns, TypeDef.OBJECT.array().instantiate(given)).returning()));
        }
    }
}
