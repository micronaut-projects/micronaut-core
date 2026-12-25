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
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
        if (isImplementedInJava(dependency)) {
            // The class declares its methods in TypeScript, and says what they are given and return. None of them
            // returns a promise that it does not declare, so all run where they are called.
            for (MethodElement method : dependency.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
                if (method instanceof TypeScriptMethodElement && !method.isPrivate() && !TypeScriptMethodElement.hasRest(method) && isConverted(method)) {
                    calls.add(new BlockingCall(blockingCalls.size() + calls.size(), field, JavaSignatures.sourceSignatureType(dependency), method, true, false));
                }
            }
            blockingCalls.addAll(calls);
            viewResults(calls, blockingCalls, views);
            return calls;
        }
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
        Set<MethodElement> converted = new LinkedHashSet<>(TypeScriptStubGenerator.dataMethods(dependency));
        // so is one that is given a collection of numbers that are no Integer, which the class of the collection hides
        converted.addAll(JavaObjectMethods.givenNumbers(dependency));
        for (MethodElement method : converted) {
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

    private static boolean isImplementedInJava(ClassElement dependency) {
        return dependency instanceof TypeScriptClassElement declared && declared.isImplementedInJava();
    }

    // Whether what a method of a class of TypeScript is given or returns is another value in Java than in JavaScript
    private static boolean isConverted(MethodElement method) {
        if (resultPlan(method) != null || isConverted(TypeScriptStubGenerator.bound(method.getGenericReturnType()))) {
            return true;
        }
        for (ParameterElement parameter : method.getParameters()) {
            if (isConverted(parameter.getGenericType())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isConverted(ClassElement type) {
        return type instanceof TypeScriptClassElement || TypeScriptStubGenerator.isContainer(type) || TypeScriptStubGenerator.mentionsData(type, 0);
    }

    // How what Java returns is copied where a method of a class of TypeScript declares a collection of JavaScript
    private static @Nullable String resultPlan(MethodElement method) {
        return method instanceof TypeScriptMethodElement declared ? declared.getNativeType().returnType().resultPlan() : null;
    }

    // What JavaScript is given for the object of a dependency: the view of it, or the object itself where the class of
    // TypeScript that the dependency names is implemented by another class of TypeScript after all
    static ExpressionDef dependency(ClassElement declared, ExpressionDef dependency, ExpressionDef holder, List<BlockingCall> calls, TypeScriptStubConversions conversions) {
        ExpressionDef view = view(dependency, holder, calls, conversions);
        return isImplementedInJava(declared) ? JS_BLOCKING_METHODS.invokeStatic("unlessBean", TypeDef.OBJECT, view) : view;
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
        // before the calls below are numbered, since the methods of a view are numbered as it is made
        Set<String> viewed = viewedNames(element, supertypes, provided, blockingCalls, views);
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
        // those of a name of which one hands out data in turn, as findAll(Pageable) beside findAll(): which of them a call
        // goes to is told from its arguments, and so is the view of what it returns
        for (ClassElement declared : supertypes) {
            for (MethodElement method : TypeScriptStubGenerator.dataMethods(declared)) {
                if (viewed.contains(method.getName()) && seen.add(erasedSignature(method))) {
                    calls.add(new BlockingCall(blockingCalls.size() + calls.size(), "", type, method, true, false));
                }
            }
        }
        blockingCalls.addAll(calls);
        viewResults(calls, blockingCalls, views);
        return calls;
    }

    // The names of the methods that the framework implements and that the class has from Java, of which one hands out data in
    // turn. What a method returns that the class declares is viewed by its name, see declaredResults.
    private static Set<String> viewedNames(ClassElement element, List<ClassElement> supertypes, Set<String> provided, List<BlockingCall> blockingCalls, List<ResultView> views) {
        Set<String> names = new HashSet<>();
        for (ClassElement declared : supertypes) {
            for (MethodElement method : TypeScriptStubGenerator.dataMethods(declared)) {
                if (provided.contains(method.getName()) && declaredResult(method, blockingCalls, views) != null) {
                    names.add(method.getName());
                }
            }
        }
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method instanceof TypeScriptMethodElement) {
                names.remove(method.getName());
            }
        }
        return names;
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
            DeclaredResult result = declaredResult(call.method(), blockingCalls, views);
            if (result != null) {
                BlockingCall viewed = new BlockingCall(call.number(), call.field(), call.fieldType(), call.method(), call.direct(), result.view(), result.items(), call.single());
                calls.set(i, viewed);
                blockingCalls.set(call.number(), viewed);
            }
        }
    }

    // What the methods the class declares return, by their names, where Java runs them and that hands out data in turn: a page
    // of a method the framework implements for a repository, or that advice runs around. It may be in a promise. Which methods are advised is not known before
    // the Java type of the class is written: the run time asks for the view of those that Java runs.
    static Map<String, DeclaredResult> declaredResults(TypeScriptClassElement element, Set<String> provided, List<BlockingCall> blockingCalls, List<ResultView> views) {
        Map<String, @Nullable DeclaredResult> results = new LinkedHashMap<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (!(method instanceof TypeScriptMethodElement) || method.isPrivate() || method.isAbstract() && !provided.contains(method.getName())) {
                continue;
            }
            DeclaredResult result = declaredResult(method, blockingCalls, views);
            if (results.containsKey(method.getName()) && !Objects.equals(results.get(method.getName()), result)) {
                // two methods of a name that return different types: nothing tells which one was called
                result = null;
            }
            results.put(method.getName(), result);
        }
        results.values().removeIf(Objects::isNull);
        return results;
    }

    // The view of what a method returns or, where it returns a stage, a publisher or a container, of what that holds; null
    // where TypeScript is handed the value as it is
    private static @Nullable DeclaredResult declaredResult(MethodElement method, List<BlockingCall> blockingCalls, List<ResultView> views) {
        ClassElement returned = given(TypeScriptStubGenerator.bound(method.getGenericReturnType()));
        ClassElement item = itemOf(returned);
        int view = resultView(item == null ? returned : item, blockingCalls, views);
        return view < 0 ? null : new DeclaredResult(view, item != null);
    }

    // What a stage or a publisher of any reactive type gives, and any other type as it is. JavaScript is handed the stage
    // or the publisher itself, which it awaits or iterates, and a view of what that gives.
    private static ClassElement given(ClassElement returned) {
        ClassElement item;
        if (returned.isAssignable(TypeScriptStubGenerator.COMPLETION_STAGE)) {
            item = returned.getFirstTypeArgument().orElse(null);
        } else if (returned.isAssignable(TypeScriptStubGenerator.PUBLISHER)) {
            // a type of its own may be generic in more than its items, or not at all
            Map<String, ClassElement> arguments = returned.getTypeArguments(TypeScriptStubGenerator.PUBLISHER);
            item = arguments.isEmpty() ? returned.getFirstTypeArgument().orElse(null) : arguments.values().iterator().next();
        } else if (returned.getName().startsWith("io.reactivex.") || returned.isAssignable("java.util.concurrent.Flow$Publisher")) {
            item = returned.getFirstTypeArgument().orElse(null);
        } else {
            return returned;
        }
        return item == null ? ClassElement.of(Object.class) : given(TypeScriptStubGenerator.bound(item));
    }

    // What a container holds: the value of a map, and not its key
    private static @Nullable ClassElement itemOf(ClassElement returned) {
        return returned.isArray() || !TypeScriptStubGenerator.isContainer(returned) ? null
            : returned.getTypeArguments().values().stream().reduce((first, last) -> last).map(TypeScriptStubGenerator::bound).orElse(null);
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
        return add(returned, signature, blockingCalls, views);
    }

    private static int add(ClassElement type, String signature, List<BlockingCall> blockingCalls, List<ResultView> views) {
        ResultView view = new ResultView(signature, new ArrayList<>());
        views.add(view);
        view.calls().addAll(viewCalls(type, "", blockingCalls, views));
        return views.indexOf(view);
    }

    /**
     * Numbers the view of a Java object that a method of the class is called with, so that TypeScript is given it as
     * it is given one that is injected: an object of a class that a framework implements, one that has blocking
     * methods, and one that hands out the members of an enum. Any other, such as a request that holds data, is handed
     * over as it is: TypeScript reads its data through the Java object, and cannot assign to a copy of it.
     *
     * @param type The type of the parameter
     * @param blockingCalls The calls of the class, which those of the view are added to
     * @param views The views of the class, which the view is added to
     * @return The number of the view, or -1 where TypeScript is handed the object as it is
     */
    static int parameterView(ClassElement type, List<BlockingCall> blockingCalls, List<ResultView> views) {
        if (!isImplementedInJava(type)) {
            // what is awaited or iterated is that to JavaScript as the Java object it is, and an exception is the
            // exception
            if (type instanceof TypeScriptClassElement || type.isPrimitive() || given(type) != type || type.isAssignable(Throwable.class)
                || type.isAssignable(Iterator.class)) {
                return -1;
            }
            // and so is what is called as a function, unless its method blocks
            return JavaObjectMethods.blocking(type).isEmpty() && (isFunctionalInterface(type) || !mentionsEnum(type, 0)) ? -1 : numbered(type, blockingCalls, views);
        }
        return numbered(type, blockingCalls, views);
    }

    private static int numbered(ClassElement type, List<BlockingCall> blockingCalls, List<ResultView> views) {
        String signature = signature(type, 0);
        for (int i = 0; i < views.size(); i++) {
            if (views.get(i).signature().equals(signature)) {
                return i;
            }
        }
        if (views.size() >= MAX_RESULT_VIEWS) {
            return -1;
        }
        int view = add(type, signature, blockingCalls, views);
        if (views.get(view).calls().isEmpty()) {
            // nothing it is given or returns is another value in Java: no method was numbered, nor a view of a result
            views.remove(view);
            return -1;
        }
        return view;
    }

    // Whether an enum of the sources is among the type arguments: its members are other values in Java than in JavaScript
    private static boolean mentionsEnum(ClassElement type, int depth) {
        return depth < 8 && type.getTypeArguments().values().stream()
            .anyMatch(argument -> argument instanceof TypeScriptClassElement && argument.isEnum() || mentionsEnum(argument, depth + 1));
    }

    private static boolean isFunctionalInterface(ClassElement type) {
        return type.isInterface() && type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAbstract()).size() == 1;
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
    static ExpressionDef view(ExpressionDef dependency, ExpressionDef holder, List<BlockingCall> calls, TypeScriptStubConversions conversions) {
        // the generated type calls the methods that have a number, and is not asked where a view has none of them
        ExpressionDef view = calls.stream().anyMatch(call -> call.number() >= 0) ? JS_BLOCKING_METHODS.invokeStatic("of", JS_BLOCKING_BUILDER, dependency, holder)
            : JS_BLOCKING_METHODS.invokeStatic("of", JS_BLOCKING_BUILDER, dependency);
        Set<String> named = new HashSet<>();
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
                ClassElement type = given[i].getGenericType();
                if (returnsLater(call.method().isVarArgs() && i == given.length - 1 ? type.fromArray() : type)) {
                    view = view.invoke("later", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()), ExpressionDef.constant(i));
                }
            }
            for (int i = 0; i < given.length; i++) {
                if (TypeScriptStubConversions.holdsDeclared(given[i].getGenericType(), 0)) {
                    view = view.invoke("given", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()), ExpressionDef.constant(i), conversions.converter(given[i].getGenericType(), 0));
                }
            }
            if (call.method().isVarArgs()) {
                view = view.invoke("varargs", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()));
                if (call.direct() && named.add(call.method().getName())) {
                    for (MethodElement other : others(call.method(), calls)) {
                        List<ExpressionDef> elsewhere = new ArrayList<>();
                        elsewhere.add(ExpressionDef.constant(other.getName()));
                        elsewhere.add(ExpressionDef.constant(other.isVarArgs()));
                        for (ParameterElement parameter : other.getParameters()) {
                            elsewhere.add(TypeScriptStubConversions.classLiteral(parameter.getGenericType()));
                        }
                        view = view.invoke("elsewhere", JS_BLOCKING_BUILDER, elsewhere);
                    }
                }
            }
            if (call.view() >= 0) {
                view = view.invoke(call.items() ? "viewedItems" : "viewed", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()), ExpressionDef.constant(call.view()));
            }
            String plan = resultPlan(call.method());
            if (plan != null && call.view() < 0) {
                view = view.invoke("declared", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()), ExpressionDef.constant(plan));
            }
            if (call.single()) {
                view = view.invoke("single", JS_BLOCKING_BUILDER, ExpressionDef.constant(call.number()));
            }
        }
        return view.invoke("build", JS_BLOCKING_METHODS);
    }

    // The public methods of the name of another that the generated type does not call, of types it can name
    private static List<MethodElement> others(MethodElement method, List<BlockingCall> calls) {
        Set<String> called = new HashSet<>();
        calls.stream().filter(call -> call.number() >= 0).forEach(call -> called.add(erasedSignature(call.method())));
        return method.getOwningType().getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().named(method.getName())).stream()
            .filter(other -> other.isPublic() && !called.contains(erasedSignature(other)))
            .filter(other -> Stream.of(other.getParameters()).allMatch(parameter -> parameter.getType().isPrimitive() || parameter.getType().isPublic())).toList();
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
     * What a method of the class returns.
     *
     * @param view The number of the view of it
     * @param items Whether the view is of what is held by the list, the set, the map or the optional that the method returns
     */
    record DeclaredResult(int view, boolean items) {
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
