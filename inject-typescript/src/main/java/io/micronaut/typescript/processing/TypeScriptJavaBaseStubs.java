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

import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.ParameterDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.processing.TypeScriptClassElement.JavaMethod;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generates Java base-class interop members for TypeScript classes that extend a Java class: {@code super} bridge
 * methods, {@code super(...)} constructor forwarding, {@code micronautAdopt}, and {@code JsBean.extending} metadata.
 */
@Internal
final class TypeScriptJavaBaseStubs {

    private static final Map<String, String> PRIMITIVES = Map.of("java.lang.Byte", "byte", "java.lang.Short", "short", "java.lang.Integer", "int",
        "java.lang.Long", "long", "java.lang.Float", "float", "java.lang.Double", "double");
    private static final String SUPER_PREFIX = "micronautSuper$";
    private static final String SUPER_VARARGS_PREFIX = "micronautSuperVarargs$";
    private static final String ON_CREATED = "onCreated";
    // how the name of an inherited method is told the number of parameters of an overload: one that takes varargs,
    // and one that does not (JsBean.extending reads them)
    private static final String VARARGS_ARITY = "/";
    private static final String FIXED_ARITY = "#";

    private TypeScriptJavaBaseStubs() {
    }

    static void addBridges(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, ClassElement javaBase,
                           Set<String> javaMethods, Map<String, Set<String>> arities) {
        Set<String> bridged = new HashSet<>();
        List<JavaMethod> bridges = new ArrayList<>();
        boolean toldByJava = element.directJavaBase() != null && javaBase.isAssignable(BeanCreatedEventListener.class)
            && TypeScriptStubGenerator.declaredMethods(element).stream().noneMatch(method -> method.getName().equals(ON_CREATED));
        for (MethodElement method : JavaObjectMethods.members(javaBase, ElementQuery.ALL_METHODS)) {
            if (method.isStatic() || method.isAbstract() || !(method.isPublic() || method.isProtected()) || SourceVersion.isKeyword(method.getName())
                || method.getDeclaringType().getName().equals(Object.class.getName())
                // a name with a $ is a placeholder to what writes the Java source, and is left to Java
                || method.getName().indexOf('$') >= 0) {
                continue;
            }
            javaMethods.add(method.getName());
            arities.computeIfAbsent(method.getName(), ignored -> new LinkedHashSet<>())
                .add((method.isVarArgs() ? VARARGS_ARITY : FIXED_ARITY) + method.getParameters().length);
            if (element.directJavaBase() != null && bridged.add(erasedSignature(method))) {
                JavaMethod inherited = new JavaMethod(element.environment, method, TypeScriptClassElement.typeArguments(javaBase, method));
                bridges.add(inherited);
                builder.addMethod(superBridge(SUPER_PREFIX, inherited, method.getParameters().length, false));
                if (toldByJava && !method.isFinal() && method.getName().equals(ON_CREATED) && method.getParameters().length == 1
                    && method.getParameters()[0].getType().getName().equals(BeanCreatedEvent.class.getName())) {
                    builder.addMethod(listener(inherited));
                }
            }
        }
        addVarargsBridges(builder, bridges, bridged);
    }

    // JavaScript packs what a call gives an overload with varargs into an array, but not where another overload takes as
    // many parameters as the call gives: which of the two is meant depends on the types, as for add(Component...) and
    // add(Collection<Component>). A bridge that takes the arguments one by one leaves that to the choice of an overload.
    // An array that JavaScript packed is a collection and an object as well, so a bridge that no other overload shares its
    // name with takes it.
    private static void addVarargsBridges(ClassDef.ClassDefBuilder builder, List<JavaMethod> bridges, Set<String> bridged) {
        for (JavaMethod varargs : bridges) {
            if (!varargs.method().isVarArgs()) {
                continue;
            }
            int count = varargs.method().getParameters().length;
            List<ParameterElement[]> overloads = bridges.stream().map(JavaMethod::method)
                .filter(other -> !other.isVarArgs() && other.getName().equals(varargs.method().getName())).map(MethodElement::getParameters).toList();
            if (!overloads.isEmpty()) {
                builder.addMethod(superBridge(SUPER_VARARGS_PREFIX, varargs, count, false));
            }
            overloads.stream().map(parameters -> parameters.length).distinct().filter(given -> given >= count - 1).forEach(given -> {
                List<ClassElement> types = spread(varargs, given);
                if (overloads.stream().allMatch(parameters -> leaves(parameters, types)) && bridged.add(erasedSignature(varargs.method().getName(), types))) {
                    builder.addMethod(superBridge(SUPER_PREFIX, varargs, given, true));
                }
            });
        }
    }

    // The types of as many arguments of a method with varargs, as the class has them
    private static List<ClassElement> spread(JavaMethod varargs, int count) {
        int last = varargs.method().getParameters().length - 1;
        List<ClassElement> types = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            types.add(i < last ? varargs.parameter(i) : varargs.parameter(last).fromArray());
        }
        return types;
    }

    // Whether an overload without varargs is still the one that is found for what it takes, as Java prefers it, next to a
    // bridge that takes the arguments one by one: no call fits both, or each type of the overload is the more specific one
    private static boolean leaves(ParameterElement[] overload, List<ClassElement> arguments) {
        if (overload.length != arguments.size()) {
            return true;
        }
        boolean preferred = true;
        for (int i = 0; i < overload.length; i++) {
            ClassElement taken = overload[i].getType();
            ClassElement given = arguments.get(i);
            // a number of JavaScript fits any type of number
            boolean numbers = isNumber(taken) && isNumber(given);
            boolean moreSpecific = !numbers && taken.isAssignable(given);
            if (!moreSpecific && !numbers && !given.isAssignable(taken)) {
                return true;
            }
            preferred &= moreSpecific;
        }
        return preferred;
    }

    private static boolean isNumber(ClassElement type) {
        return !type.isArray() && (type.isPrimitive() ? !type.getName().equals("boolean") && !type.getName().equals("char") : type.isAssignable(Number.class));
    }

    static void addAdoptMethod(ClassDef.ClassDefBuilder builder, TypeScriptClassElement element, String modulePath, String exportName,
                               List<ClassElement> javaParameterTypes, List<TypeDef> javaParameterDefs, Set<String> javaMethods, Map<String, Set<String>> arities) {
        // Where TypeScript creates an object of the class with new, the JavaScript object comes first. Its Java
        // object is created as the constructor calls super(), with what the constructor passes: the constructor
        // of the Java class is the one the build chose, and is handed the values as it takes them.
        ClassTypeDef thisType = JavaTypeNames.of(element.getName());
        builder.addMethod(MethodDef.builder(TypeScriptStubGenerator.ADOPT).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .addParameter(ParameterDef.of("object", TypeScriptStubGenerator.VALUE)).addParameter(ParameterDef.of("arguments", TypeScriptStubGenerator.VALUE)).returns(thisType)
            .buildStatic(parameters -> {
                List<ExpressionDef> values = new ArrayList<>();
                values.add(TypeScriptStubGenerator.MARKER.getStaticField("BY_SUBCLASS", TypeScriptStubGenerator.MARKER));
                for (int i = 0; i < javaParameterTypes.size(); i++) {
                    values.add(TypeScriptStubGenerator.JS_CONVERSIONS.invokeStatic("argument", TypeDef.OBJECT, parameters.get(1), ExpressionDef.constant(i),
                            TypeScriptStubConversions.classLiteral(javaParameterTypes.get(i)))
                        .cast(javaParameterDefs.get(i)));
                }
                // the object is told the methods of the Java class as one Java creates is, with the numbers of
                // parameters of a name that has an overload with varargs
                return thisType.instantiate(values).newLocal("adopted", adopted -> StatementDef.multi(
                    adopted.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN).assign(TypeScriptStubGenerator.JS_BEAN.invokeStatic("ofObject", TypeScriptStubGenerator.JS_BEAN,
                        parameters.get(0), ExpressionDef.constant(modulePath), ExpressionDef.constant(exportName), adopted)
                        .invoke("extending", TypeScriptStubGenerator.JS_BEAN, extended(adopted, javaMethods, arities))),
                    adopted.returning()));
            }));
    }

    static String erasedSignature(MethodElement method) {
        return erasedSignature(method.getName(), Arrays.stream(method.getParameters()).map(ParameterElement::getType).toList());
    }

    private static String erasedSignature(String name, List<ClassElement> parameters) {
        StringBuilder signature = new StringBuilder(name).append('(');
        for (ClassElement parameter : parameters) {
            signature.append(parameter.getName()).append(parameter.getArrayDimensions()).append(',');
        }
        return signature.append(')').toString();
    }

    // Calls the constructor of the Java class, or the constructor of the generated type of the class in between that
    // hands the arguments on to it
    static StatementDef javaSuperCall(VariableDef.Super superRef, boolean stubSuperclass, List<TypeDef> types, List<? extends ExpressionDef> arguments) {
        if (!stubSuperclass) {
            return superRef.invokeSuperConstructor(types, arguments.toArray(ExpressionDef[]::new));
        }
        List<TypeDef> withMarker = new ArrayList<>();
        withMarker.add(TypeScriptStubGenerator.MARKER);
        withMarker.addAll(types);
        List<ExpressionDef> values = new ArrayList<>();
        values.add(TypeScriptStubGenerator.MARKER.getStaticField("BY_SUBCLASS", TypeScriptStubGenerator.MARKER));
        values.addAll(arguments);
        return superRef.invokeSuperConstructor(withMarker, values.toArray(ExpressionDef[]::new));
    }

    // What super() of the TypeScript constructor passes, as the Java constructor takes it: a parameter of the
    // constructor, as the number Java asks for where both are numbers, or a literal
    static List<ExpressionDef> javaArguments(List<SuperArgument> passed, List<ClassElement> types, ParameterElement[] own, List<? extends ExpressionDef> parameters) {
        List<ExpressionDef> arguments = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            ClassElement target = types.get(i);
            SuperArgument argument = i < passed.size() ? passed.get(i) : new SuperArgument(SuperArgument.Kind.NULL, "undefined");
            String primitive = PRIMITIVES.getOrDefault(target.getName(), target.getName());
            boolean number = JavaSuperConstructor.isNumber(target) && !target.getName().equals("java.lang.Number");
            arguments.add(switch (argument.kind()) {
                case STRING -> ExpressionDef.constant(argument.text());
                case BOOLEAN -> ExpressionDef.constant(Boolean.parseBoolean(argument.text()));
                case NUMBER -> number ? ExpressionDef.constant(numberOf(argument.text())).cast(TypeDef.primitive(primitive)) : ExpressionDef.constant(numberOf(argument.text()));
                case PARAMETER -> {
                    ExpressionDef handedOn = ExpressionDef.nullValue();
                    boolean erased = false;
                    for (int index = 0; index < own.length && index < parameters.size(); index++) {
                        if (own[index].getName().equals(argument.text())) {
                            ClassElement given = own[index].getType();
                            erased = mayDifferInAny(target, own[index].getGenericType());
                            handedOn = number && given.isPrimitive() && !given.getName().equals(primitive) ? parameters.get(index).cast(TypeDef.primitive(primitive)) : parameters.get(index);
                        }
                    }
                    yield erased ? handedOn.cast(withoutArguments(target)) : handedOn;
                }
                default -> target.isPrimitive() && target.getArrayDimensions() == 0
                    ? target.getName().equals("boolean") ? ExpressionDef.constant(false) : ExpressionDef.constant(0).cast(TypeDef.primitive(target.getName()))
                    : ExpressionDef.nullValue();
            });
        }
        return arguments;
    }

    // Whether a type is the one Java takes but for a type argument that is any in TypeScript, an Object to Java:
    // List<Provider<Request<any>>> is no List<Provider<Request<?>>>, so Java is handed the list without its arguments
    private static boolean mayDifferInAny(ClassElement target, ClassElement given) {
        return namesObject(given) && agrees(target, given);
    }

    private static boolean agrees(ClassElement target, ClassElement given) {
        if (!target.getName().equals(given.getName()) || target.getArrayDimensions() != given.getArrayDimensions()) {
            return false;
        }
        Map<String, ClassElement> arguments = given.getTypeArguments();
        return target.getTypeArguments().entrySet().stream().allMatch(entry -> {
            ClassElement argument = arguments.get(entry.getKey());
            return argument != null && (JavaSignatures.isObjectType(argument) || agrees(entry.getValue(), argument));
        });
    }

    private static boolean namesObject(ClassElement type) {
        return type.getTypeArguments().values().stream().anyMatch(argument -> JavaSignatures.isObjectType(argument) || namesObject(argument));
    }

    // What JsBean.extending is given: the Java object, the names of the methods of the Java class, and where a name
    // has an overload that takes varargs, the numbers of parameters of each. A bridge has an array where the Java
    // method has varargs, which no model of a Java method can declare: JavaScript packs what a call gives beyond
    // them into the array.
    static List<ExpressionDef> extended(ExpressionDef object, Set<String> javaMethods, Map<String, Set<String>> arities) {
        List<ExpressionDef> named = new ArrayList<>();
        named.add(object);
        javaMethods.forEach(name -> named.add(ExpressionDef.constant(name)));
        arities.forEach((name, counts) -> {
            if (counts.stream().anyMatch(count -> count.startsWith(VARARGS_ARITY))) {
                counts.forEach(count -> named.add(ExpressionDef.constant(name + count)));
            }
        });
        return named;
    }

    // Calls a method of the Java class the generated type extends, as the Java class implements it. One that is spread
    // takes what its varargs are given one by one, as many as make the number of its parameters.
    private static MethodDef superBridge(String prefix, JavaMethod inherited, int count, boolean spread) {
        MethodElement method = inherited.method();
        Set<Integer> erasedParameters = inherited.erasedParameters();
        ClassElement returned = method.getGenericReturnType();
        TypeDef returns = erasedParameters.contains(TypeScriptMethodElement.RETURN_TYPE) ? withoutArguments(returned)
            : TypeScriptStubCalls.inSignature(inherited, JavaSignatures.sourceSignatureType(inherited.returned()));
        MethodDef.MethodDefBuilder definition = MethodDef.builder(prefix + method.getName()).addModifiers(Modifier.PUBLIC).returns(returns);
        TypeScriptStubCalls.typeVariables(inherited).forEach(definition::addTypeVariable);
        ParameterElement[] declared = method.getParameters();
        boolean erased = erasedParameters.stream().anyMatch(index -> index >= 0);
        int last = declared.length - 1;
        for (int i = 0; i < count; i++) {
            if (spread && i >= last) {
                definition.addParameter("argument" + i, withoutArguments(inherited.parameter(last).fromArray()));
                continue;
            }
            ClassElement parameterType = declared[i].getGenericType();
            // a wildcard bounded by what the class passes as a type argument, as in Function<? super K, ? extends V>,
            // has no element of its own: the parameter is the type without its arguments
            definition.addParameter("argument" + i, erasedParameters.contains(i) ? withoutArguments(parameterType)
                : TypeScriptStubCalls.inSignature(inherited, JavaSignatures.sourceSignatureType(inherited.parameter(i))));
        }
        for (ClassElement thrown : method.getThrownTypes()) {
            definition.addThrows(JavaTypeNames.of(thrown.getName()));
        }
        return definition.build((aThis, parameters) -> {
            List<ExpressionDef> arguments = new ArrayList<>(parameters);
            if (spread) {
                List<ExpressionDef> rest = arguments.subList(last, count);
                ExpressionDef packed = withoutArguments(inherited.parameter(last).fromArray()).array().instantiate(List.copyOf(rest));
                if (!erasedParameters.contains(last)) {
                    // no array of List<T> or of T can be created, only cast to: given one without its arguments, Java would
                    // take what the method returns to be erased
                    packed = packed.cast(JavaSignatures.typeVariableReferencesAsClassNames(JavaSignatures.sourceSignatureType(inherited.parameter(last))));
                }
                rest.clear();
                arguments.add(packed);
            }
            ExpressionDef.InvokeInstanceMethod call = aThis.superRef().invoke(method.getName(), erased && !method.getReturnType().isVoid() ? TypeDef.OBJECT : returns, arguments);
            if (method.getReturnType().isVoid()) {
                return call;
            }
            // what a method returns that is given a type without its arguments is erased too. The type variables of the
            // method are named: a cast is written without the method in scope, as the bounds of its variables are
            return (erased ? call.cast(JavaSignatures.typeVariableReferencesAsClassNames(returns)) : call).returning();
        });
    }

    // The method of the Java class that is told of the beans that are created. It may call what TypeScript overrides, on
    // an object that nobody but the event says the event loops of
    private static MethodDef listener(JavaMethod inherited) {
        return TypeScriptStubCalls.javaSignature(inherited).build((aThis, parameters) -> StatementDef.multi(
            aThis.field(TypeScriptStubGenerator.BEAN, TypeScriptStubGenerator.JS_BEAN).invoke("listening", TypeDef.VOID, parameters.get(0)),
            aThis.superRef().invoke(ON_CREATED, JavaSignatures.sourceSignatureType(inherited.returned()), parameters).returning()));
    }

    private static TypeDef withoutArguments(ClassElement type) {
        TypeDef erased = type.isPrimitive() ? TypeDef.primitive(type.getName()) : JavaTypeNames.of(type.getName());
        return type.isArray() ? erased.array(type.getArrayDimensions()) : erased;
    }

    private static double numberOf(String literal) {
        String digits = literal.replace("_", "");
        try {
            return digits.startsWith("0x") || digits.startsWith("0X") ? Long.decode(digits) : Double.parseDouble(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
