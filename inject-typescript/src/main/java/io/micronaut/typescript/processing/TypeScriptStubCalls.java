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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import io.micronaut.typescript.compiler.JavaNames;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.processing.TypeScriptClassElement.JavaMethod;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.lang.annotation.ElementType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Shared builders for stub method signatures, type variables, checked exceptions, and JavaScript method call bodies.
 */
@Internal
final class TypeScriptStubCalls {

    private static final String COPIED_METHOD = "copied";

    private TypeScriptStubCalls() {
    }

    /** The body of a method: the call of the method of the same name on the JavaScript object of the loop. */
    static StatementDef call(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters, @Nullable ExpressionDef described) {
        return call(method, bean, parameters, described, false);
    }

    static StatementDef call(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters, @Nullable ExpressionDef described, boolean ofFactory) {
        MethodElement implemented = method instanceof TypeScriptMethodElement written ? written.javaMethod() : null;
        boolean typeVariables = !method.getDeclaredTypeVariables().isEmpty() || implemented != null && !implemented.getDeclaredTypeVariables().isEmpty();
        // an async method that implements a Java method which returns the value, or nothing: Java waits for the promise
        boolean waited = method instanceof TypeScriptMethodElement written && written.isPromiseOfJavaValue();
        return call(jsName(method), method.getGenericReturnType(), typeVariables, arguments(method, given(method, parameters)), bean, described, ofFactory, waited);
    }

    // What a method is called by on the JavaScript object. A property that TypeScript writes as an accessor is a
    // method to Java, and is read or written there: the run time knows such a call by how JavaScript names the
    // function of an accessor.
    static String jsName(MethodElement method) {
        if (method.getNativeType() instanceof Method declared && declared.property() != null) {
            return (declared.returnType().name().equals("void") && declared.parameters().size() == 1 ? "set " : "get ") + declared.property();
        }
        return method.getName();
    }

    static StatementDef call(String method, ClassElement returnType, boolean typeVariables, ExpressionDef arguments, ExpressionDef bean, @Nullable ExpressionDef described) {
        return call(method, returnType, typeVariables, arguments, bean, described, false, false);
    }

    static StatementDef call(String method, ClassElement returnType, boolean typeVariables, ExpressionDef arguments, ExpressionDef bean, @Nullable ExpressionDef described,
                             boolean ofFactory, boolean waited) {
        ExpressionDef name = ExpressionDef.constant(method);
        TypeDef declared = JavaSignatures.sourceSignatureType(returnType);
        if (returnType.isVoid()) {
            return bean.invoke(waited ? "callVoidWaited" : "callVoid", TypeDef.VOID, name, arguments);
        }
        // a type variable of the method is written by its name: a cast is rendered without the method in scope
        TypeDef cast = typeVariables ? JavaSignatures.typeVariableReferencesAsClassNames(declared) : declared;
        String returnName = returnType.getName();
        // a promise or a publisher of a type variable is asked for as one of objects, which is what the declared type says
        boolean untypedItems = described != null || itemType(returnType) instanceof GenericPlaceholderElement;
        if (returnName.equals(TypeScriptStubGenerator.COMPLETION_STAGE) || returnName.equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE)) {
            // a promise: the caller is handed a stage and never waits
            return bean.invoke("callAsync", untypedItems ? TypeDef.OBJECT : declared, name, described != null ? described : TypeScriptStubConversions.classLiteral(itemType(returnType)), arguments).cast(cast).returning();
        }
        if (returnName.equals(TypeScriptStubGenerator.PUBLISHER)) {
            // an async generator: it starts when Java subscribes
            return bean.invoke("callPublisher", untypedItems ? TypeDef.OBJECT : declared, name, described != null ? described : TypeScriptStubConversions.classLiteral(itemType(returnType)), arguments).cast(cast).returning();
        }
        // A converter kept without its type argument returns an object, which is what the declared type says it is.
        // So does a call for a type variable, which is asked for as an object.
        boolean untyped = described != null || returnType instanceof GenericPlaceholderElement;
        ExpressionDef result = bean.invoke(waited ? "callWaited" : "call", untyped ? TypeDef.OBJECT : declared, name, described != null ? described : TypeScriptStubConversions.classLiteral(returnType), arguments);
        if (ofFactory) {
            // what a factory makes is a bean, which has an object on every loop: each has the method make its own
            result = TypeScriptStubGenerator.JS_BEAN.invokeStatic("produced", TypeDef.OBJECT, result, bean, name, arguments);
        }
        return result.cast(cast).returning();
    }

    /** The body of a method that runs on every event loop, or on every object the loops have. */
    static StatementDef callOnEveryLoop(MethodElement method, ExpressionDef bean, List<? extends ExpressionDef> parameters, String every) {
        ExpressionDef name = ExpressionDef.constant(method.getName());
        ExpressionDef arguments = arguments(method, given(method, parameters));
        if (method.getReturnType().isVoid()) {
            return bean.invoke("callOnEvery" + every, TypeDef.VOID, name, arguments);
        }
        TypeDef declared = JavaSignatures.sourceSignatureType(method.getReturnType());
        return bean.invoke("callOnEvery" + every + "Async", declared, name, arguments).cast(declared).returning();
    }

    // What a call gives the run time to convert: the value itself, or what a promise or a publisher delivers
    static ClassElement resultType(ClassElement returnType) {
        String name = returnType.getName();
        return name.equals(TypeScriptStubGenerator.COMPLETION_STAGE) || name.equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE)
            || name.equals(TypeScriptStubGenerator.PUBLISHER) ? itemType(returnType) : returnType;
    }

    static ClassElement itemType(ClassElement generic) {
        return generic.getFirstTypeArgument().orElseGet(() -> ClassElement.of(Object.class));
    }

    static ExpressionDef arguments(MethodElement method, List<ExpressionDef> given) {
        ExpressionDef arguments = TypeScriptStubGenerator.OBJECT_ARRAY.instantiate(given);
        return TypeScriptMethodElement.hasRest(method) && given.size() == method.getParameters().length
            ? TypeScriptStubGenerator.JS_BEAN.invokeStatic("spread", TypeScriptStubGenerator.OBJECT_ARRAY, arguments) : arguments;
    }

    static List<ExpressionDef> given(MethodElement method, List<? extends ExpressionDef> parameters) {
        ParameterElement[] declared = method.getParameters();
        List<ClassElement> types = new ArrayList<>(parameters.size());
        for (int i = 0; i < parameters.size(); i++) {
            types.add(declared[i].getGenericType());
        }
        List<ExpressionDef> given = given(types, parameters);
        for (int i = 0; i < parameters.size(); i++) {
            if (i == declared.length - 1 && TypeScriptMethodElement.hasRest(method)) {
                // each of what it takes is an argument itself, which the run time copies where it is data
                given.set(i, parameters.get(i));
                continue;
            }
            if (isChecked(declared[i])) {
                // what a schema checks is handed over as plain data, and as nothing where Java has no value
                given.set(i, orDefault(copied(parameters.get(i), null)));
                continue;
            }
            String plan = copyPlan(declared[i]);
            if (plan != null) {
                given.set(i, copied(parameters.get(i), plan));
            }
            if (isDefaulted(declared[i])) {
                given.set(i, orDefault(given.get(i)));
            }
        }
        return given;
    }

    // The arguments as JavaScript is given them. An object that is data is copied by the run time wherever it is an
    // argument itself; a list, a map or an optional that holds data is marked, so that it is copied with what it holds
    static List<ExpressionDef> given(List<ClassElement> types, List<? extends ExpressionDef> parameters) {
        List<ExpressionDef> given = new ArrayList<>(parameters.size());
        for (int i = 0; i < parameters.size(); i++) {
            ClassElement type = types.get(i);
            boolean holdsData = !(type instanceof TypeScriptClassElement) && TypeScriptStubGenerator.mentionsData(type, 0);
            // a Java exception that is declared is the exception, also where it stands for an error of JavaScript
            boolean thrown = !(type instanceof TypeScriptClassElement) && !type.isPrimitive() && type.isAssignable(Throwable.class);
            given.add(holdsData ? TypeScriptStubGenerator.JS_BEAN.invokeStatic(COPIED_METHOD, TypeDef.OBJECT, parameters.get(i))
                : thrown ? TypeScriptStubGenerator.JS_BEAN.invokeStatic("asJava", TypeDef.OBJECT, parameters.get(i)) : parameters.get(i));
        }
        return given;
    }

    // A value marked to be copied for JavaScript with what it holds, as the declared type says where it says more
    // than the value does
    static ExpressionDef copied(ExpressionDef value, @Nullable String plan) {
        return plan == null ? TypeScriptStubGenerator.JS_BEAN.invokeStatic(COPIED_METHOD, TypeDef.OBJECT, value)
            : TypeScriptStubGenerator.JS_BEAN.invokeStatic(COPIED_METHOD, TypeDef.OBJECT, value, ExpressionDef.constant(plan));
    }

    // Whether JavaScript uses the default value of a parameter where Java has none
    static boolean isDefaulted(ParameterElement parameter) {
        return parameter.getNativeType() instanceof Parameter written && written.defaulted()
            && (!parameter.getType().isPrimitive() || parameter.getType().isArray());
    }

    static boolean isChecked(ParameterElement parameter) {
        return parameter.getNativeType() instanceof Parameter written
            && written.annotations().stream().anyMatch(annotation -> annotation.name().equals(TypeScriptModel.CHECKED));
    }

    static ExpressionDef orDefault(ExpressionDef value) {
        return TypeScriptStubGenerator.JS_BEAN.invokeStatic("orDefault", TypeDef.OBJECT, value);
    }

    static @Nullable String copyPlan(ParameterElement parameter) {
        return parameter.getNativeType() instanceof Parameter written ? written.type().copyPlan() : null;
    }

    static StatementDef superCall(VariableDef.Super superRef, boolean stubSuperclass) {
        if (!stubSuperclass) {
            return StatementDef.multi(List.of());
        }
        return superRef.invokeSuperConstructor(List.of(TypeScriptStubGenerator.MARKER), TypeScriptStubGenerator.MARKER.getStaticField("BY_SUBCLASS", TypeScriptStubGenerator.MARKER));
    }

    static MethodDef.MethodDefBuilder signature(MethodElement method, TypeScriptAnnotationStubs annotations, Modifier... modifiers) {
        return signature(method, false, annotations, modifiers);
    }

    // With the annotations of the parameters, for a type that is read by reflection
    static MethodDef.MethodDefBuilder signature(MethodElement method, boolean annotated, TypeScriptAnnotationStubs annotations, Modifier... modifiers) {
        MethodDef.MethodDefBuilder definition = MethodDef.builder(method.getName()).addModifiers(modifiers)
            .returns(JavaSignatures.sourceSignatureType(method.getGenericReturnType()));
        // a method that implements a Java method has the types of that one, and so its type variables
        JavaMethod implemented = method instanceof TypeScriptMethodElement written ? written.javaBinding() : null;
        if (implemented != null) {
            typeVariables(implemented).forEach(definition::addTypeVariable);
            addThrown(definition, implemented.method());
        } else {
            JavaSignatures.addMethodTypeVariables(method, definition);
            // what its documentation comment says it throws; one that implements a Java method may declare
            // no more than that method, which it declares already
            addThrown(definition, method);
        }
        addParameters(definition, method, annotated, annotations);
        return definition;
    }

    // The type variables of a Java method as the class has it: a variable bounded by a type variable of the declaring
    // type, as in <S extends E>, is bounded by what the class says that one stands for
    static List<TypeDef.TypeVariable> typeVariables(JavaMethod implemented) {
        Map<String, ClassElement> bounds = new LinkedHashMap<>();
        for (GenericPlaceholderElement variable : implemented.method().getDeclaredTypeVariables()) {
            for (ClassElement bound : variable.getBounds()) {
                ClassElement replaced = implemented.bound(bound);
                if (replaced != bound) {
                    bounds.put(variable.getVariableName(), replaced);
                    break;
                }
            }
        }
        List<TypeDef.TypeVariable> variables = new ArrayList<>();
        for (TypeDef.TypeVariable variable : JavaSignatures.methodTypeVariables(implemented.method(), implemented.typeArguments(), bounds)) {
            // a type variable of the class that has no bound is an object, and is the bound all the same
            variables.add(variable.bounds().isEmpty() && bounds.get(variable.name()) instanceof GenericPlaceholderElement bound
                ? TypeDef.variable(variable.name(), List.of(JavaSignatures.typeVariableReferencesAsClassNames(JavaSignatures.sourceSignatureType(bound)))) : variable);
        }
        return variables;
    }

    // The signature of a Java method as the class has it, for the method of the generated type that implements it
    static MethodDef.MethodDefBuilder javaSignature(JavaMethod implemented) {
        MethodElement method = implemented.method();
        MethodDef.MethodDefBuilder definition = MethodDef.builder(method.getName()).addModifiers(Modifier.PUBLIC)
            .returns(inSignature(implemented, JavaSignatures.sourceSignatureType(implemented.returned())));
        typeVariables(implemented).forEach(definition::addTypeVariable);
        addThrown(definition, method);
        ParameterElement[] parameters = method.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            definition.addParameter(JavaNames.variable(parameters[i].getName()), inSignature(implemented, TypeScriptJavaWildcards.parameter(implemented, i)));
        }
        return definition;
    }

    // A type of the signature of a generic method. What writes the Java source looks inside an array for the type
    // variables of the class alone, and writes one of the method as Object: there, the variables are named.
    static TypeDef inSignature(JavaMethod method, TypeDef type) {
        return method.method().getDeclaredTypeVariables().isEmpty() || !namesArray(type) ? type : JavaSignatures.typeVariableReferencesAsClassNames(type);
    }

    private static boolean namesArray(TypeDef type) {
        return switch (type) {
            case TypeDef.Array ignored -> true;
            case ClassTypeDef.Parameterized parameterized -> parameterized.typeArguments().stream().anyMatch(TypeScriptStubCalls::namesArray);
            default -> false;
        };
    }

    // A method that implements a Java method declares the checked exceptions that one declares. TypeScript has no
    // checked exceptions: what a Java method throws into it goes on to the caller as itself, who can then catch it
    // by its type where it holds the generated type and not the Java interface.
    static void addThrown(MethodDef.MethodDefBuilder definition, MethodElement javaMethod) {
        for (ClassElement thrown : javaMethod.getThrownTypes()) {
            if (!(thrown instanceof GenericPlaceholderElement) && !thrown.isAssignable(RuntimeException.class) && !thrown.isAssignable(Error.class)) {
                definition.addThrows(JavaTypeNames.of(thrown.getName()));
            }
        }
    }

    static void addParameters(MethodDef.MethodDefBuilder definition, MethodElement method, boolean annotated, TypeScriptAnnotationStubs annotations) {
        addParameters(definition, method, annotated, annotations, (parameter, written) -> { });
    }

    static void addParameters(MethodDef.MethodDefBuilder definition, MethodElement method, boolean annotated, TypeScriptAnnotationStubs annotations,
                              BiConsumer<ParameterElement, ParameterDef.ParameterDefBuilder> described) {
        JavaMethod implemented = method instanceof TypeScriptMethodElement written ? written.javaBinding() : null;
        Set<Integer> wildcards = implemented == null ? Set.of() : implemented.erasedParameters();
        ParameterElement[] parameters = method.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            ParameterElement parameter = parameters[i];
            TypeDef type = implemented != null && wildcards.contains(i) ? TypeScriptJavaWildcards.parameter(implemented, i) : JavaSignatures.sourceSignatureType(parameter.getGenericType());
            ParameterDef.ParameterDefBuilder written = ParameterDef.builder(JavaNames.variable(parameter.getName()), type);
            if (annotated && parameter.getNativeType() instanceof Parameter declared) {
                annotations.reflected(declared.annotations(), ElementType.PARAMETER).forEach(written::addAnnotation);
            }
            described.accept(parameter, written);
            definition.addParameter(written.build());
        }
    }

    static TypeDef.TypeVariable typeVariable(GenericPlaceholderElement placeholder) {
        List<TypeDef> bounds = new ArrayList<>();
        for (ClassElement bound : placeholder.getBounds()) {
            if (!JavaSignatures.isObjectType(bound)) {
                // a bound is written where the variables it names are not all in scope yet
                bounds.add(JavaSignatures.typeVariableReferencesAsClassNames(JavaSignatures.sourceSignatureType(bound, true, Map.of())));
            }
        }
        return TypeDef.variable(placeholder.getVariableName(), bounds);
    }
}
