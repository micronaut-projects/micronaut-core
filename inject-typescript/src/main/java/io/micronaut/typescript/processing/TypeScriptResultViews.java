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
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;

/**
 * The views JavaScript is given of Java objects, whose blocking methods return promises, and whose methods that take or
 * return data have it converted: which methods a view has, and how the generated type creates it.
 */
@Internal
final class TypeScriptResultViews {

    static final ClassTypeDef JS_BLOCKING_METHODS = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsBlockingMethods");
    private static final ClassTypeDef JS_BLOCKING_BUILDER = ClassTypeDef.of(TypeScriptStubGenerator.RUNTIME_PACKAGE + "JsBlockingMethods.Builder");
    private static final int MAX_RESULT_VIEWS = 32;

    private TypeScriptResultViews() {
    }

    // The methods of a Java object that JavaScript calls through a view of it: the blocking ones, which the view
    // answers with a promise, and those that are given or return data. They are added to the calls of the class,
    // which numbers them. The field is the one of the generated type that keeps the object.
    static List<BlockingCall> viewCalls(ClassElement dependency, String field, List<BlockingCall> blockingCalls, List<ResultView> views) {
        List<BlockingCall> calls = new ArrayList<>();
        List<MethodElement> blockingMethods = JavaObjectMethods.blocking(dependency);
        for (MethodElement method : blockingMethods) {
            calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, false, false));
        }
        // A method marked as giving one result returns a publisher whose type does not say so: it is called through
        // the generated type as well, so that TypeScript is handed what it can await
        List<MethodElement> singleMethods = new ArrayList<>(JavaObjectMethods.single(dependency));
        // A method that is given or returns data is called through the generated type too, on the loop: the
        // build knows the types a generic method only declares as type variables, so a JavaScript object
        // arrives as the Java type of its class and what is returned goes back as a JavaScript object
        for (MethodElement method : TypeScriptStubGenerator.dataMethods(dependency)) {
            if (!blockingMethods.contains(method)) {
                calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, true,
                    singleMethods.remove(method)));
            }
        }
        for (MethodElement method : singleMethods) {
            if (!blockingMethods.contains(method)) {
                calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, true, true));
            }
        }
        for (MethodElement method : JavaObjectMethods.besideBlocking(dependency, blockingMethods)) {
            if (calls.stream().noneMatch(call -> call.method().equals(method))) {
                calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, true, false));
            }
        }
        blockingCalls.addAll(calls);
        viewResults(calls, blockingCalls, views);
        // A bean that a method returns by a type variable of its own, as getBean(Vehicle): the engine calls it, and
        // the view hands TypeScript the object of its loop. Such a name has no number.
        Set<String> called = calls.stream().map(call -> call.method().getName()).collect(Collectors.toSet());
        JavaObjectMethods.returningObjects(dependency, TypeScriptStubGenerator::isContainer, called).forEach(method ->
            calls.add(new BlockingCall(-1, field, JavaSignatures.sourceSignatureType(dependency), method, true, false)));
        return calls;
    }

    // The blocking methods of Java that the framework implements for a class of TypeScript, as a repository has those
    // of the interface it extends. Their declarations say that they return promises, so the JavaScript object calls
    // them as it calls those of a Java object it is given: the arguments are converted on the loop, the method
    // runs on a thread that may block, and what it returns or throws settles a promise.
    // The methods are asked of the Java types the class has them from, and not of the class: a method is otherwise an
    // element of the class of TypeScript, whose Java type is not written yet.
    static List<BlockingCall> providedCalls(TypeDef type, ClassElement element, Set<String> provided, List<BlockingCall> blockingCalls, List<ResultView> views) {
        List<BlockingCall> calls = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<ClassElement> supertypes = javaSupertypes(element);
        List<MethodElement> blockingMethods = new ArrayList<>();
        for (ClassElement declared : supertypes) {
            for (MethodElement method : JavaObjectMethods.blocking(declared)) {
                if (!method.isStatic() && provided.contains(method.getName()) && seen.add(erasedSignature(method))) {
                    blockingMethods.add(method);
                    calls.add(new BlockingCall(blockingCalls.size() + calls.size(), "", type, method, false, false));
                }
            }
        }
        // the others of the same names, which another of the interfaces may declare
        for (ClassElement declared : supertypes) {
            List<MethodElement> single = JavaObjectMethods.single(declared);
            for (MethodElement method : JavaObjectMethods.besideBlocking(declared, blockingMethods)) {
                if (seen.add(erasedSignature(method))) {
                    calls.add(new BlockingCall(blockingCalls.size() + calls.size(), "", type, method, true, single.contains(method)));
                }
            }
        }
        blockingCalls.addAll(calls);
        viewResults(calls, blockingCalls, views);
        return calls;
    }

    // The name of a method and the types of its parameters, where an array is told from what it holds
    private static String erasedSignature(MethodElement method) {
        return method.getName() + Arrays.stream(method.getParameters())
            .map(parameter -> parameter.getType().getName() + "[]".repeat(parameter.getType().getArrayDimensions())).toList();
    }

    // The Java interfaces a class of TypeScript implements, those of the classes of TypeScript it extends, and those
    // an interface of TypeScript it implements extends
    private static List<ClassElement> javaSupertypes(ClassElement element) {
        List<ClassElement> found = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (ClassElement current = element; current instanceof TypeScriptClassElement && visited.add(current.getName()); current = current.getSuperType().orElse(null)) {
            javaInterfaces(current, found, visited);
        }
        return found;
    }

    private static void javaInterfaces(ClassElement type, List<ClassElement> found, Set<String> visited) {
        for (ClassElement implemented : type.getInterfaces()) {
            if (!(implemented instanceof TypeScriptClassElement)) {
                found.add(implemented);
            } else if (visited.add(implemented.getName())) {
                javaInterfaces(implemented, found, visited);
            }
        }
    }

    // A method may return a Java object that hands out data in turn, as a repository returns a page. The type
    // the method declares names the data class, so its methods are numbered too, and TypeScript is given a
    // view of what was returned. The number of a call is its place among the calls of the class.
    private static void viewResults(List<BlockingCall> calls, List<BlockingCall> blockingCalls, List<ResultView> views) {
        for (int i = 0; i < calls.size(); i++) {
            BlockingCall call = calls.get(i);
            ClassElement returned = TypeScriptStubGenerator.bound(call.method().getGenericReturnType());
            // what a container holds: the value of a map, and not its key
            ClassElement item = returned.isArray() || !TypeScriptStubGenerator.isContainer(returned) ? null
                : returned.getTypeArguments().values().stream().reduce((first, last) -> last).map(TypeScriptStubGenerator::bound).orElse(null);
            int view = resultView(item == null ? returned : item, blockingCalls, views);
            if (view >= 0) {
                BlockingCall viewed = new BlockingCall(call.number(), call.field(), call.fieldType(), call.method(), call.direct(), view, item != null, call.single());
                calls.set(i, viewed);
                blockingCalls.set(call.number(), viewed);
            }
        }
    }

    // The number of the view of what a method returns, or -1 where TypeScript is handed the value as it is: data and
    // what holds it are converted, and an object of a type that names no data class hands none out
    private static int resultView(ClassElement returned, List<BlockingCall> blockingCalls, List<ResultView> views) {
        String name = returned.getName();
        if (returned instanceof TypeScriptClassElement || returned instanceof GenericPlaceholderElement || returned.isPrimitive() || returned.isArray()
            || TypeScriptStubGenerator.isContainer(returned) || TypeScriptStubGenerator.SCALARS.contains(name) || name.equals(Object.class.getName())
            || name.equals(TypeScriptStubGenerator.COMPLETION_STAGE) || name.equals(TypeScriptStubGenerator.COMPLETABLE_FUTURE) || name.equals(TypeScriptStubGenerator.PUBLISHER) || !TypeScriptStubGenerator.mentionsData(returned, 0)) {
            return -1;
        }
        String signature = signature(returned, 0);
        for (int i = 0; i < views.size(); i++) {
            if (views.get(i).signature().equals(signature)) {
                // also while its methods are still being numbered: a type whose method returns the type again
                return i;
            }
        }
        if (views.size() >= MAX_RESULT_VIEWS
            || JavaObjectMethods.blocking(returned).isEmpty() && TypeScriptStubGenerator.dataMethods(returned).isEmpty() && JavaObjectMethods.single(returned).isEmpty()) {
            return -1;
        }
        ResultView view = new ResultView(signature, new ArrayList<>());
        views.add(view);
        view.calls().addAll(viewCalls(returned, "", blockingCalls, views));
        return views.indexOf(view);
    }

    private static String signature(ClassElement type, int depth) {
        StringBuilder text = new StringBuilder(type.getName());
        if (depth < 8 && !type.getTypeArguments().isEmpty()) {
            text.append('<');
            for (ClassElement argument : type.getTypeArguments().values()) {
                text.append(signature(argument, depth + 1)).append(',');
            }
            text.append('>');
        }
        return text.toString();
    }

    // What JavaScript is given for a Java object: a view of it whose blocking methods return promises, and whose
    // methods that take or return data have it converted
    static ExpressionDef view(ExpressionDef dependency, ExpressionDef holder, List<BlockingCall> calls) {
        // the generated type calls the methods that have a number, and is not asked where a view has none of them
        ExpressionDef view = calls.stream().anyMatch(call -> call.number() >= 0) ? JS_BLOCKING_METHODS.invokeStatic("of", JS_BLOCKING_BUILDER, dependency, holder)
            : JS_BLOCKING_METHODS.invokeStatic("of", JS_BLOCKING_BUILDER, dependency);
        for (BlockingCall call : calls) {
            if (call.number() < 0) {
                view = view.invoke("returning", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.method().getName()));
                continue;
            }
            List<ExpressionDef> description = new ArrayList<>();
            description.add(ExpressionDef.constant(call.method().getName()));
            description.add(ExpressionDef.constant(call.number()));
            for (ParameterElement parameter : call.method().getParameters()) {
                description.add(TypeScriptStubConversions.classLiteral(parameter.getGenericType()));
            }
            view = view.invoke(call.direct() ? "direct" : "method", JS_BLOCKING_BUILDER, description);
            ParameterElement[] given = call.method().getParameters();
            for (int i = 0; i < given.length && !call.direct(); i++) {
                if (returnsLater(given[i].getGenericType())) {
                    view = view.invoke("later", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()), ExpressionDef.constant(i));
                }
            }
            if (call.view() >= 0) {
                view = view.invoke(call.items() ? "viewedItems" : "viewed", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()), ExpressionDef.constant(call.view()));
            }
            if (call.single()) {
                view = view.invoke("single", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()));
            }
        }
        return view.invoke("build", JS_BLOCKING_METHODS);
    }

    // Whether a type is a functional interface whose method returns a stage, by its type arguments too: a supplier of one
    private static boolean returnsLater(ClassElement type) {
        if (!type.isInterface()) {
            return false;
        }
        List<MethodElement> methods = type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAbstract());
        return methods.size() == 1 && methods.get(0).getGenericReturnType().isAssignable(CompletionStage.class);
    }

    /**
     * One blocking method of a Java object a constructor is given.
     *
     * @param number The number the generated type knows the method by
     * @param field The field of the generated type that keeps the Java object
     * @param fieldType The type of the field
     * @param method The method
     * @param direct Whether the method runs on the event loop, because it does not block and is only called through
     *     the generated type for the data it is given or returns
     * @param view The number of the view TypeScript is given of what the method returns, or -1 where it is handed
     *     the value
     * @param items Whether the view is of what is held by the list, the set, the map or the optional that the method returns
     * @param single Whether the method returns a publisher that is marked as giving one result
     */
    record BlockingCall(int number, String field, TypeDef fieldType, MethodElement method, boolean direct, int view, boolean items, boolean single) {

        BlockingCall(int number, String field, TypeDef fieldType, MethodElement method, boolean direct, boolean single) {
            this(number, field, fieldType, method, direct, -1, false, single);
        }
    }

    /**
     * A type that a method of a Java object returns, whose objects hand out data in turn.
     *
     * @param signature The type with its type arguments, which tells it from the same type with others
     * @param calls The methods of the type that TypeScript calls through a view of the object
     */
    record ResultView(String signature, List<BlockingCall> calls) {
    }
}
