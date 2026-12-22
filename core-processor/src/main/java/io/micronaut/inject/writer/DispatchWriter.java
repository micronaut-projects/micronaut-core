/*
 * Copyright 2017-2021 original authors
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
package io.micronaut.inject.writer;

import io.micronaut.context.AbstractExecutableMethodsDefinition;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.sourcegen.model.FieldDef;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.ExceptionUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import javax.lang.model.element.Modifier;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/**
 * Switch based dispatch writer.
 *
 * @author Denis Stepanov
 * @since 4.7
 */
@Internal
@NullUnmarked
public final class DispatchWriter implements ClassOutputWriter {

    private static final Method GET_ACCESSIBLE_TARGET_METHOD = ReflectionUtils.getRequiredInternalMethod(
        AbstractExecutableMethodsDefinition.class,
        "getAccessibleTargetMethodByIndex",
        int.class
    );

    private static final MethodDef UNKNOWN_DISPATCH_AT_INDEX = MethodDef.builder("unknownDispatchAtIndexException")
        .addParameter("index", int.class)
        .returns(RuntimeException.class)
        .build();

    private static final MethodDef DISPATCH_ONE_METHOD = MethodDef.builder("dispatchOne")
        .addParameters(int.class, Object.class, Object.class)
        .returns(Object.class)
        .build();

    private static final MethodDef DISPATCH_ONE_VOID_METHOD = MethodDef.builder("dispatchOneVoid")
        .addParameters(int.class, Object.class, Object.class)
        .returns(TypeDef.VOID)
        .build();

    private static final Method GET_TARGET_METHOD = ReflectionUtils.getRequiredInternalMethod(
        AbstractExecutableMethodsDefinition.class,
        "getTargetMethodByIndex",
        int.class
    );

    private static final Method DISPATCH_METHOD = ReflectionUtils.getRequiredInternalMethod(
        AbstractExecutableMethodsDefinition.class,
        "dispatch",
        int.class,
        Object.class,
        Object[].class
    );

    private static final ClassTypeDef TYPE_REFLECTION_UTILS = ClassTypeDef.of(ReflectionUtils.class);

    private static final ClassTypeDef TYPE_EXCEPTION_UTILS = ClassTypeDef.of(ExceptionUtils.class);

    private static final Method METHOD_SNEAKY_THROW = ReflectionUtils.getRequiredInternalMethod(ExceptionUtils.class, "sneakyThrow", Throwable.class);

    private static final Method METHOD_GET_REQUIRED_METHOD = ReflectionUtils.getRequiredInternalMethod(ReflectionUtils.class, "getRequiredMethod", Class.class, String.class, Class[].class);

    private static final Method METHOD_INVOKE_METHOD = ReflectionUtils.getRequiredInternalMethod(ReflectionUtils.class, "invokeMethod", Object.class, java.lang.reflect.Method.class, Object[].class);

    private static final Method METHOD_INVOKE_METHOD_PROPAGATING = ReflectionUtils.getRequiredInternalMethod(ReflectionUtils.class, "invokeMethodPropagating", Object.class, java.lang.reflect.Method.class, Object[].class);

    private static final Method METHOD_GET_FIELD_VALUE =
        ReflectionUtils.getRequiredInternalMethod(ReflectionUtils.class, "getField", Class.class, String.class, Object.class);

    private static final Method METHOD_SET_FIELD_VALUE = ReflectionUtils.getRequiredInternalMethod(ReflectionUtils.class, "setField", Class.class, String.class, Object.class, Object.class);

    private static final Map<TypeDef.Primitive, PrimitiveDispatchData> PRIMITIVE_DISPATCH_DATA = Map.of(
        TypeDef.Primitive.BOOLEAN, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_BOOLEAN),
        TypeDef.Primitive.BYTE, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_BYTE),
        TypeDef.Primitive.SHORT, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_SHORT),
        TypeDef.Primitive.CHAR, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_CHAR),
        TypeDef.Primitive.INT, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_INT),
        TypeDef.Primitive.LONG, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_LONG),
        TypeDef.Primitive.FLOAT, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_FLOAT),
        TypeDef.Primitive.DOUBLE, new PrimitiveDispatchData(ClassUtils.PRIMITIVE_TYPE_NAME_DOUBLE)
    );

    private final List<DispatchTarget> dispatchTargets = new ArrayList<>();

    private boolean hasInterceptedMethod;

    private final String thisType;
    @Nullable
    private ClassElement thisTypeElement;

    private final boolean propagateReflectiveExceptions;

    private final Map<String, Integer> executableMethodIndexes = new LinkedHashMap<>();
    private final Map<Integer, MethodElement> bridgeMethods = new LinkedHashMap<>();

    private BiFunction<VariableDef.This, VariableDef.MethodParameter, StatementDef> unknownDispatchHandler =
        (aThis, methodIndex) -> aThis.invoke(UNKNOWN_DISPATCH_AT_INDEX, methodIndex).doThrow();

    public DispatchWriter(String thisType) {
        this(thisType, false);
    }

    /**
     * @param thisType                      The type of the generated class
     * @param propagateReflectiveExceptions Whether a method dispatched through reflection throws what the method
     *                                      threw, as a directly dispatched method does, instead of wrapping it in an
     *                                      {@link io.micronaut.core.reflect.exception.InvocationException}
     * @since 5.2.1
     */
    public DispatchWriter(String thisType, boolean propagateReflectiveExceptions) {
        this.thisType = thisType;
        this.propagateReflectiveExceptions = propagateReflectiveExceptions;
    }

    private ClassElement getThisTypeElement() {
        ClassElement element = this.thisTypeElement;
        if (element == null) {
            element = ClassElement.of(thisType);
            this.thisTypeElement = element;
        }
        return element;
    }

    /**
     * Adds new set field dispatch target.
     *
     * @param beanField The field
     * @return the target index
     */
    public int addSetField(FieldElement beanField) {
        if (beanField.isReflectionRequired(getThisTypeElement())) {
            return addDispatchTarget(new FieldSetReflectionDispatchTarget(beanField));
        }
        return addDispatchTarget(new FieldSetDispatchTarget(beanField));
    }

    /**
     * Adds new get field dispatch target.
     *
     * @param beanField The field
     * @return the target index
     */
    public int addGetField(FieldElement beanField) {
        if (beanField.isReflectionRequired(getThisTypeElement())) {
            return addDispatchTarget(new FieldGetReflectionDispatchTarget(beanField));
        }

        return addDispatchTarget(new FieldGetDispatchTarget(beanField));
    }

    /**
     * Adds a dispatch target reading a field hidden by a field of the same name in a sub class: the field is
     * read through the class declaring it, where a read through the owning type finds the field hiding it.
     * The generated code names the declaring class, so the field can only be read when that class is
     * accessible from the generated type.
     *
     * @param beanField The hidden field
     * @return The dispatch index, or -1 when the declaring class cannot be named
     * @since 5.2.0
     */
    public int addGetHiddenField(FieldElement beanField) {
        ClassElement declaringType = beanField.getDeclaringType();
        if (!isAccessibleType(declaringType)) {
            return -1;
        }
        if (beanField.isReflectionRequired(getThisTypeElement())) {
            return addDispatchTarget(new FieldGetReflectionDispatchTarget(beanField, declaringType));
        }
        return addDispatchTarget(new FieldGetDispatchTarget(beanField, declaringType));
    }

    /**
     * Adds a dispatch target writing a field hidden by a field of the same name in a sub class: the field is
     * written through the class declaring it, see {@link #addGetHiddenField(FieldElement)}.
     *
     * @param beanField The hidden field
     * @return The dispatch index, or -1 when the declaring class cannot be named
     * @since 5.3.0
     */
    public int addSetHiddenField(FieldElement beanField) {
        ClassElement declaringType = beanField.getDeclaringType();
        if (!isAccessibleType(declaringType)) {
            return -1;
        }
        if (beanField.isReflectionRequired(getThisTypeElement())) {
            return addDispatchTarget(new FieldSetReflectionDispatchTarget(beanField, declaringType));
        }
        return addDispatchTarget(new FieldSetDispatchTarget(beanField, declaringType));
    }

    /**
     * Whether the generated type can name a type: a public one, its enclosing types included, or one of
     * the package of the generated type.
     */
    private boolean isAccessibleType(ClassElement type) {
        if (type.getPackageName().equals(NameUtils.getPackageName(thisType))) {
            return true;
        }
        for (ClassElement current = type; current != null; current = current.getEnclosingType().orElse(null)) {
            if (!current.isPublic()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Adds new method dispatch target.
     *
     * @param declaringType The declaring type
     * @param methodElement The method element
     * @return the target index
     */
    public int addMethod(TypedElement declaringType, MethodElement methodElement) {
        return addMethod(declaringType, methodElement, false);
    }

    /**
     * Adds new method dispatch target.
     *
     * @param declaringType  The declaring type
     * @param methodElement  The method element
     * @param useOneDispatch If method should be dispatched using "dispatchOne"
     * @return the target index
     */
    public int addMethod(TypedElement declaringType, MethodElement methodElement, boolean useOneDispatch) {
        DispatchTarget dispatchTarget = findDispatchTarget(declaringType, methodElement, useOneDispatch);
        return addDispatchTarget(dispatchTarget);
    }

    /**
     * Ensures a dispatch target exists for the given method and returns its index.
     *
     * @param declaringType  The declaring type
     * @param methodElement  The method element
     * @return The dispatch index
     */
    public int addOrGetMethod(TypedElement declaringType, MethodElement methodElement) {
        String key = methodKey(methodElement);
        Integer index = executableMethodIndexes.get(key);
        if (index != null) {
            return index;
        }
        int dispatchIndex = addMethod(declaringType, methodElement);
        executableMethodIndexes.put(key, dispatchIndex);
        return dispatchIndex;
    }

    /**
     * Ensures an intercepted dispatch entry exists for the given method and returns its index.
     *
     * @param declaringType The declaring type
     * @param methodElement The method element
     * @param proxyMethod   The proxyMethod
     * @return The dispatch index for the intercepted entry
     */
    public int addOrGetInterceptedMethod(TypedElement declaringType,
                                         MethodElement methodElement,
                                         MethodElement proxyMethod) {
        hasInterceptedMethod = true;
        int dispatchIndex = addOrGetMethod(declaringType, methodElement);
        bridgeMethods.put(dispatchIndex, proxyMethod);
        return dispatchIndex;
    }

    private DispatchTarget findDispatchTarget(TypedElement declaringType, MethodElement methodElement, boolean useOneDispatch) {
        MethodElement kotlinDefaultMethod = findKotlinDefaultMethod(methodElement);
        boolean isKotlinDefault = kotlinDefaultMethod != null;
        ClassElement declaringClassType = (ClassElement) declaringType;
        if (methodElement.isReflectionRequired(getThisTypeElement())) {
            if (isKotlinDefault) {
                throw new ProcessingException(methodElement, "Kotlin default methods are not supported for reflection invocation");
            }
            return new MethodReflectionDispatchTarget(declaringType, methodElement, dispatchTargets.size(), useOneDispatch,
                propagateReflectiveExceptions ? METHOD_INVOKE_METHOD_PROPAGATING : METHOD_INVOKE_METHOD);
        } else if (isKotlinDefault) {
            return new KotlinMethodWithDefaultsDispatchTarget(declaringClassType, methodElement, kotlinDefaultMethod, useOneDispatch);
        }
        return new MethodDispatchTarget(declaringClassType, methodElement, useOneDispatch);
    }

    @Nullable
    private MethodElement findKotlinDefaultMethod(MethodElement methodElement) {
        ParameterElement[] params = methodElement.getSuspendParameters();
        if (params.length == 0) {
            return null;
        }
        boolean hasDefaults = MethodGenUtils.hasKotlinDefaultsParameters(Arrays.asList(params));
        Collection<MethodElement> overriddenMethods = methodElement.getOverriddenMethods();
        if (overriddenMethods.isEmpty()) {
            return hasDefaults ? methodElement : null;
        }
        Set<String> visited = new HashSet<>(4);
        visited.add(methodElement.getDeclaringType().getName() + '#' + methodElement.getDescription(true));
        return findKotlinDefaultMethodFromOverridden(methodElement, hasDefaults, overriddenMethods, visited);
    }

    @Nullable
    private MethodElement findKotlinDefaultMethod(MethodElement methodElement, Set<String> visited) {
        String methodKey = methodElement.getDeclaringType().getName() + '#' + methodElement.getDescription(true);
        if (!visited.add(methodKey)) {
            return null;
        }
        boolean hasDefaults = MethodGenUtils.hasKotlinDefaultsParameters(Arrays.asList(methodElement.getSuspendParameters()));
        Collection<MethodElement> overriddenMethods = methodElement.getOverriddenMethods();
        if (overriddenMethods.isEmpty()) {
            return hasDefaults ? methodElement : null;
        }
        return findKotlinDefaultMethodFromOverridden(methodElement, hasDefaults, overriddenMethods, visited);
    }

    @Nullable
    private MethodElement findKotlinDefaultMethodFromOverridden(MethodElement methodElement,
                                                                boolean hasDefaults,
                                                                Collection<MethodElement> overriddenMethods,
                                                                Set<String> visited) {
        List<MethodElement> defaultMethods = null;
        for (MethodElement overriddenMethod : overriddenMethods) {
            MethodElement defaultMethod = findKotlinDefaultMethod(overriddenMethod, visited);
            if (defaultMethod != null) {
                if (defaultMethods == null) {
                    defaultMethods = new ArrayList<>(2);
                    defaultMethods.add(defaultMethod);
                } else {
                    boolean duplicate = false;
                    for (MethodElement existing : defaultMethods) {
                        if (existing.getDeclaringType().equals(defaultMethod.getDeclaringType())) {
                            duplicate = true;
                            break;
                        }
                    }
                    if (!duplicate) {
                        defaultMethods.add(defaultMethod);
                    }
                }
            }
        }
        if (defaultMethods == null) {
            // an inherited method declaring the defaults overrides only methods without any, e.g. of an interface the
            // owning type introduces for it: the defaults, and the $default method, are its own
            return hasDefaults ? methodElement : null;
        }
        return defaultMethods.size() == 1 ? defaultMethods.get(0) : null;
    }

    /**
     * Adds new custom dispatch target.
     *
     * @param dispatchTarget The dispatch target implementation
     * @return the target index
     */
    public int addDispatchTarget(DispatchTarget dispatchTarget) {
        dispatchTargets.add(dispatchTarget);
        return dispatchTargets.size() - 1;
    }

    public MethodDef buildDispatchMethod(ClassTypeDef interceptedProxy, FieldDef interceptableField) {
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(DispatchTarget::supportsDispatchMulti);
        List<Map.Entry<DispatchTarget, Integer>> interceptableMethodDispatchTargets = new ArrayList<>();
        for (Map.Entry<DispatchTarget, Integer> dispatcher : dispatchers) {
            Integer index = dispatcher.getValue();
            MethodElement bridgeMethod = bridgeMethods.get(index);
            if (bridgeMethod != null) {
                interceptableMethodDispatchTargets.add(Map.entry(new InterceptableMethodDispatchTarget(bridgeMethod), index));
            }
        }

        return
            MethodDef.override(DISPATCH_METHOD)
                .build((aThis, methodParameters) -> StatementDef.multi(
                    aThis.field(interceptableField).isTrue().and(methodParameters.get(1).instanceOf(interceptedProxy))
                        .doIf(
                            buildDispatch(methodParameters, interceptableMethodDispatchTargets, null)
                        ),
                    buildDispatch(aThis, methodParameters, dispatchers),
                    ExpressionDef.nullValue().returning()
                ));
    }

    @Nullable
    public MethodDef buildDispatchMethod() {
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(DispatchTarget::supportsDispatchMulti);
        if (dispatchers.isEmpty()) {
            return null;
        }
        return MethodDef.override(DISPATCH_METHOD)
            .build((aThis, methodParameters) -> StatementDef.multi(
                buildDispatch(aThis, methodParameters, dispatchers),
                ExpressionDef.nullValue().returning()
            ));
    }

    private StatementDef buildDispatch(VariableDef.This aThis,
                                       List<VariableDef.MethodParameter> methodParameters,
                                       List<Map.Entry<DispatchTarget, Integer>> dispatchers) {
        VariableDef.MethodParameter methodIndex = methodParameters.get(0);
        return buildDispatch(methodParameters, dispatchers, unknownDispatchHandler.apply(aThis, methodIndex));
    }

    private StatementDef buildDispatch(List<VariableDef.MethodParameter> methodParameters,
                                       List<Map.Entry<DispatchTarget, Integer>> dispatchers,
                                       @Nullable
                                       StatementDef defaultCase) {
        VariableDef.MethodParameter methodIndex = methodParameters.get(0);
        VariableDef.MethodParameter target = methodParameters.get(1);
        VariableDef.MethodParameter argsArray = methodParameters.get(2);

        Map<ExpressionDef.Constant, StatementDef> switchCases = CollectionUtils.newHashMap(dispatchers.size());

        for (Map.Entry<DispatchTarget, Integer> e : dispatchers) {
            int caseIndex = e.getValue();
            DispatchTarget dispatchTarget = e.getKey();
            StatementDef statementDef = rethrowDeclaredExceptions(dispatchTarget, dispatchTarget.dispatch(caseIndex, methodIndex, target, argsArray));
            switchCases.put(ExpressionDef.constant(caseIndex), statementDef);
        }

        return methodParameters.get(0).asStatementSwitch(
            TypeDef.OBJECT,
            switchCases,
            defaultCase
        );
    }

    /**
     * A dispatch method cannot declare the checked exceptions of its target: rethrow them unchanged, which the bytecode
     * does implicitly but source form has to spell out.
     *
     * @param dispatchTarget The dispatch target
     * @param statementDef   The dispatch statement
     * @return The statement
     */
    private static StatementDef rethrowDeclaredExceptions(DispatchTarget dispatchTarget, StatementDef statementDef) {
        MethodElement methodElement = dispatchTarget.getMethodElement();
        if (methodElement == null || methodElement.getThrownTypes().length == 0) {
            return statementDef;
        }
        return StatementDef.doTry(statementDef).doCatch(Throwable.class, exceptionVar ->
            TYPE_EXCEPTION_UTILS.invokeStatic(METHOD_SNEAKY_THROW, exceptionVar).cast(ClassTypeDef.of(RuntimeException.class)).doThrow());
    }

    private List<Map.Entry<DispatchTarget, Integer>> getDispatchers(Predicate<DispatchTarget> predicate) {
        List<Map.Entry<DispatchTarget, Integer>> result = new ArrayList<>();
        int index = 0;
        for (DispatchTarget dispatchTarget : dispatchTargets) {
            if (predicate.test(dispatchTarget)) {
                result.add(Map.entry(dispatchTarget, index));
            }
            index++;
        }
        return result;
    }

    @Nullable
    public MethodDef buildDispatchOneMethod() {
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(DispatchTarget::supportsDispatchOne);
        if (dispatchers.isEmpty()) {
            return null;
        }

        return MethodDef.builder("dispatchOne")
            .addModifiers(Modifier.PROTECTED, Modifier.FINAL)
            .addParameters(int.class, Object.class, Object.class)
            .returns(TypeDef.OBJECT)
            .build((aThis, methodParameters) -> {

                VariableDef.MethodParameter methodIndex = methodParameters.get(0);
                VariableDef.MethodParameter target = methodParameters.get(1);
                VariableDef.MethodParameter value = methodParameters.get(2);

                Map<ExpressionDef.Constant, StatementDef> switchCases = CollectionUtils.newHashMap(dispatchers.size());
                for (Map.Entry<DispatchTarget, Integer> e : dispatchers) {
                    int caseIndex = e.getValue();
                    DispatchTarget dispatchTarget = e.getKey();
                    StatementDef statementDef = rethrowDeclaredExceptions(dispatchTarget, dispatchTarget.dispatchOne(caseIndex, methodIndex, target, value));
                    switchCases.put(ExpressionDef.constant(caseIndex), statementDef);
                }

                return StatementDef.multi(
                    methodParameters.get(0).asStatementSwitch(
                        TypeDef.OBJECT,
                        switchCases,
                        aThis.invoke(UNKNOWN_DISPATCH_AT_INDEX, methodIndex).doThrow()
                    ),
                    ExpressionDef.nullValue().returning()
                );
            });
    }

    @Nullable
    public MethodDef buildDispatchOneVoidMethod() {
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(DispatchWriter::supportsDispatchOneVoid);
        if (dispatchers.isEmpty()) {
            return null;
        }

        return MethodDef.builder("dispatchOneVoid")
            .addModifiers(Modifier.PROTECTED, Modifier.FINAL)
            .addParameters(int.class, Object.class, Object.class)
            .returns(TypeDef.VOID)
            .build((aThis, methodParameters) -> {

                VariableDef.MethodParameter methodIndex = methodParameters.get(0);
                VariableDef.MethodParameter target = methodParameters.get(1);
                VariableDef.MethodParameter value = methodParameters.get(2);

                Map<ExpressionDef.Constant, StatementDef> switchCases = CollectionUtils.newHashMap(dispatchers.size());
                for (Map.Entry<DispatchTarget, Integer> e : dispatchers) {
                    int caseIndex = e.getValue();
                    DispatchTarget dispatchTarget = e.getKey();
                    StatementDef statementDef = rethrowDeclaredExceptions(dispatchTarget, dispatchTarget.dispatchOneVoid(caseIndex, methodIndex, target, value));
                    switchCases.put(ExpressionDef.constant(caseIndex), statementDef);
                }

                return methodParameters.get(0).asStatementSwitch(
                    TypeDef.VOID,
                    switchCases,
                    aThis.invoke(UNKNOWN_DISPATCH_AT_INDEX, methodIndex).doThrow()
                );
            });
    }

    private static boolean supportsDispatchOneVoid(DispatchTarget dispatchTarget) {
        return dispatchTarget.supportsDispatchOne()
            && (writeType(dispatchTarget) != null || isZeroArgumentVoidMethod(dispatchTarget));
    }

    @Nullable
    public MethodDef buildPrimitiveGetMethod(String methodName, TypeDef.Primitive primitiveType) {
        String primitiveName = primitiveName(primitiveType);
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(dispatchTarget -> isPrimitiveReadTarget(dispatchTarget, primitiveName));
        if (dispatchers.isEmpty()) {
            return null;
        }

        return MethodDef.builder(methodName)
            .addModifiers(Modifier.PROTECTED, Modifier.FINAL)
            .addParameters(int.class, Object.class)
            .returns(primitiveType)
            .build((aThis, methodParameters) -> {
                VariableDef.MethodParameter methodIndex = methodParameters.get(0);
                VariableDef.MethodParameter target = methodParameters.get(1);

                Map<ExpressionDef.Constant, StatementDef> switchCases = CollectionUtils.newHashMap(dispatchers.size());
                for (Map.Entry<DispatchTarget, Integer> e : dispatchers) {
                    int caseIndex = e.getValue();
                    DispatchTarget dispatchTarget = e.getKey();
                    ExpressionDef expression = ((AbstractDispatchTarget) dispatchTarget)
                        .dispatchOneExpression(target, ExpressionDef.nullValue())
                        .cast(primitiveType);
                    switchCases.put(ExpressionDef.constant(caseIndex), expression.returning());
                }

                return methodIndex.asStatementSwitch(
                    primitiveType,
                    switchCases,
                    aThis.invoke(DISPATCH_ONE_METHOD, methodIndex, target, ExpressionDef.nullValue()).cast(primitiveType).returning()
                );
            });
    }

    @Nullable
    public MethodDef buildPrimitiveSetMethod(String methodName, TypeDef.Primitive primitiveType) {
        String primitiveName = primitiveName(primitiveType);
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(dispatchTarget -> isPrimitiveWriteTarget(dispatchTarget, primitiveName));
        if (dispatchers.isEmpty()) {
            return null;
        }

        return MethodDef.builder(methodName)
            .addModifiers(Modifier.PROTECTED, Modifier.FINAL)
            .addParameters(TypeDef.Primitive.INT, TypeDef.OBJECT, primitiveType)
            .returns(TypeDef.OBJECT)
            .build((aThis, methodParameters) -> {
                VariableDef.MethodParameter methodIndex = methodParameters.get(0);
                VariableDef.MethodParameter target = methodParameters.get(1);
                VariableDef.MethodParameter value = methodParameters.get(2);

                Map<ExpressionDef.Constant, StatementDef> switchCases = CollectionUtils.newHashMap(dispatchers.size());
                for (Map.Entry<DispatchTarget, Integer> e : dispatchers) {
                    int caseIndex = e.getValue();
                    DispatchTarget dispatchTarget = e.getKey();
                    switchCases.put(ExpressionDef.constant(caseIndex), dispatchTarget.dispatchOne(caseIndex, methodIndex, target, value));
                }

                return StatementDef.multi(
                    methodIndex.asStatementSwitch(
                        TypeDef.OBJECT,
                        switchCases,
                        aThis.invoke(DISPATCH_ONE_METHOD, methodIndex, target, value).returning()
                    ),
                    ExpressionDef.nullValue().returning()
                );
            });
    }

    @Nullable
    public MethodDef buildPrimitiveSetVoidMethod(String methodName, TypeDef.Primitive primitiveType) {
        String primitiveName = primitiveName(primitiveType);
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(dispatchTarget -> isPrimitiveWriteTarget(dispatchTarget, primitiveName));
        if (dispatchers.isEmpty()) {
            return null;
        }

        return MethodDef.builder(methodName)
            .addModifiers(Modifier.PROTECTED, Modifier.FINAL)
            .addParameters(TypeDef.Primitive.INT, TypeDef.OBJECT, primitiveType)
            .returns(TypeDef.VOID)
            .build((aThis, methodParameters) -> {
                VariableDef.MethodParameter methodIndex = methodParameters.get(0);
                VariableDef.MethodParameter target = methodParameters.get(1);
                VariableDef.MethodParameter value = methodParameters.get(2);

                Map<ExpressionDef.Constant, StatementDef> switchCases = CollectionUtils.newHashMap(dispatchers.size());
                for (Map.Entry<DispatchTarget, Integer> e : dispatchers) {
                    int caseIndex = e.getValue();
                    DispatchTarget dispatchTarget = e.getKey();
                    switchCases.put(ExpressionDef.constant(caseIndex), dispatchTarget.dispatchOneVoid(caseIndex, methodIndex, target, value));
                }

                return methodIndex.asStatementSwitch(
                    TypeDef.VOID,
                    switchCases,
                    aThis.invoke(DISPATCH_ONE_VOID_METHOD, methodIndex, target, value)
                );
            });
    }

    private static boolean isPrimitiveReadTarget(DispatchTarget dispatchTarget, String primitiveName) {
        ClassElement type = readType(dispatchTarget);
        return dispatchTarget.supportsDispatchOne()
            && supportsPrimitiveReadDispatch(dispatchTarget)
            && type != null
            && type.isPrimitive()
            && type.getName().equals(primitiveName);
    }

    private static boolean supportsPrimitiveReadDispatch(DispatchTarget dispatchTarget) {
        if (dispatchTarget instanceof FieldGetDispatchTarget || dispatchTarget instanceof FieldGetReflectionDispatchTarget) {
            return true;
        }
        MethodElement methodElement = dispatchTarget.getMethodElement();
        return methodElement != null && methodElement.getSuspendParameters().length == 0;
    }

    private static boolean isZeroArgumentVoidMethod(DispatchTarget dispatchTarget) {
        MethodElement methodElement = dispatchTarget.getMethodElement();
        return methodElement != null
            && methodElement.getSuspendParameters().length == 0
            && methodElement.getGenericReturnType().isVoid();
    }

    private static boolean isPrimitiveWriteTarget(DispatchTarget dispatchTarget, String primitiveName) {
        ClassElement type = writeType(dispatchTarget);
        return type != null && type.isPrimitive() && type.getName().equals(primitiveName);
    }

    @Nullable
    private static ClassElement readType(DispatchTarget dispatchTarget) {
        if (dispatchTarget instanceof FieldGetDispatchTarget fieldGetDispatchTarget) {
            return fieldGetDispatchTarget.beanField.getType();
        }
        if (dispatchTarget instanceof FieldGetReflectionDispatchTarget fieldGetDispatchTarget) {
            return fieldGetDispatchTarget.beanField.getType();
        }
        if (dispatchTarget instanceof MethodDispatchTarget methodDispatchTarget) {
            return methodDispatchTarget.methodElement.getGenericReturnType();
        }
        if (dispatchTarget instanceof MethodReflectionDispatchTarget methodDispatchTarget) {
            return methodDispatchTarget.methodElement.getGenericReturnType();
        }
        return null;
    }

    @Nullable
    private static ClassElement writeType(DispatchTarget dispatchTarget) {
        if (dispatchTarget instanceof FieldSetDispatchTarget fieldSetDispatchTarget) {
            return fieldSetDispatchTarget.beanField.getType();
        }
        if (dispatchTarget instanceof FieldSetReflectionDispatchTarget fieldSetDispatchTarget) {
            return fieldSetDispatchTarget.beanField.getType();
        }
        if (dispatchTarget instanceof MethodDispatchTarget methodDispatchTarget) {
            return firstParameterType(methodDispatchTarget.methodElement);
        }
        if (dispatchTarget instanceof MethodReflectionDispatchTarget methodDispatchTarget) {
            return firstParameterType(methodDispatchTarget.methodElement);
        }
        if (dispatchTarget instanceof KotlinMethodWithDefaultsDispatchTarget methodDispatchTarget) {
            return firstParameterType(methodDispatchTarget.methodElement);
        }
        return null;
    }

    @Nullable
    private static ClassElement firstParameterType(MethodElement methodElement) {
        ParameterElement[] parameters = methodElement.getParameters();
        return parameters.length == 1 ? parameters[0].getGenericType() : null;
    }

    private static String primitiveName(TypeDef.Primitive primitiveType) {
        return primitiveDispatchData(primitiveType).name();
    }

    private static PrimitiveDispatchData primitiveDispatchData(TypeDef.Primitive primitiveType) {
        PrimitiveDispatchData primitiveDispatchData = PRIMITIVE_DISPATCH_DATA.get(primitiveType);
        if (primitiveDispatchData != null) {
            return primitiveDispatchData;
        }
        throw new IllegalStateException("Unsupported primitive dispatch type: " + primitiveType);
    }

    @Nullable
    public MethodDef buildGetTargetMethodByIndex() {
        // Should we include methods that don't require reflection???
        List<Map.Entry<DispatchTarget, Integer>> dispatchers = getDispatchers(dispatchTarget -> dispatchTarget.getMethodElement() != null);
        if (dispatchers.isEmpty()) {
            // The method is abstract: a class written as source must implement it even with no targets
            return MethodDef.override(GET_TARGET_METHOD)
                .build((aThis, methodParameters) -> aThis.invoke(UNKNOWN_DISPATCH_AT_INDEX, methodParameters.get(0)).doThrow());
        }

        return MethodDef.override(GET_TARGET_METHOD)
            .build((aThis, methodParameters) -> {

                VariableDef.MethodParameter methodIndex = methodParameters.get(0);

                Map<ExpressionDef.Constant, StatementDef> switchCases = CollectionUtils.newHashMap(dispatchers.size());

                for (Map.Entry<DispatchTarget, Integer> dispatcher : dispatchers) {
                    int caseIndex = dispatcher.getValue();
                    DispatchTarget dispatchTarget = dispatcher.getKey();
                    MethodElement methodElement = dispatchTarget.getMethodElement();

                    StatementDef statement = TYPE_REFLECTION_UTILS.invokeStatic(METHOD_GET_REQUIRED_METHOD,

                        ExpressionDef.constant(ClassTypeDef.of(methodElement.getDeclaringType())),
                        ExpressionDef.constant(methodElement.getName()),
                        TypeDef.CLASS.array().instantiate(
                            Arrays.stream(methodElement.getSuspendParameters())
                                .map(p -> ExpressionDef.constant(TypeDef.erasure(p.getType())))
                                .toList()
                        )
                    ).returning();
                    switchCases.put(ExpressionDef.constant(caseIndex), statement);
                }

                return StatementDef.multi(
                    methodParameters.get(0).asStatementSwitch(
                        TypeDef.OBJECT,
                        switchCases,
                        aThis.invoke(UNKNOWN_DISPATCH_AT_INDEX, methodIndex).doThrow()
                    ),
                    ExpressionDef.nullValue().returning()
                );
            });
    }

    public static ExpressionDef getTypeUtilsGetRequiredMethod(ClassTypeDef declaringType, MethodElement methodElement) {
        List<ExpressionDef> values = new ArrayList<>();
        values.add(ExpressionDef.constant(declaringType));
        values.add(ExpressionDef.constant(methodElement.getName()));
        if (methodElement.getSuspendParameters().length > 0) {
            values.add(TypeDef.CLASS.array().instantiate(
                Arrays.stream(methodElement.getSuspendParameters())
                    .map(parameterElement -> ExpressionDef.constant(TypeDef.erasure(parameterElement.getType())))
                    .toList()
            ));
        } else {
            values.add(
                TYPE_REFLECTION_UTILS.getStaticField("EMPTY_CLASS_ARRAY", TypeDef.of(Class[].class))
            );
        }
        return TYPE_REFLECTION_UTILS.invokeStatic(METHOD_GET_REQUIRED_METHOD, values);
    }

    @Override
    public void accept(ClassWriterOutputVisitor classWriterOutputVisitor) throws IOException {
        throw new IllegalStateException();
    }

    /**
     * @return all added dispatch targets
     */
    public List<DispatchTarget> getDispatchTargets() {
        return dispatchTargets;
    }

    /**
     * Finds the dispatch index for the given method.
     *
     * @param methodElement The method element
     * @return The dispatch index or -1 if not tracked
     */
    public int findMethodIndex(MethodElement methodElement) {
        return executableMethodIndexes.getOrDefault(methodKey(methodElement), -1);
    }

    private static String methodKey(MethodElement methodElement) {
        // A private method cannot be overridden, and a package-private method can only be overridden from the same
        // package. Include the narrowest owner that distinguishes methods which cannot override one another.
        String name = methodElement.getName();
        ParameterElement[] params = methodElement.getSuspendParameters();
        StringBuilder sb = new StringBuilder(name.length() + 16 + params.length * 24);
        if (methodElement.isPrivate()) {
            sb.append(methodElement.getDeclaringType().getName()).append('#');
        } else if (methodElement.isPackagePrivate()) {
            sb.append(methodElement.getDeclaringType().getPackageName()).append('#');
        }
        sb.append(name).append('(');
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendTypeString(sb, params[i].getType());
        }
        return sb.append(')').toString();
    }

    private static void appendTypeString(StringBuilder sb, ClassElement p) {
        sb.append(p.getName());
        if (p.isArray()) {
            for (int i = 0, dims = p.getArrayDimensions(); i < dims; i++) {
                sb.append("[]");
            }
        }
    }

    /**
     * @return if intercepted method dispatch have been added
     */
    public boolean isHasInterceptedMethod() {
        return hasInterceptedMethod;
    }

    private record PrimitiveDispatchData(String name) {
    }

    /**
     * Dispatch target implementation writer.
     */
    @Internal
    public interface DispatchTarget {

        /**
         * @return true if writer supports dispatch one.
         */
        boolean supportsDispatchOne();

        /**
         * @return true if writer supports dispatch multi.
         */
        boolean supportsDispatchMulti();

        default StatementDef dispatch(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef valuesArray) {
            return dispatch(target, valuesArray);
        }

        default StatementDef dispatchOne(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            throw new IllegalStateException("Not supported");
        }

        default StatementDef dispatchOneVoid(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            throw new IllegalStateException("Not supported");
        }

        StatementDef dispatch(ExpressionDef target, ExpressionDef valuesArray);

        MethodElement getMethodElement();

        TypedElement getDeclaringType();

    }

    /**
     * Dispatch target implementation writer.
     */
    @Internal
    public abstract static class AbstractDispatchTarget implements DispatchTarget {

        /**
         * Implement dispatch.
         *
         * @param target      The target
         * @param valuesArray The values array
         * @return The dispatch statement
         */
        @Override
        public StatementDef dispatch(ExpressionDef target, ExpressionDef valuesArray) {
            ExpressionDef expression = dispatchMultiExpression(target, valuesArray);
            return expressionReturning(expression);
        }

        /**
         * Implement dispatch one.
         *
         * @param caseValue      The case value
         * @param caseExpression The case expression
         * @param target         The target
         * @param value          The value
         * @return The dispatch statement
         */
        @Override
        public StatementDef dispatchOne(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            ExpressionDef expression = dispatchOneExpression(target, value);
            return expressionReturning(expression);
        }

        @Override
        public StatementDef dispatchOneVoid(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            return (StatementDef) dispatchOneExpression(target, value);
        }

        private StatementDef expressionReturning(ExpressionDef expression) {
            MethodElement methodElement = getMethodElement();
            if (methodElement != null && methodElement.getReturnType().isVoid() && !methodElement.isSuspend()) {
                return StatementDef.multi(
                    (StatementDef) expression,
                    ExpressionDef.nullValue().returning()
                );
            }
            return expression.returning();
        }

        /**
         * Implements multi dispatch.
         *
         * @param target      The target
         * @param valuesArray The values
         * @return THe expression
         */
        protected ExpressionDef dispatchMultiExpression(ExpressionDef target, ExpressionDef valuesArray) {
            MethodElement methodElement = getMethodElement();
            if (methodElement == null) {
                return dispatchMultiExpression(target, List.of(valuesArray.arrayElement(0)));
            }
            return dispatchMultiExpression(target,
                IntStream.range(0, methodElement.getSuspendParameters().length).mapToObj(valuesArray::arrayElement).toList()
            );
        }

        /**
         * Implements multi dispatch.
         *
         * @param target The target
         * @param values The values
         * @return The dispatch expression
         */
        protected ExpressionDef dispatchMultiExpression(ExpressionDef target, List<? extends ExpressionDef> values) {
            return dispatchOneExpression(target, values.get(0));
        }

        /**
         * Implements one dispatch.
         *
         * @param target The target
         * @param value  The value
         * @return The dispatch expression
         */
        protected ExpressionDef dispatchOneExpression(ExpressionDef target, ExpressionDef value) {
            return dispatchExpression(target);
        }

        /**
         * Implements dispatch.
         *
         * @param target The target
         * @return The dispatch expression
         */
        protected ExpressionDef dispatchExpression(ExpressionDef target) {
            throw new IllegalStateException("Not supported");
        }

    }

    /**
     * Field get dispatch target.
     */
    @Internal
    public static final class FieldGetDispatchTarget extends AbstractDispatchTarget {
        final FieldElement beanField;
        private final ClassElement accessType;

        public FieldGetDispatchTarget(FieldElement beanField) {
            this(beanField, beanField.getOwningType());
        }

        /**
         * @param beanField  The field
         * @param accessType The type the field is read through: the owning type, or the declaring type of a
         *                   field hidden in the owning type
         * @since 5.2.0
         */
        public FieldGetDispatchTarget(FieldElement beanField, ClassElement accessType) {
            this.beanField = beanField;
            this.accessType = accessType;
        }

        @Override
        public boolean supportsDispatchOne() {
            return true;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return false;
        }

        @Override
        public MethodElement getMethodElement() {
            return null;
        }

        @Override
        public TypedElement getDeclaringType() {
            return null;
        }

        @Override
        public ExpressionDef dispatchExpression(ExpressionDef bean) {
            // the field is named on the type it is read through, as javac names it on the qualifying type: a
            // reference naming the declaring class fails to resolve when that class is a package-private super
            // class of another package, though the field itself is accessible
            return bean.cast(ClassTypeDef.of(accessType))
                .field(beanField.getName(), TypeDef.of(beanField.getType()))
                .cast(TypeDef.of(beanField.getType()));
        }

        public FieldElement getField() {
            return beanField;
        }
    }

    /**
     * Field get dispatch target.
     */
    @Internal
    public static final class FieldGetReflectionDispatchTarget extends AbstractDispatchTarget {
        final FieldElement beanField;
        private final ClassElement accessType;

        public FieldGetReflectionDispatchTarget(FieldElement beanField) {
            this(beanField, beanField.getOwningType());
        }

        /**
         * @param beanField  The field
         * @param accessType The type the lookup of the field starts from: the owning type, or the declaring
         *                   type of a field hidden in the owning type
         * @since 5.2.0
         */
        public FieldGetReflectionDispatchTarget(FieldElement beanField, ClassElement accessType) {
            this.beanField = beanField;
            this.accessType = accessType;
        }

        @Override
        public boolean supportsDispatchOne() {
            return true;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return false;
        }

        @Override
        public MethodElement getMethodElement() {
            return null;
        }

        @Override
        public TypedElement getDeclaringType() {
            return null;
        }

        @Override
        public ExpressionDef dispatchExpression(ExpressionDef bean) {
            return TYPE_REFLECTION_UTILS.invokeStatic(
                METHOD_GET_FIELD_VALUE,
                ExpressionDef.constant(ClassTypeDef.of(accessType)), // Target class, the lookup walks up from it
                ExpressionDef.constant(beanField.getName()), // Field name,
                bean // Target instance
            ).cast(TypeDef.of(beanField.getType()));
        }

        public FieldElement getField() {
            return beanField;
        }
    }

    /**
     * Field set dispatch target.
     */
    @Internal
    public static final class FieldSetDispatchTarget extends AbstractDispatchTarget {
        final FieldElement beanField;
        private final ClassElement accessType;

        public FieldSetDispatchTarget(FieldElement beanField) {
            this(beanField, beanField.getOwningType());
        }

        /**
         * @param beanField  The field
         * @param accessType The type the field is written through: the owning type, or the declaring type of a
         *                   field hidden in the owning type
         * @since 5.3.0
         */
        public FieldSetDispatchTarget(FieldElement beanField, ClassElement accessType) {
            this.beanField = beanField;
            this.accessType = accessType;
        }

        @Override
        public boolean supportsDispatchOne() {
            return true;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return false;
        }

        @Override
        public MethodElement getMethodElement() {
            return null;
        }

        @Override
        public TypedElement getDeclaringType() {
            return null;
        }

        @Override
        public StatementDef dispatchOne(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            // named on the owning type, as javac names it on the qualifying type: see FieldGetDispatchTarget
            return target.cast(ClassTypeDef.of(accessType))
                .field(beanField.getName(), TypeDef.of(beanField.getType()))
                .put(value.cast(TypeDef.of(beanField.getType())))
                .after(ExpressionDef.nullValue().returning());
        }

        @Override
        public StatementDef dispatchOneVoid(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            return target.cast(ClassTypeDef.of(accessType))
                .field(beanField.getName(), TypeDef.of(beanField.getType()))
                .put(value.cast(TypeDef.of(beanField.getType())));
        }

        public FieldElement getField() {
            return beanField;
        }
    }

    /**
     * Field set dispatch target.
     */
    @Internal
    public static final class FieldSetReflectionDispatchTarget extends AbstractDispatchTarget {
        final FieldElement beanField;
        private final ClassElement accessType;

        public FieldSetReflectionDispatchTarget(FieldElement beanField) {
            this(beanField, beanField.getOwningType());
        }

        /**
         * @param beanField  The field
         * @param accessType The type the field is written through: the owning type, or the declaring type of a
         *                   field hidden in the owning type
         * @since 5.3.0
         */
        public FieldSetReflectionDispatchTarget(FieldElement beanField, ClassElement accessType) {
            this.beanField = beanField;
            this.accessType = accessType;
        }

        @Override
        public boolean supportsDispatchOne() {
            return true;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return false;
        }

        @Override
        public MethodElement getMethodElement() {
            return null;
        }

        @Override
        public TypedElement getDeclaringType() {
            return null;
        }

        @Override
        public StatementDef dispatchOne(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            return TYPE_REFLECTION_UTILS.invokeStatic(METHOD_SET_FIELD_VALUE,
                ExpressionDef.constant(ClassTypeDef.of(accessType)), // Target class
                ExpressionDef.constant(beanField.getName()), // Field name
                target, // Target instance
                value // Field value
            ).after(ExpressionDef.nullValue().returning());
        }

        @Override
        public StatementDef dispatchOneVoid(int caseValue, ExpressionDef caseExpression, ExpressionDef target, ExpressionDef value) {
            return TYPE_REFLECTION_UTILS.invokeStatic(METHOD_SET_FIELD_VALUE,
                ExpressionDef.constant(ClassTypeDef.of(accessType)), // Target class
                ExpressionDef.constant(beanField.getName()), // Field name
                target, // Target instance
                value // Field value
            );
        }

        public FieldElement getField() {
            return beanField;
        }
    }

    /**
     * Method invocation dispatch target.
     */
    @Internal
    public static final class MethodDispatchTarget extends AbstractDispatchTarget {
        final ClassElement declaringType;
        final MethodElement methodElement;
        private final boolean useOneDispatch;

        private MethodDispatchTarget(ClassElement targetType,
                                     MethodElement methodElement,
                                     boolean useOneDispatch) {
            this.declaringType = targetType;
            this.methodElement = methodElement;
            this.useOneDispatch = useOneDispatch;
        }

        @Override
        public boolean supportsDispatchOne() {
            return useOneDispatch;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return !useOneDispatch;
        }

        @Override
        public ClassElement getDeclaringType() {
            return declaringType;
        }

        @Override
        public MethodElement getMethodElement() {
            return methodElement;
        }

        @Override
        public ExpressionDef dispatchMultiExpression(ExpressionDef target, List<? extends ExpressionDef> values) {
            // Raw: the arguments arrive as Object, which a parameterized receiver would reject in source. Kept
            // element based so the bytecode writer still knows an interface receiver
            ClassTypeDef targetType = ClassTypeDef.of(declaringType);
            if (targetType instanceof ClassTypeDef.Parameterized parameterized) {
                targetType = parameterized.rawType();
            }
            if (methodElement.isStatic()) {
                return targetType.invokeStatic(methodElement, values);
            }
            return target.cast(targetType).invoke(methodElement, values);
        }

        @Override
        public ExpressionDef dispatchOneExpression(ExpressionDef target, ExpressionDef value) {
            // Raw: the arguments arrive as Object, which a parameterized receiver would reject in source. Kept
            // element based so the bytecode writer still knows an interface receiver
            ClassTypeDef targetType = ClassTypeDef.of(declaringType);
            if (targetType instanceof ClassTypeDef.Parameterized parameterized) {
                targetType = parameterized.rawType();
            }
            if (methodElement.isStatic()) {
                return targetType.invokeStatic(methodElement, TypeDef.OBJECT.array().instantiate(value));
            }
            if (methodElement.getSuspendParameters().length > 0) {
                return target.cast(targetType).invoke(methodElement, value);
            }
            return target.cast(targetType).invoke(methodElement);
        }
    }

    /**
     * Method invocation dispatch target.
     */
    @Internal
    public static final class KotlinMethodWithDefaultsDispatchTarget extends AbstractDispatchTarget {
        final ClassElement declaringType;
        final MethodElement methodElement;
        final MethodElement kotlinDefaultMethod;
        private final boolean useOneDispatch;

        private KotlinMethodWithDefaultsDispatchTarget(ClassElement targetType,
                                                       MethodElement methodElement,
                                                       MethodElement kotlinDefaultMethod,
                                                       boolean useOneDispatch) {
            this.declaringType = targetType;
            this.methodElement = methodElement;
            this.kotlinDefaultMethod = kotlinDefaultMethod;
            this.useOneDispatch = useOneDispatch;
        }

        @Override
        public boolean supportsDispatchOne() {
            return useOneDispatch;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return !useOneDispatch;
        }

        @Override
        public ClassElement getDeclaringType() {
            return declaringType;
        }

        @Override
        public MethodElement getMethodElement() {
            return methodElement;
        }

        @Override
        public ExpressionDef dispatchMultiExpression(ExpressionDef target, List<? extends ExpressionDef> values) {
            return MethodGenUtils.invokeKotlinDefaultMethod(kotlinDefaultMethod.getDeclaringType(), kotlinDefaultMethod, target, values);
        }

        @Override
        public ExpressionDef dispatchOneExpression(ExpressionDef target, ExpressionDef value) {
            return MethodGenUtils.invokeKotlinDefaultMethod(kotlinDefaultMethod.getDeclaringType(), kotlinDefaultMethod, target, List.of(value));
        }
    }

    /**
     * Method invocation dispatch target.
     */
    @Internal
    public static final class MethodReflectionDispatchTarget extends AbstractDispatchTarget {
        private final TypedElement declaringType;
        private final MethodElement methodElement;
        private final int methodIndex;
        private final boolean useOneDispatch;
        private final Method invokeMethod;

        private MethodReflectionDispatchTarget(TypedElement declaringType,
                                               MethodElement methodElement,
                                               int methodIndex,
                                               boolean useOneDispatch,
                                               Method invokeMethod) {
            this.declaringType = declaringType;
            this.methodElement = methodElement;
            this.methodIndex = methodIndex;
            this.useOneDispatch = useOneDispatch;
            this.invokeMethod = invokeMethod;
        }

        @Override
        public boolean supportsDispatchOne() {
            return useOneDispatch;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return !useOneDispatch;
        }

        @Override
        public TypedElement getDeclaringType() {
            return declaringType;
        }

        @Override
        public MethodElement getMethodElement() {
            return methodElement;
        }

        @Override
        public ExpressionDef dispatchMultiExpression(ExpressionDef target, ExpressionDef valuesArray) {
            return TYPE_REFLECTION_UTILS.invokeStatic(
                invokeMethod,

                methodElement.isStatic() ? ExpressionDef.nullValue() : target,
                new VariableDef.This().invoke(GET_ACCESSIBLE_TARGET_METHOD, ExpressionDef.constant(methodIndex)),
                valuesArray
            );
        }

        @Override
        public ExpressionDef dispatchOneExpression(ExpressionDef target, ExpressionDef value) {
            return TYPE_REFLECTION_UTILS.invokeStatic(
                invokeMethod,

                methodElement.isStatic() ? ExpressionDef.nullValue() : target,
                new VariableDef.This().invoke(GET_ACCESSIBLE_TARGET_METHOD, ExpressionDef.constant(methodIndex)),
                methodElement.getSuspendParameters().length > 0 ? TypeDef.OBJECT.array().instantiate(value) : TypeDef.OBJECT.array().instantiate()
            );
        }

    }

    /**
     * Interceptable method invocation dispatch target.
     */
    @Internal
    public static final class InterceptableMethodDispatchTarget extends AbstractDispatchTarget {
        private final MethodElement proxyMethod;

        private InterceptableMethodDispatchTarget(MethodElement proxyMethod) {
            this.proxyMethod = proxyMethod;
        }

        @Override
        public boolean supportsDispatchOne() {
            return false;
        }

        @Override
        public boolean supportsDispatchMulti() {
            return true;
        }

        @Override
        public TypedElement getDeclaringType() {
            return proxyMethod.getDeclaringType();
        }

        @Override
        public MethodElement getMethodElement() {
            return proxyMethod;
        }

        @Override
        public StatementDef dispatch(ExpressionDef target, ExpressionDef valuesArray) {
            return invokeProxyBridge(target, valuesArray);
        }

        private StatementDef invokeProxyBridge(ExpressionDef target, ExpressionDef valuesArray) {
            boolean suspend = proxyMethod.isSuspend();
            TypeDef declaringType = TypeDef.erasure(proxyMethod.getDeclaringType());
            ExpressionDef.InvokeInstanceMethod invoke = target.cast(declaringType)
                .invoke(
                    proxyMethod,
                    IntStream.range(0, proxyMethod.getSuspendParameters().length).mapToObj(valuesArray::arrayElement).toList()
                );
            if (proxyMethod.getReturnType().isVoid() && !suspend) {
                return StatementDef.multi(
                    invoke,
                    ExpressionDef.nullValue().returning()
                );
            }
            return invoke.returning();
        }
    }

}
