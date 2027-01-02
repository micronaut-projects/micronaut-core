/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.context;

import io.micronaut.context.DefaultBeanContext.ListenersSupplier;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.DependsOn;
import io.micronaut.context.annotation.EachBean;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.env.ConfigurationKeys;
import io.micronaut.context.env.ConfigurationPath;
import io.micronaut.context.env.Environment;
import io.micronaut.context.env.PropertySourcePropertyResolver;
import io.micronaut.context.event.BeanInitializedEventListener;
import io.micronaut.context.event.BeanInitializingEvent;
import io.micronaut.context.exceptions.BeanContextException;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.context.exceptions.DependencyInjectionException;
import io.micronaut.context.exceptions.DisabledBeanException;
import io.micronaut.context.exceptions.NoSuchBeanException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.naming.Named;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.value.PropertyResolver;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ConstructorInjectionPoint;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.ExecutableMethodsDefinition;
import io.micronaut.inject.FieldInjectionPoint;
import io.micronaut.inject.InjectableBeanDefinition;
import io.micronaut.inject.InjectionPoint;
import io.micronaut.inject.InstantiatableBeanDefinition;
import io.micronaut.inject.MethodInjectionPoint;
import io.micronaut.inject.ParametrizedInstantiatableBeanDefinition;
import io.micronaut.inject.ValidatedBeanDefinition;
import io.micronaut.inject.annotation.AbstractEnvironmentAnnotationMetadata;
import io.micronaut.inject.annotation.EvaluatedAnnotationMetadata;
import io.micronaut.inject.proxy.InterceptedBeanProxy;
import io.micronaut.inject.qualifiers.InterceptorBindingQualifier;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.inject.qualifiers.TypeAnnotationQualifier;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * <p>Default implementation of the {@link BeanDefinition} interface. This class is generally not used directly in user
 * code.
 * Instead a build time tool does analysis of source code and dynamically produces subclasses of this class containing
 * information about the available injection points for a given class.</p>
 *
 * <p>For technical reasons the class has to be marked as public, but is regarded as internal and should be used by
 * compiler tools and plugins (such as AST transformation frameworks)</p>
 *
 * <p>The {@code io.micronaut.inject.writer.BeanDefinitionWriter} class can be used to produce bean definitions at
 * compile or runtime</p>
 *
 * @param <T> The Bean definition type
 * @author Graeme Rocher
 * @author Denis Stepanov
 * @since 3.0
 */
@Internal
public abstract class AbstractInitializableBeanDefinition<T> extends AbstractBeanContextConditional
    implements InstantiatableBeanDefinition<T>, InjectableBeanDefinition<T>, EnvironmentConfigurable, BeanContextConfigurable {
    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    private static final Optional<Class<? extends Annotation>> SINGLETON_SCOPE = Optional.of(Singleton.class);
    private static final Object NO_CLI_PREFIX = new Object();

    private final Class<T> type;
    private final AnnotationMetadata annotationMetadata;
    private final PrecalculatedInfo precalculatedInfo;
    @Nullable
    private final MethodOrFieldReference constructor;
    private final MethodReference @Nullable [] methodInjection;
    private final FieldReference @Nullable [] fieldInjection;
    @Nullable
    private final ExecutableMethodsDefinition<T> executableMethodsDefinition;
    @Nullable
    private final Map<String, Argument<?> @Nullable []> typeArgumentsMap;
    private AnnotationReference @Nullable [] annotationInjection;
    @Nullable
    private Environment environment;
    @Nullable
    private Optional<Argument<?>> containerElement;
    @Nullable
    private ConstructorInjectionPoint<T> constructorInjectionPoint;
    @Nullable
    private List<MethodInjectionPoint<T, ?>> methodInjectionPoints;
    @Nullable
    private List<FieldInjectionPoint<T, ?>> fieldInjectionPoints;
    @Nullable
    private List<MethodInjectionPoint<T, ?>> postConstructMethods;
    @Nullable
    private List<MethodInjectionPoint<T, ?>> preDestroyMethods;
    @Nullable
    private Collection<Class<?>> requiredComponents;
    private Argument<?> @Nullable [] requiredParametrizedArguments;
    @Nullable
    private Optional<Class<? extends Annotation>> scope;

    @Nullable
    private Qualifier<T> declaredQualifier;
    // a null qualifier is a result too: without the flag an unqualified bean recomputed it on every creation
    // volatile: written after the qualifier, so that a thread seeing it set also sees the qualifier
    private volatile boolean declaredQualifierResolved;

    /**
     * The values kept by {@link #getCachedValue(Class, Function)} and {@link #getCachedUnevaluatedValue(Class, Function)},
     * laid out as {@link KeptValues} describes. {@code null} until a value is kept.
     */
    @SuppressWarnings("java:S3077") // never modified once published: volatile publishes it
    private volatile KeptValues.@Nullable Snapshot cachedValues;
    private byte scopedProxyFlag;
    private byte hasDependsOnFlag;
    @Nullable
    @SuppressWarnings("java:S3077") // holds a String or a sentinel, both immutable: volatile only publishes it
    private volatile Object cliPrefix;
    /**
     * How the values of {@link #getCachedValue(Class, Function)} are kept, set when the definition is configured for a
     * context: a definition that no context configured, such as the reference a context loads definitions from,
     * keeps none. The definition is configured before it is published to callers.
     */
    private byte cacheMode = KeptValues.CACHE_NEVER;
    /**
     * How the values of {@link #getCachedUnevaluatedValue(Class, Function)} are kept: as {@link #cacheMode}, ignoring
     * the evaluated expressions.
     */
    private byte unevaluatedCacheMode = KeptValues.CACHE_NEVER;
    /**
     * The properties of the environment, whose revision the values are kept for.
     */
    @Nullable
    private PropertySourcePropertyResolver properties;
    private boolean cachedValuesConfigured;

    @Internal
    @UsedByGeneratedCode
    protected AbstractInitializableBeanDefinition(
            Class<T> beanType,
            @Nullable MethodOrFieldReference constructor,
            @Nullable AnnotationMetadata annotationMetadata,
            MethodReference @Nullable [] methodInjection,
            FieldReference @Nullable [] fieldInjection,
            AnnotationReference @Nullable [] annotationInjection,
            @Nullable ExecutableMethodsDefinition<T> executableMethodsDefinition,
            @Nullable Map<String, Argument<?> @Nullable []> typeArgumentsMap,
            PrecalculatedInfo precalculatedInfo) {
        this.type = beanType;
        if (annotationMetadata == null || annotationMetadata == AnnotationMetadata.EMPTY_METADATA) {
            this.annotationMetadata = AnnotationMetadata.EMPTY_METADATA;
        } else {
            AnnotationMetadata beanAnnotationMetadata = annotationMetadata;
            if (annotationMetadata.hasPropertyExpressions()) {
                // we make a copy of the result of annotation metadata which is normally a reference
                // to the class metadata
                beanAnnotationMetadata = new BeanAnnotationMetadata(annotationMetadata);
            }
            this.annotationMetadata = EvaluatedAnnotationMetadata.wrapIfNecessary(beanAnnotationMetadata);
        }
        this.constructor = constructor;
        this.methodInjection = methodInjection;
        this.fieldInjection = fieldInjection;
        this.annotationInjection = annotationInjection;
        // The generated definition is shared by the contexts loading this bean definition: the copy gives the
        // methods, and the values they keep, to the context loading this instance
        this.executableMethodsDefinition = executableMethodsDefinition instanceof AbstractExecutableMethodsDefinition<T> generated
            ? generated.copy() : executableMethodsDefinition;
        this.typeArgumentsMap = typeArgumentsMap;
        this.precalculatedInfo = precalculatedInfo;
    }

    @Override
    @Nullable
    public Qualifier<T> getDeclaredQualifier() {
        if (!declaredQualifierResolved) {
            declaredQualifier = InstantiatableBeanDefinition.super.getDeclaredQualifier();
            declaredQualifierResolved = true;
        }
        return declaredQualifier;
    }

    @Override
    @SuppressWarnings({"unchecked", "NullAway", "java:S2637"}) // V is nullable when the factory returns null
    public final <V extends @Nullable Object> V getCachedValue(Class<V> key, Function<? super BeanDefinition<T>, ? extends V> factory) {
        PropertySourcePropertyResolver token = properties;
        long revision = KeptValues.revision(cacheMode, token);
        if (revision == KeptValues.NOT_CACHEABLE) {
            return factory.apply(this);
        }
        Object kept = KeptValues.find(cachedValues, token, revision, key, KeptValues.VALUE);
        if (kept == null) {
            kept = keep(token, revision, key, KeptValues.VALUE, KeptValues.mask(factory.apply(this)));
        }
        return (V) KeptValues.unmask(kept);
    }

    @Override
    @SuppressWarnings({"unchecked", "NullAway", "java:S2637"}) // V is nullable when the factory returns null
    public final <V extends @Nullable Object> V getCachedUnevaluatedValue(Class<V> key, Function<? super BeanDefinition<T>, ? extends V> factory) {
        PropertySourcePropertyResolver token = properties;
        long revision = KeptValues.revision(unevaluatedCacheMode, token);
        if (revision == KeptValues.NOT_CACHEABLE) {
            return factory.apply(this);
        }
        Object kept = KeptValues.find(cachedValues, token, revision, key, KeptValues.UNEVALUATED_VALUE);
        if (kept == null) {
            kept = keep(token, revision, key, KeptValues.UNEVALUATED_VALUE, KeptValues.mask(factory.apply(this)));
        }
        return (V) KeptValues.unmask(kept);
    }

    final boolean isScopedProxyDefinition(String scopedProxyAnnotation) {
        byte flag = scopedProxyFlag;
        if (flag == 0) {
            boolean result = getAnnotationMetadata().hasStereotype(scopedProxyAnnotation);
            scopedProxyFlag = result ? (byte) 2 : (byte) 1;
            return result;
        }
        return flag == 2;
    }

    final boolean hasDependsOnAnnotation() {
        byte flag = hasDependsOnFlag;
        if (flag == 0) {
            boolean result = getAnnotationMetadata().hasAnnotation(DependsOn.class);
            hasDependsOnFlag = result ? (byte) 2 : (byte) 1;
            return result;
        }
        return flag == 2;
    }

    /**
     * Keeps the value under the key, unless another call kept one first, or the configuration or the revision it was
     * computed for changed meanwhile. Synchronized with {@link #configureCachedValues(Environment)}.
     *
     * @param token    The properties the value was computed with
     * @param revision The revision the value was computed for
     * @param key      The key
     * @param kind     The kind of value
     * @param value    The value, masked
     * @return The kept value, masked
     */
    private synchronized Object keep(@Nullable PropertySourcePropertyResolver token, long revision, Class<?> key, byte kind, Object value) {
        byte mode = kind == KeptValues.UNEVALUATED_VALUE ? unevaluatedCacheMode : cacheMode;
        if (token != properties || KeptValues.revision(mode, token) != revision) {
            return value;
        }
        KeptValues.Snapshot values = cachedValues;
        Object kept = KeptValues.find(values, token, revision, key, kind);
        if (kept != null) {
            return kept;
        }
        cachedValues = KeptValues.with(values, token, revision, key, kind, value);
        return value;
    }

    /**
     * Computes how values derived from this definition are kept by the context it is loaded for, and drops the values
     * kept so far.
     *
     * <p>A value may read the metadata of any member of the definition, whose property placeholders no flag of the
     * definition tells about, so with an environment the values are kept for a revision of its properties, and
     * computed again once the property sources change, even when nothing they read has a placeholder. An environment
     * that keeps no revision keeps no values. Without an environment, as in a context that is not an application
     * context, values are kept for good. Any evaluated expression of the definition or of its members keeps
     * {@link #getCachedValue(Class, Function)} from keeping values.</p>
     *
     * @param env The environment of the context, or {@code null}
     */
    private synchronized void configureCachedValues(@Nullable Environment env) {
        PropertySourcePropertyResolver resolver = KeptValues.propertiesOf(env);
        byte mode;
        if (env == null) {
            mode = KeptValues.CACHE_STATIC;
        } else if (resolver != null) {
            mode = KeptValues.CACHE_PER_REVISION;
        } else {
            mode = KeptValues.CACHE_NEVER;
        }
        properties = resolver;
        unevaluatedCacheMode = mode;
        cacheMode = hasEvaluatedExpressions() || annotationMetadata.hasEvaluatedExpressions() ? KeptValues.CACHE_NEVER : mode;
        cachedValues = null;
        cachedValuesConfigured = true;
    }

    @Override
    public final boolean isContainerType() {
        return precalculatedInfo.isContainerType;
    }

    @Override
    @SuppressWarnings("java:S2789") // performance optimization
    public final Optional<Argument<?>> getContainerElement() {
        if (precalculatedInfo.isContainerType) {
            if (containerElement != null) {
                return containerElement;
            }
            if (getBeanType().isArray()) {
                containerElement = Optional.of(Argument.of(getBeanType().getComponentType()));
            } else {
                final List<Argument<?>> iterableArguments = getTypeArguments(Iterable.class);
                if (!iterableArguments.isEmpty()) {
                    containerElement = Optional.of(iterableArguments.iterator().next());
                }
            }
            if (containerElement == null) {
                return Optional.empty();
            }
            return containerElement;
        }
        return Optional.empty();
    }

    @Override
    public final boolean hasPropertyExpressions() {
        return getAnnotationMetadata().hasPropertyExpressions();
    }

    @Override
    public boolean hasEvaluatedExpressions() {
        return precalculatedInfo.hasEvaluatedExpressions();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Argument<T> getDeclaredBeanType() {
        Argument<?> declared = precalculatedInfo.declaredBeanType;
        if (declared != null) {
            // written by the compiler where the type arguments cannot say it: a raw type, whose arguments are the
            // ones its type declares, or a type variable, which erases to its bound
            return (Argument<T>) declared.withAnnotationMetadata(getAnnotationMetadata());
        }
        return InstantiatableBeanDefinition.super.getDeclaredBeanType();
    }

    @Override
    public final List<Argument<?>> getTypeArguments(@Nullable String type) {
        if (type == null || typeArgumentsMap == null) {
            return Collections.emptyList();
        }
        Argument<?>[] arguments = typeArgumentsMap.get(type);
        if (arguments != null) {
            return Arrays.asList(arguments);
        }
        return Collections.emptyList();
    }

    @Override
    public final Collection<String> getTypeArgumentKeys() {
        if (typeArgumentsMap == null) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(typeArgumentsMap.keySet());
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return annotationMetadata;
    }

    @Override
    public boolean isAbstract() {
        return precalculatedInfo.isAbstract;
    }

    @Override
    public boolean isIterable() {
        return precalculatedInfo.isIterable;
    }

    @Override
    public final boolean isConfigurationProperties() {
        return precalculatedInfo.isConfigurationProperties;
    }

    @Override
    public boolean isPrimary() {
        return precalculatedInfo.isPrimary;
    }

    @Override
    public boolean requiresMethodProcessing() {
        return precalculatedInfo.requiresMethodProcessing;
    }

    @Override
    public final <R> Optional<ExecutableMethod<T, R>> findMethod(String name, Class<?>... argumentTypes) {
        if (executableMethodsDefinition == null) {
            return Optional.empty();
        }
        return executableMethodsDefinition.findMethod(name, argumentTypes);
    }

    @Override
    public final <R> Stream<ExecutableMethod<T, R>> findPossibleMethods(String name) {
        if (executableMethodsDefinition == null) {
            return Stream.empty();
        }
        return executableMethodsDefinition.findPossibleMethods(name);
    }

    @Override
    public final Iterable<ExecutableMethod<T, ?>> getExecutableMethodsForProcessing() {
        int[] indexes =  getIndexesOfExecutableMethodsForProcessing();
        if (indexes == null) {
            // Fallback to runtime filtering
            return InstantiatableBeanDefinition.super.getExecutableMethodsForProcessing();
        }
        return new Iterable<>() {
            private final int length = indexes.length;

            @Override
            public Iterator<ExecutableMethod<T, ?>> iterator() {
                return new Iterator<>() {

                    private int index = 0;

                    @Override
                    public boolean hasNext() {
                        return index < length;
                    }

                    @Override
                    public ExecutableMethod<T, ?> next() {
                        if (hasNext()) {
                            return Objects.requireNonNull(executableMethodsDefinition).getExecutableMethodByIndex(indexes[index++]);
                        }
                        throw new NoSuchElementException();
                    }
                };
            }

        };
    }

    protected int @Nullable [] getIndexesOfExecutableMethodsForProcessing() {
        return null; // Fallback to runtime filtering
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o != null && getClass() == o.getClass();
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        if (constructor == null) {
            return "Definition: " + type.getName();
        }
        if (constructor.declaringType.equals(type)) {
            return "Definition: " + type.getName();
        }
        if (constructor instanceof MethodReference methodConstructor) {
            return "Definition: " + type.getName() + " Factory: " + constructor.declaringType.getName() + "#" + methodConstructor.methodName;
        }
        if (constructor instanceof FieldReference fieldReference) {
            return "Definition: " + type.getName() + " Factory: " + constructor.declaringType.getName() + "." + fieldReference.argument.getName();
        }
        return "Definition: " + type.getName() + " Factory: " + constructor.declaringType.getName();
    }

    @Override
    public boolean isSingleton() {
        return precalculatedInfo.isSingleton;
    }

    @SuppressWarnings({"OptionalAssignedToNull", "unchecked"})
    @Override
    public final Optional<Class<? extends Annotation>> getScope() {
        Optional<Class<? extends Annotation>> scope = this.scope;
        if (scope == null) {
            scope = precalculatedInfo.scope.flatMap(scopeClassName -> {
                if (Singleton.class.getName().equals(scopeClassName)) {
                    return SINGLETON_SCOPE;
                }
                return (Optional) ClassUtils.forName(scopeClassName, getClass().getClassLoader());
            });
            this.scope = scope;
        }
        return scope;
    }

    @Override
    public final Optional<String> getScopeName() {
        return precalculatedInfo.scope;
    }

    @Override
    public final Class<T> getBeanType() {
        return type;
    }

    @Override
    public Set<Class<?>> getExposedTypes() {
        return Collections.EMPTY_SET;
    }

    @Override
    public final Optional<Class<?>> getDeclaringType() {
        if (constructor == null) {
            return Optional.of(type);
        }
        return Optional.of(constructor.declaringType);
    }

    @Override
    public final ConstructorInjectionPoint<T> getConstructor() {
        if (constructorInjectionPoint != null) {
            return constructorInjectionPoint;
        }
        if (constructor == null) {
            DefaultConstructorInjectionPoint<T> point = new DefaultConstructorInjectionPoint<>(
                this,
                getBeanType(),
                AnnotationMetadata.EMPTY_METADATA,
                Argument.ZERO_ARGUMENTS
            );
            if (environment != null) {
                point.configure(environment);
            }
            constructorInjectionPoint = point;
        } else if (constructor instanceof MethodReference methodConstructor) {
            if ("<init>".equals(methodConstructor.methodName)) {
                //noinspection unchecked
                DefaultConstructorInjectionPoint<T> point = new DefaultConstructorInjectionPoint<>(
                    this,
                    methodConstructor.declaringType,
                    methodConstructor.annotationMetadata,
                    methodConstructor.arguments
                );
                if (environment != null) {
                    point.configure(environment);
                }
                constructorInjectionPoint = point;
            } else {
                DefaultMethodConstructorInjectionPoint<T> point = new DefaultMethodConstructorInjectionPoint<>(
                    this,
                    methodConstructor.declaringType,
                    methodConstructor.methodName,
                    methodConstructor.arguments,
                    methodConstructor.annotationMetadata
                );
                if (environment != null) {
                    point.configure(environment);
                }
                constructorInjectionPoint = point;
            }
        } else if (constructor instanceof FieldReference fieldConstructor) {
            DefaultFieldConstructorInjectionPoint<T> point = new DefaultFieldConstructorInjectionPoint<>(
                this,
                fieldConstructor.declaringType,
                type,
                fieldConstructor.argument.getName(),
                fieldConstructor.argument.getAnnotationMetadata()
            );
            if (environment != null) {
                point.configure(environment);
            }
            constructorInjectionPoint = point;
        }
        return Objects.requireNonNull(constructorInjectionPoint);
    }

    @Override
    public final Collection<Class<?>> getRequiredComponents() {
        if (requiredComponents != null) {
            return requiredComponents;
        }
        Set<Class<?>> requiredComponents = new HashSet<>();
        Consumer<Argument> argumentConsumer = argument -> {
            if (argument.isContainerType() || argument.isProvider()) {
                argument.getFirstTypeVariable()
                        .map(Argument::getType)
                        .ifPresent(requiredComponents::add);
            } else {
                requiredComponents.add(argument.getType());
            }
        };
        if (constructor != null) {
            if (constructor instanceof MethodReference methodConstructor) {
                if (methodConstructor.arguments != null && methodConstructor.arguments.length > 0) {
                    for (Argument<?> argument : methodConstructor.arguments) {
                        argumentConsumer.accept(argument);
                    }
                }
            }
        }
        if (methodInjection != null) {
            for (MethodReference methodReference : methodInjection) {
                if (methodReference.annotationMetadata.hasDeclaredAnnotation(AnnotationUtil.INJECT)) {
                    if (methodReference.arguments != null && methodReference.arguments.length > 0) {
                        for (Argument<?> argument : methodReference.arguments) {
                            argumentConsumer.accept(argument);
                        }
                    }
                }
            }
        }
        if (fieldInjection != null) {
            for (FieldReference fieldReference : fieldInjection) {
                // Only injected fields are dependencies. @Value and @Property fields are also recorded here.
                if (fieldReference.argument.getAnnotationMetadata().hasAnnotation(AnnotationUtil.INJECT)) {
                    argumentConsumer.accept(fieldReference.argument);
                }
            }
        }
        if (annotationInjection != null) {
            for (AnnotationReference annotationReference : annotationInjection) {
                if (annotationReference.argument != null) {
                    argumentConsumer.accept(annotationReference.argument);
                }
            }
        }
        if (annotationMetadata != null) {
            Collections.addAll(requiredComponents, annotationMetadata.classValues(DependsOn.class));
        }
        this.requiredComponents = Collections.unmodifiableSet(requiredComponents);
        return this.requiredComponents;
    }

    @Override
    public final List<MethodInjectionPoint<T, ?>> getInjectedMethods() {
        if (methodInjection == null) {
            return Collections.emptyList();
        }
        if (methodInjectionPoints != null) {
            return methodInjectionPoints;
        }
        List<MethodInjectionPoint<T, ?>> methodInjectionPoints = new ArrayList<>(methodInjection.length);
        for (MethodReference methodReference : methodInjection) {
            MethodInjectionPoint<T, ?> methodInjectionPoint = new DefaultMethodInjectionPoint<>(
                    this,
                    methodReference.declaringType,
                    methodReference.methodName,
                    methodReference.arguments,
                    methodReference.annotationMetadata
            );
            methodInjectionPoints.add(methodInjectionPoint);
            if (environment != null) {
                ((EnvironmentConfigurable) methodInjectionPoint).configure(environment);
            }
        }
        this.methodInjectionPoints = Collections.unmodifiableList(methodInjectionPoints);
        return this.methodInjectionPoints;
    }

    @Override
    public final List<FieldInjectionPoint<T, ?>> getInjectedFields() {
        if (fieldInjection == null) {
            return Collections.emptyList();
        }
        if (fieldInjectionPoints != null) {
            return fieldInjectionPoints;
        }
        List<FieldInjectionPoint<T, ?>> fieldInjectionPoints = new ArrayList<>(fieldInjection.length);
        for (FieldReference fieldReference : fieldInjection) {
            //noinspection unchecked
            FieldInjectionPoint<T, ?> fieldInjectionPoint = new DefaultFieldInjectionPoint<>(
                    this,
                    fieldReference.declaringType,
                    fieldReference.argument.getType(),
                    fieldReference.argument.getName(),
                    fieldReference.argument.getAnnotationMetadata(),
                    fieldReference.argument.getTypeParameters(),
                    fieldReference.argument.isRawType()
            );
            if (environment != null) {
                ((EnvironmentConfigurable) fieldInjectionPoint).configure(environment);
            }
            fieldInjectionPoints.add(fieldInjectionPoint);
        }
        this.fieldInjectionPoints = Collections.unmodifiableList(fieldInjectionPoints);
        return this.fieldInjectionPoints;
    }

    @Override
    public final List<MethodInjectionPoint<T, ?>> getPostConstructMethods() {
        if (methodInjection == null) {
            return Collections.emptyList();
        }
        if (postConstructMethods != null) {
            return postConstructMethods;
        }
        List<MethodInjectionPoint<T, ?>> postConstructMethods = new ArrayList<>(1);
        for (MethodInjectionPoint<T, ?> methodInjectionPoint : getInjectedMethods()) {
            if (methodInjectionPoint.isPostConstructMethod()) {
                postConstructMethods.add(methodInjectionPoint);
            }
        }
        this.postConstructMethods = Collections.unmodifiableList(postConstructMethods);
        return this.postConstructMethods;
    }

    @Override
    public final List<MethodInjectionPoint<T, ?>> getPreDestroyMethods() {
        if (methodInjection == null) {
            return Collections.emptyList();
        }
        if (preDestroyMethods != null) {
            return preDestroyMethods;
        }
        List<MethodInjectionPoint<T, ?>> preDestroyMethods = new ArrayList<>(1);
        for (MethodInjectionPoint<T, ?> methodInjectionPoint : getInjectedMethods()) {
            if (methodInjectionPoint.isPreDestroyMethod()) {
                preDestroyMethods.add(methodInjectionPoint);
            }
        }
        this.preDestroyMethods = Collections.unmodifiableList(preDestroyMethods);
        return this.preDestroyMethods;
    }

    @Override
    public final String getName() {
        return getBeanType().getName();
    }

    @Override
    public T inject(BeanResolutionContext resolutionContext, BeanContext context, T bean) {
        return bean;
    }

    @Override
    public final List<ExecutableMethod<T, ?>> getExecutableMethods() {
        if (executableMethodsDefinition == null) {
            return Collections.emptyList();
        }
        return executableMethodsDefinition.getExecutableMethods();
    }

    /**
     * The {@link jakarta.annotation.PostConstruct} callbacks compiled in as executable methods, in invocation
     * order. Populated only for a bean that intercepts its post-construct phase.
     *
     * @return The post-construct callbacks, or an empty list
     * @see io.micronaut.inject.InitializingBeanDefinition#getPostConstructExecutableMethods()
     * @since 5.2.0
     */
    public final List<ExecutableMethod<T, ?>> getPostConstructExecutableMethods() {
        if (executableMethodsDefinition == null) {
            return Collections.emptyList();
        }
        return executableMethodsDefinition.getPostConstructExecutableMethods();
    }

    /**
     * The {@link jakarta.annotation.PreDestroy} callbacks compiled in as executable methods, in invocation
     * order. Populated only for a bean that intercepts its pre-destroy phase.
     *
     * @return The pre-destroy callbacks, or an empty list
     * @see io.micronaut.inject.DisposableBeanDefinition#getPreDestroyExecutableMethods()
     * @since 5.2.0
     */
    public final List<ExecutableMethod<T, ?>> getPreDestroyExecutableMethods() {
        if (executableMethodsDefinition == null) {
            return Collections.emptyList();
        }
        return executableMethodsDefinition.getPreDestroyExecutableMethods();
    }

    /**
     * Configures the bean for the given {@link BeanContext}. If the context features an
     * {@link Environment} this method configures the annotation metadata such that
     * environment aware values are returned.
     *
     * @param environment The environment
     */
    @Internal
    @Override
    public final void configure(Environment environment) {
        if (environment != null) {
            if (environment != this.environment || !cachedValuesConfigured) {
                configureCachedValues(environment);
            }
            this.environment = environment;
            if (constructorInjectionPoint instanceof EnvironmentConfigurable environmentConfigurable) {
                environmentConfigurable.configure(environment);
            }
            if (methodInjectionPoints != null) {
                for (MethodInjectionPoint<T, ?> methodInjectionPoint : methodInjectionPoints) {
                    if (methodInjectionPoint instanceof EnvironmentConfigurable environmentConfigurable) {
                        environmentConfigurable.configure(environment);
                    }
                }
            }
            if (fieldInjectionPoints != null) {
                for (FieldInjectionPoint<T, ?> fieldInjectionPoint : fieldInjectionPoints) {
                    if (fieldInjectionPoint instanceof EnvironmentConfigurable environmentConfigurable) {
                        environmentConfigurable.configure(environment);
                    }
                }
            }
            if (executableMethodsDefinition instanceof EnvironmentConfigurable environmentConfigurable) {
                environmentConfigurable.configure(environment);
            }
        }
    }

    @Override
    public void configure(BeanContext beanContext) {
        if (beanContext != null && !cachedValuesConfigured) {
            // a context that is not an application context configures no environment
            configureCachedValues(environment);
        }
        if (beanContext == null || !hasEvaluatedExpressions()) {
            return;
        }

        if (annotationMetadata instanceof EvaluatedAnnotationMetadata eam) {
            eam.configure(beanContext);
            eam.setBeanDefinition(this);
        }

        if (constructor != null) {
            if (constructor instanceof MethodReference mr) {
                if (mr.annotationMetadata instanceof EvaluatedAnnotationMetadata eam) {
                    eam.configure(beanContext);
                    eam.setBeanDefinition(this);
                }

                if (mr.arguments != null) {
                    for (Argument<?> argument: mr.arguments) {
                        if (argument instanceof ExpressionsAwareArgument<?> exprArg) {
                            exprArg.configure(beanContext);
                            exprArg.setBeanDefinition(this);
                        }
                    }
                }
            }
            if (constructor instanceof FieldReference fr
                    && fr.argument instanceof ExpressionsAwareArgument<?> exprArg) {
                exprArg.configure(beanContext);
                exprArg.setBeanDefinition(this);
            }
        }

        if (constructorInjectionPoint != null) {
            if (constructorInjectionPoint.getAnnotationMetadata() instanceof EvaluatedAnnotationMetadata eam) {
                eam.configure(beanContext);
                eam.setBeanDefinition(this);
            }
        }

        if (methodInjection != null) {
            for (MethodReference methodReference: methodInjection) {
                if (methodReference.annotationMetadata instanceof EvaluatedAnnotationMetadata eam) {
                    eam.configure(beanContext);
                    eam.setBeanDefinition(this);
                }

                if (methodReference.arguments != null) {
                    for (Argument<?> argument: methodReference.arguments) {
                        if (argument instanceof ExpressionsAwareArgument<?> exprArg) {
                            exprArg.configure(beanContext);
                            exprArg.setBeanDefinition(this);
                        }
                    }
                }
            }
        }

        if (methodInjectionPoints != null) {
            for (MethodInjectionPoint<T, ?> methodInjectionPoint : methodInjectionPoints) {
                if (methodInjectionPoint.getAnnotationMetadata() instanceof EvaluatedAnnotationMetadata eam) {
                    eam.configure(beanContext);
                    eam.setBeanDefinition(this);
                }
            }
        }

        if (fieldInjection != null) {
            for (FieldReference fieldReference: fieldInjection) {
                if (fieldReference.argument instanceof ExpressionsAwareArgument<?> exprArg) {
                    exprArg.configure(beanContext);
                    exprArg.setBeanDefinition(this);
                }
            }
        }

        if (fieldInjectionPoints != null) {
            for (FieldInjectionPoint<T, ?> fieldInjectionPoint : fieldInjectionPoints) {
                if (fieldInjectionPoint.getAnnotationMetadata() instanceof EvaluatedAnnotationMetadata eam) {
                    eam.configure(beanContext);
                    eam.setBeanDefinition(this);
                }
            }
        }

        if (executableMethodsDefinition instanceof BeanContextConfigurable ctxConfigurable) {
            ctxConfigurable.configure(beanContext);
        }
    }

    /**
     * Allows printing warning messages produced by the compiler.
     *
     * @param message The message
     * @deprecated No longer used
     */
    @Internal
    @Deprecated(forRemoval = true, since = "4.4.0")
    protected final void warn(String message) {
    }

    /**
     * Allows printing warning messages produced by the compiler.
     *
     * @param type     The type
     * @param method   The method
     * @param property The property
     * @deprecated No longer used
     */
    @SuppressWarnings("unused")
    @Internal
    @Deprecated(forRemoval = true, since = "4.4.0")
    protected final void warnMissingProperty(Class type, String method, String property) {
    }

    /**
     * Implementing possible {@link io.micronaut.inject.ParametrizedInstantiatableBeanDefinition#getRequiredArguments()}.
     *
     * @return The arguments required to construct parametrized bean
     */
    public final Argument<?>[] getRequiredArguments() {
        if (requiredParametrizedArguments == null) {
            if (this instanceof ParametrizedInstantiatableBeanDefinition<?> parametrizedInstantiatableBeanDefinition) {
                requiredParametrizedArguments = ParametrizedInstantiatableBeanDefinition.resolveRequiredArguments(parametrizedInstantiatableBeanDefinition);
            } else {
                requiredParametrizedArguments = Argument.ZERO_ARGUMENTS;
            }
        }
        return requiredParametrizedArguments;
    }

    /**
     * Implementing possible {@link io.micronaut.inject.ParametrizedInstantiatableBeanDefinition#instantiate(BeanResolutionContext, BeanContext)}.
     *
     * @param resolutionContext      The {@link BeanResolutionContext}
     * @param context                The {@link BeanContext}
     * @param requiredArgumentValues The required arguments values. The keys should match the names of the arguments
     *                               returned by {@link #getRequiredArguments()}
     * @return The instantiated bean
     * @throws BeanInstantiationException If the bean cannot be instantiated for the arguments supplied
     * @deprecated The method moved to {@link ParametrizedInstantiatableBeanDefinition}
     */
    @Deprecated(forRemoval = true, since = "5.0")
    public T instantiate(BeanResolutionContext resolutionContext,
                               BeanContext context,
                               @Nullable Map<String, Object> requiredArgumentValues) throws BeanInstantiationException {
        if (this instanceof ParametrizedInstantiatableBeanDefinition<?> parametrizedInstantiatableBeanDefinition) {
            return doInstantiate(
                resolutionContext,
                context,
                ParametrizedInstantiatableBeanDefinition.resolveParameterizedArgumentValues(resolutionContext, parametrizedInstantiatableBeanDefinition, requiredArgumentValues)
            );
        }
        return doInstantiate(
            resolutionContext,
            context,
            requiredArgumentValues == null ? Collections.emptyMap() : new LinkedHashMap<>(requiredArgumentValues)
        );
    }

    /**
     * Method to be implemented by the generated code if the bean definition is implementing {@link io.micronaut.inject.ParametrizedInstantiatableBeanDefinition}.
     *
     * @param resolutionContext      The resolution context
     * @param context                The bean context
     * @param requiredArgumentValues The required arguments
     * @return The built instance
     * @deprecated The method moved to {@link ParametrizedInstantiatableBeanDefinition}
     */
    @Internal
    @UsedByGeneratedCode
    @Deprecated(forRemoval = true, since = "5.0")
    protected T doInstantiate(BeanResolutionContext resolutionContext, BeanContext context, Map<String, Object> requiredArgumentValues) {
        throw new IllegalStateException("Method must be implemented for 'ParametrizedInstantiatableBeanDefinition' instance!");
    }

    /**
     * Default postConstruct hook that only invokes methods that require reflection. Generated subclasses should
     * override to call methods that don't require reflection.
     *
     * @param resolutionContext The resolution hook
     * @param context           The context
     * @param bean              The bean
     * @return The bean
     */
    @SuppressWarnings({"unused", "unchecked"})
    @Internal
    @UsedByGeneratedCode
    protected Object postConstruct(BeanResolutionContext resolutionContext, BeanContext context, Object bean) {
        final List<Map.Entry<Class<?>, ListenersSupplier<BeanInitializedEventListener>>> beanInitializedEventListeners
                = ((DefaultBeanContext) context).beanInitializedEventListeners;
        if (CollectionUtils.isNotEmpty(beanInitializedEventListeners)) {
            Class<T> beanType = getBeanType();
            List<ListenersSupplier.ListenerAndOrder<BeanInitializedEventListener>> listeners = null;
            for (Map.Entry<Class<?>, ListenersSupplier<BeanInitializedEventListener>> entry : beanInitializedEventListeners) {
                if (entry.getKey().isAssignableFrom(beanType)) {
                    for (ListenersSupplier.ListenerAndOrder<BeanInitializedEventListener> listener : entry.getValue().get(resolutionContext)) {
                        if (listeners == null) {
                            listeners = new ArrayList<>(2);
                        }
                        listeners.add(listener);
                    }
                }
            }
            if (listeners != null) {
                if (listeners.size() > 1) {
                    OrderUtil.sort(listeners);
                }
                BeanInitializingEvent event = new BeanInitializingEvent(context, this, bean);
                for (ListenersSupplier.ListenerAndOrder<BeanInitializedEventListener> listener : listeners) {
                    bean = listener.bean().onInitialized(event);
                    if (bean == null) {
                        throw new BeanInstantiationException(resolutionContext, "Listener [" + listener + "] returned null from onInitialized event");
                    }
                }
            }
        }
        if (bean instanceof LifeCycle<?> lifeCycle) {
            bean = lifeCycle.start();
        }
        return bean;
    }

    /**
     * Default preDestroy hook that only invokes methods that require reflection. Generated subclasses should override
     * to call methods that don't require reflection.
     *
     * @param resolutionContext The resolution hook
     * @param context           The context
     * @param bean              The bean
     * @return The bean
     */
    @Internal
    @UsedByGeneratedCode
    protected Object preDestroy(BeanResolutionContext resolutionContext, BeanContext context, Object bean) {
        if (bean instanceof LifeCycle<?> lifeCycle) {
            bean = lifeCycle.stop();
        }
        return bean;
    }

    /**
     * Check if the class is an inner configuration.
     *
     * @param clazz The class to check
     * @return true if the inner configuration
     */
    @Internal
    @UsedByGeneratedCode
    protected boolean isInnerConfiguration(Class<?> clazz) {
        return false;
    }


    /**
     * Checks whether the bean should be loaded.
     *
     * @param resolutionContext - the resolution context
     * @param context           - the bean context
     */
    @Internal
    @UsedByGeneratedCode
    protected void checkIfShouldLoad(BeanResolutionContext resolutionContext, BeanContext context) {
    }

    /**
     * Check the value of the injected bean property to decide whether the
     * bean should be loaded.
     *
     * @param injectedBeanPropertyName the name of the injected bean property
     * @param beanPropertyValue        the value of injected bean property
     * @param requiredValue            the value which is required for the bean to be loaded
     * @param notEqualsValue           the value which bean property should not be equal to for the bean to be loaded
     */
    @Internal
    @UsedByGeneratedCode
    protected final void checkInjectedBeanPropertyValue(String injectedBeanPropertyName,
                                                        @Nullable Object beanPropertyValue,
                                                        @Nullable String requiredValue,
                                                        @Nullable String notEqualsValue) {
        if (beanPropertyValue instanceof Optional optional) {
            beanPropertyValue = optional.orElse(null);
        }

        String convertedValue = ConversionService.SHARED.convert(beanPropertyValue, String.class).orElse(null);
        if (convertedValue == null && notEqualsValue == null) {
            throw new DisabledBeanException("Bean [" + getBeanType() + "] is disabled since required bean property [" + injectedBeanPropertyName + "] id not set");
        } else if (convertedValue != null) {
            if (requiredValue != null && !convertedValue.equals(requiredValue)) {
                throw new DisabledBeanException("Bean [" + getBeanType() + "] is disabled since bean property [" + injectedBeanPropertyName + "] " +
                        "value is not equal to [" + requiredValue + "]");
            } else if (requiredValue == null && convertedValue.equals(notEqualsValue)) {
                throw new DisabledBeanException("Bean [" + getBeanType() + "] is disabled since bean property [" + injectedBeanPropertyName + "] " +
                        "value is equal to [" + notEqualsValue + "]");
            }
        }
    }

    /**
     * Invoke a bean method that requires reflection.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param methodIndex       The method index
     * @param bean              The bean
     * @param methodArgs        The method args
     */
    @Internal
    @SuppressWarnings("WeakerAccess")
    protected final void invokeMethodWithReflection(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, Object bean, Object[] methodArgs) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        if (ClassUtils.REFLECTION_LOGGER.isDebugEnabled()) {
            ClassUtils.REFLECTION_LOGGER.debug("Bean of type [{}] uses reflection to inject method: '{}'", getBeanType(), methodRef.methodName);
        }
        try {
            Class<?>[] classArray = Argument.toClassArray(methodRef.arguments);
            Method method = ReflectionUtils.getMethod(
                methodRef.declaringType,
                methodRef.methodName,
                classArray
            ).orElseThrow(() -> ReflectionUtils.newNoSuchMethodError(methodRef.declaringType, methodRef.methodName, classArray));
            method.setAccessible(true);
            ReflectionUtils.invokeMethod(bean, method, methodArgs);
        } catch (Throwable e) {
            if (e instanceof BeanContextException exception) {
                throw exception;
            } else {
                throw new DependencyInjectionException(resolutionContext, "Error invoking method: " + methodRef.methodName, e);
            }
        }
    }

    /**
     * Sets the value of a field of an object that requires reflection.
     *
     * @param resolutionContext The resolution context
     * @param context           The object context
     * @param index             The index of the field
     * @param object            The object whose field should be modifie
     * @param value             The instance being set
     */
    @SuppressWarnings("unused")
    @Internal
    protected final void setFieldWithReflection(BeanResolutionContext resolutionContext, BeanContext context, int index, Object object, Object value) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[index];
        try {
            if (ClassUtils.REFLECTION_LOGGER.isDebugEnabled()) {
                ClassUtils.REFLECTION_LOGGER.debug("Bean of type [{}] uses reflection to inject field: '{}'", getBeanType(), fieldRef.argument.getName());
            }
            Field field = ReflectionUtils.getRequiredField(fieldRef.declaringType, fieldRef.argument.getName());
            field.setAccessible(true);
            field.set(object, value);
        } catch (Throwable e) {
            if (e instanceof BeanContextException exception) {
                throw exception;
            } else {
                throw new DependencyInjectionException(resolutionContext, "Error setting field value: " + e.getMessage(), e);
            }
        }
    }

    /**
     * Obtains a value for the given method argument.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param qualifier         The qualifier
     * @return The value
     */
    @SuppressWarnings({"unused"})
    @Internal
    @Deprecated
    @Nullable
    protected final Object getValueForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Qualifier qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = methodRef.arguments[argIndex];
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveValue(resolutionContext, context, methodRef.annotationMetadata, argument, qualifier);
        }
    }

    /**
     * Obtains a property value for the given method argument.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param propertyValue     The property value
     * @param cliProperty       The cli property
     * @return The value
     */
    @SuppressWarnings({"unused"})
    @Internal
    @Nullable
    protected final Object getPropertyValueForMethodArgument(BeanResolutionContext resolutionContext,
                                                             BeanContext context,
                                                             int methodIndex,
                                                             int argIndex,
                                                             String propertyValue,
                                                             String cliProperty) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = methodRef.arguments[argIndex];
        try (BeanResolutionContext.Path path = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            Object val = resolvePropertyValue(resolutionContext, argument, propertyValue, cliProperty);
            if (this instanceof ValidatedBeanDefinition validatedBeanDefinition) {
                validatedBeanDefinition.validateBeanArgument(
                    resolutionContext,
                    Objects.requireNonNull(path.peek()).getInjectionPoint(),
                    argument,
                    argIndex,
                    val
                );
            }
            return val;
        }
    }

    /**
     * Obtains a placeholder value for the given method argument.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param value             The property value
     * @return The value
     */
    @SuppressWarnings({"unused"})
    @Internal
    @Nullable
    protected final Object getPropertyPlaceholderValueForMethodArgument(BeanResolutionContext resolutionContext,
                                                                        BeanContext context,
                                                                        int methodIndex,
                                                                        int argIndex,
                                                                        String value) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = methodRef.arguments[argIndex];
        try (BeanResolutionContext.Path path = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            Object val = resolutionContext.resolvePropertyValue(argument, value, null, true);
            validateBeanArgument(resolutionContext, path, argument, argIndex, val);
            return val;
        }
    }

    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getEvaluatedExpressionValueForMethodArgument(int methodIndex,
                                                                        int argIndex) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = methodRef.arguments[argIndex];
        return getExpressionValueForArgument(argument);
    }

    /**
     * Obtains a property value for the given method argument.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param setterName        The setter name
     * @param argument          The argument
     * @param propertyValue     The property value
     * @param cliProperty       The cli property
     * @return The value
     */
    @SuppressWarnings({"unused"})
    @Internal
    @Nullable
    protected final Object getPropertyValueForSetter(BeanResolutionContext resolutionContext,
                                                     BeanContext context,
                                                     String setterName,
                                                     Argument<?> argument,
                                                     String propertyValue,
                                                     String cliProperty) {
        try (BeanResolutionContext.Path path = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, setterName, argument, new Argument[]{argument})) {
            Object val = resolvePropertyValue(resolutionContext, argument, propertyValue, cliProperty);
            if (this instanceof ValidatedBeanDefinition validatedBeanDefinition) {
                validatedBeanDefinition.validateBeanArgument(
                    resolutionContext,
                    Objects.requireNonNull(path.peek()).getInjectionPoint(),
                    argument,
                    0,
                    val
                );
            }
            return val;
        }
    }

    /**
     * Obtains a placeholder value for the given method argument.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param setterName        The setter name
     * @param argument          The argument
     * @param value             The value
     * @return The value
     */
    @SuppressWarnings({"unused"})
    @Internal
    @Nullable
    protected final Object getPropertyPlaceholderValueForSetter(BeanResolutionContext resolutionContext,
                                                                BeanContext context,
                                                                String setterName,
                                                                Argument<?> argument,
                                                                String value) {
        try (BeanResolutionContext.Path path = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, setterName, argument, new Argument[]{argument})) {
            Object val = resolutionContext.resolvePropertyValue(argument, value, null, true);
            validateBeanArgument(resolutionContext, path, argument, 0, val);
            return val;
        }
    }

    /**
     * Obtains a value for the given method argument.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param isValuePrefix     Is value prefix in cases when beans are requested
     * @return The value
     */
    @Internal
    @UsedByGeneratedCode
    @Deprecated
    protected final boolean containsValueForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, boolean isValuePrefix) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        AnnotationMetadata parentAnnotationMetadata = methodRef.annotationMetadata;
        Argument<?> argument = methodRef.arguments[argIndex];
        return resolveContainsValue(resolutionContext, parentAnnotationMetadata, argument, isValuePrefix);
    }

    /**
     * Obtains a bean definition for the method at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean
     */
    @Internal
    @SuppressWarnings("WeakerAccess")
    @UsedByGeneratedCode
    @Nullable
    protected final <K> K getBeanForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Qualifier<K> qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<K> argument = resolveArgument(context, argIndex, methodRef.arguments);
        BeanResolutionContext.Path path = resolutionContext.getPath();
        try (BeanResolutionContext.Path ignored = path
                .pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveBean(
                resolutionContext,
                argument,
                qualifier,
                !InjectionPoint.isInjectionRequired(methodRef.annotationMetadata)
            );
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final boolean isMethodResolved(int methodIndex, @Nullable Object[] parameters) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?>[] arguments = methodRef.arguments;
        if (arguments.length != parameters.length) {
            return false;
        }
        for (int i = 0; i < parameters.length; i++) {
            Object value = parameters[i];
            if (value == null) {
                Argument<?> argument = arguments[i];
                if (!argument.isDeclaredNullable()
                    && !InjectionPoint.isInjectionRequired(methodRef.annotationMetadata)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Obtains all bean definitions for a method argument at the given index.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argumentIndex     The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @param <R>               The result collection type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <K, R extends Collection<K>> R getBeansOfTypeForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argumentIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<R> argument = resolveArgument(context, argumentIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored =
                     resolutionContext.getPath().pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return (R) resolveBeansOfType(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object getBeansOfTypeForMethodArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argumentIndex, Argument genericType, Qualifier qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = resolveArgument(context, argumentIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored =
                     resolutionContext.getPath().pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveBeansOfType(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean definition for the method at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param setterName        The setter name
     * @param argument          The argument
     * @param qualifier         The qualifier
     * @return The resolved bean
     */
    @Internal
    @SuppressWarnings("WeakerAccess")
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanForSetter(BeanResolutionContext resolutionContext, BeanContext context, String setterName, Argument argument, Qualifier qualifier) {
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, setterName, argument, new Argument[]{argument})) {
            return resolveBean(resolutionContext, argument, qualifier, !InjectionPoint.isInjectionRequired(argument.getAnnotationMetadata()));
        }
    }

    /**
     * Obtains all bean definitions for a method argument at the given index.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param setterName        The setter name
     * @param argument          The argument
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final Collection<Object> getBeansOfTypeForSetter(BeanResolutionContext resolutionContext, BeanContext context, String setterName, Argument argument, Argument genericType, Qualifier qualifier) {
        try (BeanResolutionContext.Path ignored =
                     resolutionContext.getPath().pushMethodArgumentResolve(this, setterName, argument, new Argument[]{argument})) {
            return (Collection<Object>) resolveBeansOfType(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains an optional bean for the method at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <K> Optional<K> findBeanForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<K> argument = resolveArgument(context, argIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored =
                     resolutionContext.getPath().pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return (Optional<K>) resolveOptionalBean(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object findBeanForMethodArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Argument genericType, Qualifier qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = resolveArgument(context, argIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored =
                     resolutionContext.getPath().pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveOptionalBean(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for the method at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final Stream<?> getStreamOfTypeForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Argument genericType, Qualifier qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = resolveArgument(context, argIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored =
                     resolutionContext.getPath().pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveStreamOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for the method at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @return The resolved bean
     * @param <V>               The bean type
     */
    @Internal
    @UsedByGeneratedCode
    protected final <V> Map<String, V> getMapOfTypeForMethodArgument(
        BeanResolutionContext resolutionContext,
        BeanContext context,
        int methodIndex,
        int argIndex,
        Argument<V> genericType,
        Qualifier<V> qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<Map<String, V>> argument = resolveArgument(context, argIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored =
                 resolutionContext.getPath().pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return (Map<String, V>) resolveMapOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object getMapOfTypeForMethodArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Argument genericType, Qualifier qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = resolveArgument(context, argIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored =
                     resolutionContext.getPath().pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveMapOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean definition for a constructor at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param qualifier         The qualifier
     * @return The resolved bean
     */
    /**
     * Obtains the value of a constructor argument from its {@link io.micronaut.context.annotation.ResolveWith} provider.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param providerType      The provider type
     * @param qualifier         The qualifier
     * @return The resolved value
     * @since 5.3.0
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanFromProviderForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argIndex, Class<? extends BeanInjectionProvider> providerType, @Nullable Qualifier qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = resolveArgument(context, argIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushConstructorResolve(this, argument)) {
            return resolveBeanFromProvider(resolutionContext, argument, providerType, qualifier, false);
        }
    }

    /**
     * Obtains the value of a method argument from its {@link io.micronaut.context.annotation.ResolveWith} provider.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argIndex          The argument index
     * @param providerType      The provider type
     * @param qualifier         The qualifier
     * @return The resolved value
     * @since 5.3.0
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanFromProviderForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Class<? extends BeanInjectionProvider> providerType, @Nullable Qualifier qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = resolveArgument(context, argIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveBeanFromProvider(resolutionContext, argument, providerType, qualifier,
                !InjectionPoint.isInjectionRequired(methodRef.annotationMetadata));
        }
    }

    /**
     * Obtains the value of a setter argument from its {@link io.micronaut.context.annotation.ResolveWith} provider.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param setterName        The setter name
     * @param argument          The argument
     * @param providerType      The provider type
     * @param qualifier         The qualifier
     * @return The resolved value
     * @since 5.3.0
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanFromProviderForSetter(BeanResolutionContext resolutionContext, BeanContext context, String setterName, Argument argument, Class<? extends BeanInjectionProvider> providerType, @Nullable Qualifier qualifier) {
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, setterName, argument, new Argument[]{argument})) {
            return resolveBeanFromProvider(resolutionContext, argument, providerType, qualifier,
                !InjectionPoint.isInjectionRequired(argument.getAnnotationMetadata()));
        }
    }

    /**
     * Obtains the value of a field from its {@link io.micronaut.context.annotation.ResolveWith} provider.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param providerType      The provider type
     * @param qualifier         The qualifier
     * @return The resolved value
     * @since 5.3.0
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanFromProviderForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Class<? extends BeanInjectionProvider> providerType, @Nullable Qualifier qualifier) {
        Argument<?> argument = resolveArgument(context, Objects.requireNonNull(fieldInjection)[fieldIndex].argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveBeanFromProvider(resolutionContext, argument, providerType, qualifier,
                !InjectionPoint.isInjectionRequired(argument.getAnnotationMetadata()));
        }
    }

    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argIndex, Qualifier qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = resolveArgument(context, argIndex, constructorMethodRef.arguments);
        BeanResolutionContext.Path path = resolutionContext.getPath();
        if (argument != null && argument.isDeclaredNullable()) {
            BeanResolutionContext.Segment<?, ?> current = path.peek();
            if (current != null && current.getArgument().equals(argument)) {
                return null;
            }
        }
        try (BeanResolutionContext.Path ignored = path
                .pushConstructorResolve(this, argument)) {
            return resolveBean(resolutionContext, argument, qualifier, false);
        }
    }

    /**
     * Obtains a value for a bean definition for a constructor at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param qualifier         The qualifier
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Deprecated
    @Nullable
    protected final Object getValueForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argIndex, Qualifier qualifier) {
        MethodReference constructorRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = constructorRef.arguments[argIndex];
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            try {
                Object result = resolveValue(resolutionContext, context, constructorRef.annotationMetadata, argument, qualifier);

                if (this instanceof ValidatedBeanDefinition validatedBeanDefinition) {
                    validatedBeanDefinition.validateBeanArgument(
                            resolutionContext,
                            getConstructor(),
                            argument,
                            argIndex,
                            result
                    );
                }

                return result;
            } catch (NoSuchBeanException | BeanInstantiationException e) {
                throw new DependencyInjectionException(resolutionContext, argument, e);
            }
        }
    }

    /**
     * Obtains a property value for a bean definition for a constructor at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param propertyValue     The property value
     * @param cliProperty       The cli property
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getPropertyValueForConstructorArgument(BeanResolutionContext resolutionContext,
                                                                  BeanContext context,
                                                                  int argIndex,
                                                                  String propertyValue,
                                                                  String cliProperty) {
        MethodReference constructorRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = constructorRef.arguments[argIndex];
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            try {
                Object result = resolvePropertyValue(resolutionContext, argument, propertyValue, cliProperty);

                if (this instanceof ValidatedBeanDefinition validatedBeanDefinition) {
                    validatedBeanDefinition.validateBeanArgument(
                            resolutionContext,
                            getConstructor(),
                            argument,
                            argIndex,
                            result
                    );
                }

                return result;
            } catch (NoSuchBeanException | BeanInstantiationException e) {
                throw new DependencyInjectionException(resolutionContext, argument, e);
            }
        }
    }

    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getEvaluatedExpressionValueForConstructorArgument(int argIndex) {
        MethodReference constructorRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = constructorRef.arguments[argIndex];
        return getExpressionValueForArgument(argument);
    }

    /**
     * Obtains a property value for a bean definition for a constructor at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param propertyValue     The property value
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getPropertyPlaceholderValueForConstructorArgument(BeanResolutionContext resolutionContext,
                                                                             BeanContext context,
                                                                             int argIndex,
                                                                             String propertyValue) {
        MethodReference constructorRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = constructorRef.arguments[argIndex];
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            try {
                Object result = resolutionContext.resolvePropertyValue(argument, propertyValue, null, true);

                if (this instanceof ValidatedBeanDefinition validatedBeanDefinition) {
                    validatedBeanDefinition.validateBeanArgument(
                            resolutionContext,
                            getConstructor(),
                            argument,
                            argIndex,
                            result
                    );
                }

                return result;
            } catch (NoSuchBeanException | BeanInstantiationException e) {
                throw new DependencyInjectionException(resolutionContext, argument, e);
            }
        }
    }

    /**
     * Obtains all bean definitions for a constructor argument at the given index.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argumentIndex     The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final Collection<Object> getBeansOfTypeForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argumentIndex, Argument genericType, Qualifier qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument argument = resolveArgument(context, argumentIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return (Collection<Object>) resolveBeansOfType(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object getBeansOfTypeForConstructorArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int argumentIndex, Argument genericType, Qualifier qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = resolveArgument(context, argumentIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return resolveBeansOfType(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for a constructor argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argumentIndex     The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @param <R>               The result collection type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K, R extends Collection<BeanRegistration<K>>> R getBeanRegistrationsForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argumentIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<R> argument = resolveArgument(context, argumentIndex, Objects.requireNonNull(constructorMethodRef).arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return resolveBeanRegistrations(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanRegistrationsForConstructorArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int argumentIndex, Argument genericType, Qualifier qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = resolveArgument(context, argumentIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return resolveBeanRegistrationsAsObject(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean registration for a method injection point.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argumentIndex     The arg index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean registration
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K> BeanRegistration<K> getBeanRegistrationForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argumentIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<K> argument = resolveArgument(context, argumentIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return resolveBeanRegistration(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for a method injection point.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argIndex          The arg index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @param <R>               The result collection type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K, R extends Collection<BeanRegistration<K>>> R getBeanRegistrationsForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference methodReference = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<R> argument = resolveArgument(context, argIndex, methodReference.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, methodReference.methodName, argument, methodReference.arguments)) {
            return resolveBeanRegistrations(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanRegistrationsForMethodArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Argument genericType, Qualifier qualifier) {
        MethodReference methodReference = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<?> argument = resolveArgument(context, argIndex, methodReference.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, methodReference.methodName, argument, methodReference.arguments)) {
            return resolveBeanRegistrationsAsObject(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean registration for a method injection point.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param methodIndex       The method index
     * @param argIndex          The arg index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean registration
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K> BeanRegistration<K> getBeanRegistrationForMethodArgument(BeanResolutionContext resolutionContext, BeanContext context, int methodIndex, int argIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference methodRef = Objects.requireNonNull(methodInjection)[methodIndex];
        Argument<K> argument = resolveArgument(context, argIndex, methodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushMethodArgumentResolve(this, methodRef.methodName, argument, methodRef.arguments)) {
            return resolveBeanRegistration(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for a constructor argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <K> Stream<K> getStreamOfTypeForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<K> argument = resolveArgument(context, argIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return resolveStreamOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for a constructor argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @return The resolved bean
     * @param <V>               The bean type
     */
    @Internal
    @UsedByGeneratedCode
    protected final <V> Map<String, V> getMapOfTypeForConstructorArgument(
        BeanResolutionContext resolutionContext,
        BeanContext context,
        int argIndex,
        Argument<V> genericType,
        Qualifier<V> qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<Map<String, V>> argument = resolveArgument(context, argIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return (Map<String, V>) resolveMapOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object getMapOfTypeForConstructorArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int argIndex, Argument genericType, Qualifier qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = resolveArgument(context, argIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return resolveMapOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for a constructor argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argIndex          The argument index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <K> Optional<K> findBeanForConstructorArgument(BeanResolutionContext resolutionContext, BeanContext context, int argIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<K> argument = resolveArgument(context, argIndex, Objects.requireNonNull(constructorMethodRef).arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return (Optional<K>) resolveOptionalBean(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object findBeanForConstructorArgumentObject(BeanResolutionContext resolutionContext, BeanContext context, int argIndex, Argument genericType, Qualifier qualifier) {
        MethodReference constructorMethodRef = (MethodReference) Objects.requireNonNull(constructor);
        Argument<?> argument = resolveArgument(context, argIndex, constructorMethodRef.arguments);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushConstructorResolve(this, argument)) {
            return resolveOptionalBean(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean definition for the field at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K> K getBeanForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Qualifier<K> qualifier) {
        final Argument<K> argument = resolveArgument(context, Objects.requireNonNull(fieldInjection)[fieldIndex].argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveBean(resolutionContext, argument, qualifier, !InjectionPoint.isInjectionRequired(argument.getAnnotationMetadata()));
        }
    }

    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K> K getBeanForAnnotation(BeanResolutionContext resolutionContext, BeanContext context, int annotationBeanIndex, Qualifier<K> qualifier) {
        final Argument<K> argument = resolveArgument(context, Objects.requireNonNull(annotationInjection)[annotationBeanIndex].argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath()
                .pushAnnotationResolve(this, argument)) {
            return resolveBean(resolutionContext, argument, qualifier, false);
        }
    }

    /**
     * Obtains a value for the given field from the bean context
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The index of the field
     * @param qualifier         The qualifier
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Deprecated
    @Nullable
    protected final Object getValueForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Qualifier qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        try (BeanResolutionContext.Path path = resolutionContext.getPath().pushFieldResolve(this, fieldRef.argument)) {
            Object val = resolveValue(resolutionContext, context, fieldRef.argument.getAnnotationMetadata(), fieldRef.argument, qualifier);
            validateBeanArgument(resolutionContext, path, fieldRef.argument, 0, val);
            return val;
        }
    }

    /**
     * Obtains a property value for the given field from the bean context
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argument          The argument
     * @param propertyValue     The property value
     * @param cliProperty       The clie property name
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Deprecated
    @Nullable
    protected final Object getPropertyValueForField(BeanResolutionContext resolutionContext, BeanContext context, Argument argument, String propertyValue, String cliProperty) {
        try (BeanResolutionContext.Path path = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            Object val = resolvePropertyValue(resolutionContext, argument, propertyValue, cliProperty);
            validateBeanArgument(resolutionContext, path, argument, 0, val);
            return val;
        }
    }

    /**
     * Obtains a property placeholder value for the given field from the bean context
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param argument          The argument
     * @param placeholder       The placeholder
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Deprecated
    @Nullable
    protected final Object getPropertyPlaceholderValueForField(BeanResolutionContext resolutionContext, BeanContext context, Argument argument, String placeholder) {
        try (BeanResolutionContext.Path path = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            Object val = resolutionContext.resolvePropertyValue(argument, placeholder, null, true);
            validateBeanArgument(resolutionContext, path, argument, 0, val);
            return val;
        }
    }

    /**
     * Validates an injected value against the constraints declared on its injection point when this
     * definition is a {@link ValidatedBeanDefinition}. The injection point is the segment on top of
     * the given path, so this covers fields (a {@link FieldInjectionPoint}) as well as method
     * arguments. Beans that only carry constraints on {@code @Value}/{@code @Property} injection
     * points rely on this call because the generated {@code validate} does not run full bean
     * validation for them.
     *
     * @param resolutionContext The resolution context
     * @param path              The resolution path whose top segment is the injection point
     * @param argument          The argument being injected
     * @param index             The argument index
     * @param value             The resolved value
     */
    private void validateBeanArgument(BeanResolutionContext resolutionContext,
                                      BeanResolutionContext.Path path,
                                      Argument<?> argument,
                                      int index,
                                      @Nullable Object value) {
        if (this instanceof ValidatedBeanDefinition validatedBeanDefinition) {
            validatedBeanDefinition.validateBeanArgument(
                resolutionContext,
                Objects.requireNonNull(path.peek()).getInjectionPoint(),
                argument,
                index,
                value
            );
        }
    }

    /**
     * Resolve a value for the given field of the given type and path.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param propertyType      The required property type
     * @param propertyPath      The property path
     * @param <T1>              The generic type
     * @return An optional value
     */
    @Internal
    @UsedByGeneratedCode
    protected final <T1> Optional<T1> getValueForPath(
            BeanResolutionContext resolutionContext,
            BeanContext context,
            Argument<T1> propertyType,
            String propertyPath) {
        if (context instanceof PropertyResolver propertyResolver) {
            String valString = resolveKey(resolutionContext, propertyResolver, propertyPath, propertyType);

            return propertyResolver.getProperty(valString, ConversionContext.of(propertyType));
        }
        return Optional.empty();
    }

    /**
     * Obtains a value for the given field argument.
     *
     * @param resolutionContext The resolution context
     * @param context           The bean context
     * @param fieldIndex        The field index
     * @param isValuePrefix     Is value prefix in cases when beans are requested
     * @return True if it does
     */
    @Internal
    @UsedByGeneratedCode
    @Deprecated
    protected final boolean containsValueForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, boolean isValuePrefix) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        return resolveContainsValue(resolutionContext, fieldRef.argument.getAnnotationMetadata(), fieldRef.argument, isValuePrefix);
    }

    /**
     * If this bean is a {@link ConfigurationProperties} bean return whether any properties for it are configured
     * within the context.
     *
     * @param resolutionContext the resolution context
     * @param context           The context
     * @return True if it does
     */
    @Internal
    @UsedByGeneratedCode
    protected final boolean containsProperties(BeanResolutionContext resolutionContext, BeanContext context) {
        return containsProperties(resolutionContext, context, null);
    }

    /**
     * If this bean is a {@link ConfigurationProperties} bean return whether any properties for it are configured
     * within the context.
     *
     * @param resolutionContext the resolution context
     * @param context           The context
     * @param subProperty       The subproperty to check
     * @return True if it does
     */
    @Internal
    @UsedByGeneratedCode
    protected final boolean containsProperties(@SuppressWarnings("unused") BeanResolutionContext resolutionContext, BeanContext context, @Nullable String subProperty) {
        return precalculatedInfo.isConfigurationProperties;
    }

    /**
     * Obtains all bean definitions for the field at the given index.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @param <R>               The result collection type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <K, R extends Collection<K>> Object getBeansOfTypeForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        // Keep Object type for backwards compatibility
        final FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        final Argument<R> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveBeansOfType(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object getBeansOfTypeForFieldObject(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument genericType, Qualifier qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<?> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveBeansOfType(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains all bean definitions for a field injection point.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @param <R>               The result collection type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K, R extends Collection<BeanRegistration<K>>> R getBeanRegistrationsForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<R> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveBeanRegistrations(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final Object getBeanRegistrationsForFieldObject(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument genericType, Qualifier qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<?> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveBeanRegistrationsAsObject(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean registration for a field injection point.
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean registration
     */
    @Internal
    @UsedByGeneratedCode
    @Nullable
    protected final <K> BeanRegistration<K> getBeanRegistrationForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<K> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveBeanRegistration(resolutionContext, context, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains an optional for the field at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <K> Optional<K> findBeanForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<K> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return (Optional<K>) resolveOptionalBean(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object findBeanForFieldObject(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument genericType, Qualifier qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<?> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveOptionalBean(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean definition for the field at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <K>               The bean type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <K> Stream<K> getStreamOfTypeForField(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument<K> genericType, Qualifier<K> qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<K> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveStreamOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    /**
     * Obtains a bean definition for the field at the given index and the argument at the given index
     * <p>
     * Warning: this method is used by internal generated code and should not be called by user code.
     *
     * @param resolutionContext The resolution context
     * @param context           The context
     * @param fieldIndex        The field index
     * @param genericType       The generic type
     * @param qualifier         The qualifier
     * @param <V>               The bean type
     * @return The resolved bean
     */
    @Internal
    @UsedByGeneratedCode
    protected final <V> Map<String, V> getMapOfTypeForField(
        BeanResolutionContext resolutionContext,
        BeanContext context, int fieldIndex,
        Argument<V> genericType,
        Qualifier<V> qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        @SuppressWarnings("unchecked")
        Argument<Map<String, V>> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return (Map<String, V>) resolveMapOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final Object getMapOfTypeForFieldObject(BeanResolutionContext resolutionContext, BeanContext context, int fieldIndex, Argument genericType, Qualifier qualifier) {
        FieldReference fieldRef = Objects.requireNonNull(fieldInjection)[fieldIndex];
        Argument<?> argument = resolveArgument(context, fieldRef.argument);
        try (BeanResolutionContext.Path ignored = resolutionContext.getPath().pushFieldResolve(this, argument)) {
            return resolveMapOfType(resolutionContext, argument, resolveArgument(context, genericType), qualifier);
        }
    }

    @Internal
    @UsedByGeneratedCode
    protected final boolean containsPropertiesValue(BeanResolutionContext resolutionContext, BeanContext context, String value) {
        PropertyResolver propertyResolver = resolutionContext.getPropertyResolver();
        if (propertyResolver == null) {
            return false;
        }
        value = resolveKey(resolutionContext, propertyResolver, value, true);

        return propertyResolver.containsProperties(value);
    }

    @Internal
    @UsedByGeneratedCode
    protected final boolean containsPropertyValue(BeanResolutionContext resolutionContext, BeanContext context, String value) {
        PropertyResolver propertyResolver = resolutionContext.getPropertyResolver();
        if (propertyResolver == null) {
            return false;
        }
        value = resolveKey(resolutionContext, propertyResolver, value, false);

        return propertyResolver.containsProperty(value);
    }

    private boolean resolveContainsValue(BeanResolutionContext resolutionContext, AnnotationMetadata parentAnnotationMetadata, Argument<?> argument, boolean isValuePrefix) {
        PropertyResolver propertyResolver = resolutionContext.getPropertyResolver();
        if (propertyResolver == null) {
            return false;
        }
        String valueAnnStr = argument.getAnnotationMetadata().stringValue(Value.class).orElse(null);
        String valString = resolvePropertyValueName(resolutionContext, parentAnnotationMetadata, argument, valueAnnStr);
        boolean result = isValuePrefix ? propertyResolver.containsProperties(valString) : propertyResolver.containsProperty(valString);
        if (!result && precalculatedInfo.isConfigurationProperties) {
            String cliOption = resolveCliOption(argument.getName());
            if (cliOption != null) {
                result = propertyResolver.containsProperty(cliOption);
            }
        }
        return result;
    }

    @Nullable
    private Object resolveValue(BeanResolutionContext resolutionContext, BeanContext context, AnnotationMetadata parentAnnotationMetadata, Argument<?> argument, @Nullable Qualifier qualifier) {
        AnnotationMetadata argumentAnnotationMetadata = argument.getAnnotationMetadata();
        if (argumentAnnotationMetadata.hasEvaluatedExpressions()) {
            boolean isOptional = argument.isOptional();
            if (isOptional) {
                Argument<?> t = argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
                Object v = argumentAnnotationMetadata.getValue(Value.class, t).orElse(null);
                return Optional.ofNullable(v);
            } else {
                return argumentAnnotationMetadata.getValue(Value.class, argument).orElse(null);
            }
        }

        String valueAnnVal = argumentAnnotationMetadata.stringValue(Value.class).orElse(null);
        Argument<?> argumentType;
        boolean isCollection = false;
        final boolean wrapperType = argument.isWrapperType();
        final Class<?> argumentJavaType = argument.getType();
        if (Collection.class.isAssignableFrom(argumentJavaType)) {
            argumentType = argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
            isCollection = true;
        } else if (wrapperType) {
            argumentType = argument.getWrappedType();
        } else {
            argumentType = argument;
        }
        if (isInnerConfiguration(argumentType)) {
            qualifier = qualifier == null ? resolveQualifier(resolutionContext, argumentType, argument) : qualifier;
            if (isCollection) {
                Collection<?> beans = resolutionContext.getBeansOfType(argumentType, qualifier);
                return coerceCollectionToCorrectType((Class) argumentJavaType, beans, resolutionContext, argument);
            } else {
                return resolutionContext.getBean(argumentType, qualifier);
            }
        } else {
            String valString = resolvePropertyValueName(resolutionContext, parentAnnotationMetadata, argument, valueAnnVal);
            ArgumentConversionContext conversionContext = wrapperType ? ConversionContext.of(argumentType) : ConversionContext.of(argument);
            Optional value = resolveValue((ApplicationContext) context, conversionContext, valueAnnVal != null, valString);
            resolutionContext.valueResolved(
                argument,
                qualifier,
                valString,
                value.orElse(null)
            );
            if (argument.isOptional()) {
                if (value.isEmpty()) {
                    return value;
                } else {
                    Object convertedOptional = value.get();
                    if (convertedOptional instanceof Optional) {
                        return convertedOptional;
                    } else {
                        return value;
                    }
                }
            } else {
                if (wrapperType) {
                    final Object v = value.orElse(null);
                    if (OptionalInt.class == argumentJavaType) {
                        return v instanceof Integer i ? OptionalInt.of(i) : OptionalInt.empty();
                    } else if (OptionalLong.class == argumentJavaType) {
                        return v instanceof Long l ? OptionalLong.of(l) : OptionalLong.empty();
                    } else if (OptionalDouble.class == argumentJavaType) {
                        return v instanceof Double d ? OptionalDouble.of(d) : OptionalDouble.empty();
                    }
                }
                if (value.isPresent()) {
                    return value.get();
                } else {
                    Optional<?> defaultValue = argumentAnnotationMetadata.getValue(Bindable.class, "defaultValue", argument);
                    if (defaultValue.isPresent()) {
                        return defaultValue.get();
                    }
                    if (argument.isDeclaredNullable()) {
                        return null;
                    }
                    throw DependencyInjectionException.missingProperty(resolutionContext, conversionContext, valString);
                }
            }
        }
    }

    private <K> @Nullable K resolveBean(
        BeanResolutionContext resolutionContext,
        Argument<K> argument,
        @Nullable Qualifier<K> qualifier,
        boolean isOptional) {
        qualifier = qualifier == null ? resolveQualifier(resolutionContext, argument, argument) : qualifier;
        Class<K> t = argument.getType();
        if (Qualifier.class.isAssignableFrom(t)) {
            return (K) qualifier;
        }
        try {
            boolean isNotInnerConfiguration = !precalculatedInfo.isConfigurationProperties || !isInnerConfiguration(argument);
            ConfigurationPath previousPath = isNotInnerConfiguration ? resolutionContext.setConfigurationPath(null) : null;
            try {
                if (argument.isDeclaredNullable() || isOptional) {
                    K k = resolutionContext.findBean(argument, qualifier).orElse(null);
                    return k;
                }
                K bean = resolutionContext.getBean(argument, qualifier);
                return bean;
            } finally {
                if (previousPath != null) {
                    resolutionContext.setConfigurationPath(previousPath);
                }
            }
        } catch (DisabledBeanException e) {
            throw disabledDependency(resolutionContext, argument, e);
        } catch (NoSuchBeanException e) {
            throw new DependencyInjectionException(resolutionContext, e);
        }
    }

    private RuntimeException disabledDependency(BeanResolutionContext resolutionContext, Argument<?> argument, DisabledBeanException e) {
        if (ConditionLog.LOG.isDebugEnabled()) {
            ConditionLog.LOG.debug("Bean of type [{}] disabled for reason: {}", argument.getTypeName(), e.getMessage());
        }
        if (isIterable() && getAnnotationMetadata().hasDeclaredAnnotation(EachBean.class)) {
            return new DisabledBeanException("Bean [" + getBeanType().getSimpleName() + "] disabled by parent: " + e.getMessage());
        }
        return new DependencyInjectionException(resolutionContext, e);
    }

    private <K> @Nullable K resolveBeanFromProvider(
        BeanResolutionContext resolutionContext,
        Argument<K> argument,
        Class<? extends BeanInjectionProvider> providerType,
        @Nullable Qualifier<K> qualifier,
        boolean isOptional) {
        qualifier = qualifier == null ? resolveQualifier(resolutionContext, argument, argument) : qualifier;
        try {
            boolean isNotInnerConfiguration = !precalculatedInfo.isConfigurationProperties || !isInnerConfiguration(argument);
            ConfigurationPath previousPath = isNotInnerConfiguration ? resolutionContext.setConfigurationPath(null) : null;
            try {
                BeanInjectionProvider provider = resolutionContext.getBean(Argument.of(providerType), null);
                boolean nullable = argument.isDeclaredNullable() || isOptional;
                K value = provider.get(resolutionContext, argument, qualifier, nullable);
                if (value == null && !nullable) {
                    throw new DependencyInjectionException(resolutionContext,
                        "The injection provider " + providerType.getName() + " returned null for required " + argument);
                }
                if (value != null && !argument.getWrapperType().isInstance(value)) {
                    throw new DependencyInjectionException(resolutionContext,
                        "The injection provider " + providerType.getName() + " returned " + value.getClass().getName()
                            + " for " + argument);
                }
                return value;
            } finally {
                if (previousPath != null) {
                    resolutionContext.setConfigurationPath(previousPath);
                }
            }
        } catch (DisabledBeanException e) {
            throw disabledDependency(resolutionContext, argument, e);
        } catch (NoSuchBeanException e) {
            throw new DependencyInjectionException(resolutionContext, e);
        }
    }

    private <K> Optional<K> resolveValue(
            ApplicationContext context,
            ArgumentConversionContext<K> argument,
            boolean hasValueAnnotation,
            String valString) {

        if (hasValueAnnotation) {
            return context.resolvePlaceholders(valString).flatMap(v -> context.getConversionService().convert(v, argument));
        } else {
            Optional<K> value = context.getProperty(valString, argument);
            if (value.isEmpty() && precalculatedInfo.isConfigurationProperties) {
                String cliOption = resolveCliOption(argument.getArgument().getName());
                if (cliOption != null) {
                    return context.getProperty(cliOption, argument);
                }
            }
            return value;
        }
    }

    private String resolvePropertyValueName(BeanResolutionContext resolutionContext, AnnotationMetadata parentAnnotationMetadata, Argument<?> argument, @Nullable String valueAnnStr) {
        if (valueAnnStr != null) {
            return valueAnnStr;
        }
        String valString = getProperty(resolutionContext, parentAnnotationMetadata, argument.getAnnotationMetadata());
        return resolveKey(resolutionContext, resolutionContext.getPropertyResolver(), valString, argument);
    }

    private String getProperty(BeanResolutionContext resolutionContext, AnnotationMetadata parentAnnotationMetadata, AnnotationMetadata annotationMetadata) {
        Optional<String> property = parentAnnotationMetadata.stringValue(Property.class, "name");
        if (property.isPresent()) {
            return property.get();
        }
        if (parentAnnotationMetadata != annotationMetadata) {
            property = annotationMetadata.stringValue(Property.class, "name");
            if (property.isPresent()) {
                return property.get();
            }
        }
        throw new DependencyInjectionException(resolutionContext, "Value resolution attempted but @Value annotation is missing");
    }

    @Nullable
    private Object resolvePropertyValue(BeanResolutionContext resolutionContext, Argument<?> argument, String property, @Nullable String cliProperty) {
        PropertyResolver propertyResolver = resolutionContext.getPropertyResolver();
        if (propertyResolver != null && isConfigurationReader()) {
            // The context substitutes the wildcards itself, so it gets the property with them. Only the last segment of
            // the key can be spelled in another way, and that one is never a wildcard.
            String key = resolveKey(resolutionContext, propertyResolver, property, argument);
            property = property.substring(0, property.lastIndexOf('.') + 1) + key.substring(key.lastIndexOf('.') + 1);
            if (cliProperty != null) {
                cliProperty = ConfigurationKeys.resolve(propertyResolver, cliProperty, false);
            }
        }
        return resolutionContext.resolvePropertyValue(argument, property, cliProperty, false);
    }

    private boolean isConfigurationReader() {
        // isConfigurationProperties is also true for @EachBean
        return precalculatedInfo.isConfigurationProperties && getAnnotationMetadata().hasStereotype(ConfigurationReader.class);
    }

    private String resolveKey(BeanResolutionContext resolutionContext, @Nullable PropertyResolver propertyResolver, String property, boolean multiValue) {
        String key = substituteWildCards(resolutionContext, property);
        if (propertyResolver != null && isConfigurationReader()) {
            return ConfigurationKeys.resolve(propertyResolver, key, multiValue);
        }
        return key;
    }

    private String resolveKey(BeanResolutionContext resolutionContext, @Nullable PropertyResolver propertyResolver, String property, Argument<?> argument) {
        String key = substituteWildCards(resolutionContext, property);
        if (propertyResolver != null && isConfigurationReader()) {
            return ConfigurationKeys.resolve(propertyResolver, resolutionContext.getContext().getConversionService(), key, argument);
        }
        return key;
    }

    private String substituteWildCards(BeanResolutionContext resolutionContext, String valString) {
        ConfigurationPath configurationPath = resolutionContext.getConfigurationPath();
        if (configurationPath.isNotEmpty()) {
            return configurationPath.resolveValue(valString);
        }
        return valString;
    }

    @Nullable
    String resolveCliOption(String name) {
        Object cached = cliPrefix;
        if (cached == NO_CLI_PREFIX) {
            return null;
        }
        if (cached instanceof String prefix) {
            return prefix + name;
        }
        AnnotationMetadata metadata = getAnnotationMetadata();
        if (!metadata.isPresent(ConfigurationProperties.class, "cliPrefix")) {
            cliPrefix = NO_CLI_PREFIX;
            return null;
        }
        String resolved = metadata.stringValue(ConfigurationProperties.class, "cliPrefix").orElse(null);
        // a placeholder or an evaluated expression can resolve to another prefix on the next lookup
        if (!metadata.hasPropertyExpressions() && !metadata.hasEvaluatedExpressions()) {
            cliPrefix = resolved != null ? resolved : NO_CLI_PREFIX;
        }
        return resolved != null ? resolved + name : null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private <K> Object resolveBeansOfType(BeanResolutionContext resolutionContext, BeanContext context, Argument<?> returnType, @Nullable Argument<K> beanType, @Nullable Qualifier<K> qualifier) {
        if (beanType == null) {
            throw noGenericsError(resolutionContext, returnType);
        }
        qualifier = qualifier == null ? resolveQualifier(resolutionContext, beanType, returnType) : qualifier;
        if (returnType.isArray()
                && context instanceof DefaultBeanContext defaultBeanContext
                && defaultBeanContext.getBeanResolutionCustomizer().shouldResolveArrayAsBean(returnType)) {
            Optional<K[]> arrayBean = resolutionContext.findBean((Argument) returnType, (Qualifier) qualifier);
            if (arrayBean.isPresent()) {
                return coerceCollectionToCorrectType(returnType.getType(), Arrays.asList(arrayBean.get()), resolutionContext, returnType);
            }
        }
        Collection<K> beansOfType = resolutionContext.getBeansOfType(resolveArgument(context, beanType), qualifier);
        return coerceCollectionToCorrectType(returnType.getType(), beansOfType, resolutionContext, returnType);
    }

    private static <K, R> DependencyInjectionException noGenericsError(BeanResolutionContext resolutionContext, Argument<R> returnType) {
        return new DependencyInjectionException(resolutionContext, "Type " + returnType.getType() + " has no generic argument");
    }

    private <R> boolean isInnerConfiguration(@Nullable Argument<R> argument) {
        if (argument == null || !precalculatedInfo.isConfigurationProperties) {
            return false;
        }
        if (argument.isContainerType() || argument.isOptional() || argument.isProvider()) {
            return isInnerConfiguration(argument.getFirstTypeVariable().orElse(null));
        } else if (precalculatedInfo.isIterable && isEachBeanParent(argument)) {
            return true;
        }
        return isInnerConfiguration(argument.getType());
    }

    private <R> boolean isEachBeanParent(Argument<R> argument) {
        // treat each bean declaration like an inner configuration
        Class<?> t = getAnnotationMetadata().classValue(EachBean.class).orElse(null);
        return t != null && t.equals(argument.getType());
    }

    private <K> Stream<K> resolveStreamOfType(BeanResolutionContext resolutionContext, Argument<K> returnType, @Nullable Argument<K> beanType, @Nullable Qualifier<K> qualifier) {
        if (beanType == null) {
            throw noGenericsError(resolutionContext, returnType);
        }
        qualifier = qualifier == null ? resolveQualifier(resolutionContext, beanType, returnType) : qualifier;
        return resolutionContext.streamOfType(beanType, qualifier);
    }

    /**
     * Resolves a map of the beans of a type, collected by the name each is registered under.
     *
     * <p>A key type a {@code String} can be assigned to is the bean name itself. Any other key type is
     * converted from the name by {@link #keyByType}, and because the processor routes an injection point
     * here on the shape of its type alone, a map supplied directly takes precedence over collecting the
     * beans at all.</p>
     *
     * @param resolutionContext The resolution context
     * @param returnType        The injection point type
     * @param beanType          The type of the beans to collect
     * @param qualifier         The qualifier of the injection point, or {@code null} to resolve one
     * @param <V>               The bean type
     * @return The resolved map
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private <V> Object resolveMapOfType(
        BeanResolutionContext resolutionContext,
        Argument<?> returnType,
        @Nullable Argument<V> beanType,
        @Nullable Qualifier<V> qualifier) {
        if (beanType == null) {
            throw noGenericsError(resolutionContext, returnType);
        }
        Argument<?> keyType = keyToConvertBeanNameTo(returnType);
        if (keyType != null) {
            // Whether a bean of the map type exists is not something the processor can answer, so a map
            // supplied directly - by a @Factory, for instance - keeps the precedence it has when the key
            // type is not one beans can be collected under at all. That bean belongs to the injection
            // point and is qualified by it: the qualifier resolved below selects the beans collected into
            // the map, which for an inner configuration is a name prefix, and the two are not the same.
            Optional<?> suppliedMap = resolutionContext.findBean((Argument) returnType, (Qualifier) qualifier);
            if (suppliedMap.isPresent()) {
                return suppliedMap.get();
            }
        }
        qualifier = qualifier == null ? resolveQualifier(resolutionContext, beanType, returnType) : qualifier;
        Map<String, V> beansByName = resolutionContext.mapOfType(beanType, qualifier);
        Map<?, V> map = beansByName;
        if (keyType != null) {
            map = keyByType(resolutionContext, beansByName, keyType);
        }
        if (returnType.isInstance(map)) {
            return map;
        }
        return resolutionContext.getContext().getConversionService().convertRequired(map, returnType);
    }

    /**
     * The type the name a bean is collected under has to be converted to, or {@code null} when the name is
     * the key.
     *
     * <p>A key type a {@code String} can be assigned to - {@code String}, {@code CharSequence},
     * {@code Object} - is the name itself. Anything else is only reached because the processor decided the
     * map can be collected by bean name at all, which for a key that is not a {@code CharSequence} it only
     * does for an enum naming the beans of an iterable type: see
     * {@code BeanInjectionUtils#isKeyedByBeanName}.</p>
     *
     * @param returnType The injection point type
     * @return The key type to convert bean names to, or {@code null} when the names are the keys
     */
    @Nullable
    private static Argument<?> keyToConvertBeanNameTo(Argument<?> returnType) {
        Argument<?> keyType = returnType.getTypeVariable("K").orElse(null);
        if (keyType == null || keyType.getType().isAssignableFrom(String.class)) {
            return null;
        }
        return keyType;
    }

    /**
     * Keys the collected beans by the declared key type, converting the name each was collected under.
     *
     * <p>Only the names are converted. The beans are the values as they are, rather than passed through the
     * general {@code Map} to {@code Map} conversion, which drops an entry whose key does not convert and
     * rebuilds a value that is itself a {@code Map} or a {@code Collection}. A name that does not convert,
     * or that collides with one already converted, fails the injection rather than leaving a bean out of
     * the map.</p>
     *
     * @param resolutionContext The resolution context
     * @param beansByName       The beans, by the name each was collected under
     * @param keyType           The declared key type
     * @param <V>               The bean type
     * @return The beans, by the key converted from the name
     */
    @SuppressWarnings("unchecked")
    private static <V> Map<Object, V> keyByType(BeanResolutionContext resolutionContext,
                                                Map<String, V> beansByName,
                                                Argument<?> keyType) {
        ConversionService conversionService = resolutionContext.getContext().getConversionService();
        Map<Object, V> beansByKey = CollectionUtils.newLinkedHashMap(beansByName.size());
        for (Map.Entry<String, V> entry : beansByName.entrySet()) {
            String name = entry.getKey();
            Object key = conversionService.convert(name, (Argument<Object>) keyType)
                .orElseThrow(() -> new DependencyInjectionException(resolutionContext,
                    "Cannot convert the name of bean [" + name + "] to the key type ["
                        + keyType.getType().getName() + "] of the injected map"));
            if (beansByKey.put(key, entry.getValue()) != null) {
                throw new DependencyInjectionException(resolutionContext,
                    "More than one bean is named for the key [" + key + "] of the injected map");
            }
        }
        return beansByKey;
    }

    private <K> Object resolveOptionalBean(BeanResolutionContext resolutionContext, Argument<K> returnType, @Nullable Argument<K> beanType, @Nullable Qualifier<K> qualifier) {
        if (beanType == null) {
            throw noGenericsError(resolutionContext, returnType);
        }
        qualifier = qualifier == null ? resolveQualifier(resolutionContext, beanType, returnType) : qualifier;
        Optional<K> bean = resolutionContext.findBean(beanType, qualifier);
        if (returnType.getType() == Optional.class) {
            return bean;
        }
        return resolutionContext.getContext().getConversionService().convert(bean, returnType)
            .orElseThrow(() -> new DependencyInjectionException(resolutionContext,
                "Cannot convert an optional bean of type [" + beanType.getType().getName() + "] to the injection point type [" + returnType.getType().getName() + "]. " +
                    "No conversion is registered from java.util.Optional to that type."));
    }

    @Nullable
    private <I, K extends Collection<BeanRegistration<I>>> K resolveBeanRegistrations(BeanResolutionContext resolutionContext,
                                                                                      Argument<K> returnType,
                                                                                      @Nullable Argument<I> beanType,
                                                                                      @Nullable Qualifier<I> qualifier) {
        return (K) resolveBeanRegistrationsAsObject(resolutionContext, returnType, beanType, qualifier);
    }

    @Nullable
    private <I> Object resolveBeanRegistrationsAsObject(BeanResolutionContext resolutionContext,
                                                        Argument<?> returnType,
                                                        @Nullable Argument<I> beanType,
                                                        @Nullable Qualifier<I> qualifier) {
        try {
            if (beanType == null) {
                throw new DependencyInjectionException(resolutionContext, "Cannot resolve bean registrations. Argument [" + returnType + "] missing generic type information.");
            }
            qualifier = qualifier == null ? resolveQualifier(resolutionContext, beanType, returnType) : qualifier;
            Collection<BeanRegistration<I>> beanRegistrations = injectsOwnInterceptors(qualifier)
                ? resolutionContext.getInterceptorRegistrations(beanType, qualifier)
                : resolutionContext.getBeanRegistrations(beanType, qualifier);
            return coerceCollectionToCorrectType(returnType.getType(), beanRegistrations, resolutionContext, returnType);
        } catch (NoSuchBeanException e) {
            if (returnType.isNullable()) {
                return null;
            }
            throw new DependencyInjectionException(resolutionContext, e);
        }
    }

    /**
     * Whether an injection point qualified by an interceptor binding injects the interceptors of this bean itself.
     * The subclass or introduction proxy the processor generates is the intercepted bean, and is injected with the
     * interceptors bound to it in its constructor: they are created for it, as the interceptors of its lifecycle
     * are, so an unscoped one is told the bean, see {@link InterceptionTarget}, and is found again by the other
     * interception points of the bean. A proxy with a separate target is injected with interceptors of its own,
     * shared by every target it fronts, which are resolved as any other dependency.
     *
     * @param qualifier The qualifier of the injection point
     * @return True if the interceptors are the bean's own
     */
    private boolean injectsOwnInterceptors(@Nullable Qualifier<?> qualifier) {
        return qualifier instanceof InterceptorBindingQualifier && !InterceptedBeanProxy.class.isAssignableFrom(getBeanType());
    }

    private <K> Argument<K> resolveArgument(BeanContext context, int argIndex, Argument<?> [] arguments) {
        return resolveArgument(context, (Argument<K>) arguments[argIndex]);
    }

    private <K> Argument<K> resolveArgument(BeanContext context, Argument<K> argument) {
        return ExpressionsAwareArgument.wrapIfNecessary(argument, context, this);
    }

    @Nullable
    private <B> BeanRegistration<B> resolveBeanRegistration(BeanResolutionContext resolutionContext, BeanContext context,
                                                            Argument<B> returnType,
                                                            @Nullable Argument<B> beanType,
                                                            @Nullable Qualifier<B> qualifier) {
        try {
            if (beanType == null) {
                throw new DependencyInjectionException(resolutionContext, "Cannot resolve bean registration. Argument [" + returnType + "] missing generic type information.");
            }
            qualifier = qualifier == null ? resolveQualifier(resolutionContext, beanType, returnType) : qualifier;
            return context.getBeanRegistration(beanType, qualifier);
        } catch (NoSuchBeanException e) {
            if (returnType.isNullable()) {
                return null;
            }
            throw new DependencyInjectionException(resolutionContext, returnType, e);
        }
    }

    @Nullable
    private <B, R> Qualifier<B> resolveQualifier(BeanResolutionContext resolutionContext, Argument<B> beanType, Argument<R> resultType) {
        if (isInnerConfiguration(beanType)) {
            ConfigurationPath configurationPath = resolutionContext.getConfigurationPath();
            Qualifier<B> q = configurationPath.beanQualifier();
            if (q instanceof Named named && resultType.isContainerType()) {
                return Qualifiers.byNamePrefix(named.getName());
            }
            if (q == null && isEachBeanParent(beanType)) {
                return (Qualifier<B>) resolutionContext.getCurrentQualifier();
            }
            return q;
        }
        if (Qualifier.class == resultType.getType()) {
            final Qualifier<B> currentQualifier = (Qualifier<B>) resolutionContext.getCurrentQualifier();
            if (currentQualifier != null &&
                currentQualifier.getClass() != InterceptorBindingQualifier.class &&
                currentQualifier.getClass() != TypeAnnotationQualifier.class) {
                return currentQualifier;
            }
            return resolutionContext.getConfigurationPath().beanQualifier();
        } else if (precalculatedInfo.isIterable && resultType.isAnnotationPresent(Parameter.class)) {
            return (Qualifier<B>) resolutionContext.getCurrentQualifier();
        }
        return null;
    }


    @SuppressWarnings("unchecked")
    private <I> Object coerceCollectionToCorrectType(Class<?> collectionType, Collection<I> beansOfType, BeanResolutionContext resolutionContext, Argument<?> argument) {
        if (argument.isArray() || collectionType.isInstance(beansOfType)) {
            // Arrays are converted by compile-time code
            return beansOfType;
        } else {
            Optional<?> converted = CollectionUtils.convertCollection((Class) collectionType, beansOfType);
            if (converted.isEmpty()) {
                converted = resolutionContext.getContext().getConversionService().convert(beansOfType, collectionType);
            }
            return converted.orElseThrow(() -> new DependencyInjectionException(resolutionContext, "Cannot create a collection of type: " + collectionType.getName()));
        }
    }

    @Nullable
    private Object getExpressionValueForArgument(Argument<?> argument) {
        Argument<?> t = argument.isOptional() ? argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT) : argument;
        Optional<?> expressionValue =
            argument.getAnnotationMetadata()
                .getValue(Value.class, t);
        Object value = expressionValue.orElse(null);
        return argument.isOptional() ? Optional.ofNullable(value) : value;
    }

    @Internal
    @UsedByGeneratedCode
    public record PrecalculatedInfo(
        Optional<String> scope,
        boolean isAbstract,
        boolean isIterable,
        boolean isSingleton,
        boolean isPrimary,
        boolean isConfigurationProperties,
        boolean isContainerType,
        boolean requiresMethodProcessing,
        boolean hasEvaluatedExpressions,
        @Nullable Argument<?> declaredBeanType
    ) {
        /**
         * Shared info for a plain {@code @Singleton} bean.
         *
         * @since 5.3.0
         */
        @UsedByGeneratedCode
        public static final PrecalculatedInfo SINGLETON = new PrecalculatedInfo(
            Optional.of(AnnotationUtil.SINGLETON), false, false, true, false, false, false, false, false, null);

        /**
         * Shared info for a plain {@code @Prototype} bean.
         *
         * @since 5.3.0
         */
        @UsedByGeneratedCode
        public static final PrecalculatedInfo PROTOTYPE = new PrecalculatedInfo(
            Optional.of(Prototype.class.getName()), false, false, false, false, false, false, false, false, null);

        /**
         * Shared info for an unscoped bean.
         *
         * @since 5.3.0
         */
        @UsedByGeneratedCode
        public static final PrecalculatedInfo UNSCOPED = new PrecalculatedInfo(
            Optional.empty(), false, false, false, false, false, false, false, false, null);

        /**
         * Shared info for a plain {@code @Context} bean.
         *
         * @since 5.3.0
         */
        @UsedByGeneratedCode
        public static final PrecalculatedInfo CONTEXT = new PrecalculatedInfo(
            Optional.of(Context.class.getName()), false, false, true, false, false, false, false, false, null);

        /**
         * Shared info for a {@code @Primary @Singleton} bean.
         *
         * @since 5.3.0
         */
        @UsedByGeneratedCode
        public static final PrecalculatedInfo PRIMARY_SINGLETON = new PrecalculatedInfo(
            Optional.of(AnnotationUtil.SINGLETON), false, false, true, true, false, false, false, false, null);

        /**
         * Shared info for a {@code @Singleton} bean requiring executable method processing at startup.
         *
         * @since 5.3.0
         */
        @UsedByGeneratedCode
        public static final PrecalculatedInfo SINGLETON_PROCESS_METHODS = new PrecalculatedInfo(
            Optional.of(AnnotationUtil.SINGLETON), false, false, true, false, false, false, true, false, null);
        public PrecalculatedInfo(Optional<String> scope, boolean isAbstract, boolean isIterable, boolean isSingleton, boolean isPrimary, boolean isConfigurationProperties, boolean isContainerType, boolean requiresMethodProcessing) {
            this(scope, isAbstract, isIterable, isSingleton, isPrimary, isConfigurationProperties, isContainerType, requiresMethodProcessing, false);
        }

        /**
         * The info of a definition compiled before the declaration of its bean type was recorded.
         *
         * @param scope                     The scope
         * @param isAbstract                Whether the bean is abstract
         * @param isIterable                Whether the bean is iterable
         * @param isSingleton               Whether the bean is a singleton
         * @param isPrimary                 Whether the bean is primary
         * @param isConfigurationProperties Whether the bean is configuration properties
         * @param isContainerType           Whether the bean type is a container
         * @param requiresMethodProcessing  Whether the bean requires method processing
         * @param hasEvaluatedExpressions   Whether the bean has evaluated expressions
         */
        public PrecalculatedInfo(Optional<String> scope, boolean isAbstract, boolean isIterable, boolean isSingleton, boolean isPrimary, boolean isConfigurationProperties, boolean isContainerType, boolean requiresMethodProcessing, boolean hasEvaluatedExpressions) {
            this(scope, isAbstract, isIterable, isSingleton, isPrimary, isConfigurationProperties, isContainerType, requiresMethodProcessing, hasEvaluatedExpressions, null);
        }
    }

    /**
     * Internal environment aware annotation metadata delegate.
     */
    private final class BeanAnnotationMetadata extends AbstractEnvironmentAnnotationMetadata {
        BeanAnnotationMetadata(AnnotationMetadata targetMetadata) {
            super(targetMetadata);
        }

        @Nullable
        @Override
        protected Environment getEnvironment() {
            return environment;
        }
    }

    /**
     * The data class containing all method reference information.
     */
    @Internal
    @SuppressWarnings("VisibilityModifier")
    public static final class MethodReference extends MethodOrFieldReference {
        public final String methodName;
        public final Argument[] arguments;
        public final AnnotationMetadata annotationMetadata;
        public final boolean isPreDestroyMethod;
        public final boolean isPostConstructMethod;

        public MethodReference(Class declaringType,
                               String methodName,
                               Argument[] arguments,
                               @Nullable AnnotationMetadata annotationMetadata) {
            this(declaringType, methodName, arguments, annotationMetadata, false, false);
        }

        public MethodReference(Class declaringType,
                               String methodName,
                               Argument @Nullable [] arguments,
                               @Nullable AnnotationMetadata annotationMetadata,
                               boolean isPostConstructMethod,
                               boolean isPreDestroyMethod) {
            super(declaringType);
            this.methodName = methodName;
            this.isPostConstructMethod = isPostConstructMethod;
            this.isPreDestroyMethod = isPreDestroyMethod;
            if (arguments != null) {
                for (int i = 0; i < arguments.length; i++) {
                    Argument<?> argument = arguments[i];
                    if (argument.getAnnotationMetadata().hasEvaluatedExpressions()) {
                        arguments[i] = ExpressionsAwareArgument.wrapIfNecessary(argument);
                    }
                }
            }
            this.arguments = arguments == null ? Argument.ZERO_ARGUMENTS : arguments;

            this.annotationMetadata =
                annotationMetadata == null
                    ? AnnotationMetadata.EMPTY_METADATA
                    : EvaluatedAnnotationMetadata.wrapIfNecessary(annotationMetadata);
        }
    }

    /**
     * The data class containing all filed reference information.
     */
    @Internal
    @SuppressWarnings("VisibilityModifier")
    public static final class FieldReference extends MethodOrFieldReference {
        public final Argument argument;

        public FieldReference(Class declaringType, Argument argument) {
            super(declaringType);
            this.argument = ExpressionsAwareArgument.wrapIfNecessary(argument);
        }

    }

    /**
     * The shared data class between method and field reference.
     */
    @Internal
    public abstract static class MethodOrFieldReference {
        final Class declaringType;

        public MethodOrFieldReference(Class<?> declaringType) {
            this.declaringType = declaringType;
        }

    }

    /**
     * The data class containing annotation injection information.
     */
    @Internal
    @SuppressWarnings("VisibilityModifier")
    public static final class AnnotationReference {
        public final Argument argument;

        public AnnotationReference(Argument argument) {
            this.argument = ExpressionsAwareArgument.wrapIfNecessary(argument);
        }
    }

    // ------------------------------------------------------------------------------------------
    // Concrete overrides of the AnnotationMetadataDelegate defaults.
    //
    // WHY: BeanDefinition's interface closure carries 344 default methods, 301 of which nothing in
    // the class hierarchy implements. 243 of those come from one diamond - AnnotationMetadataDelegate
    // extends AnnotationMetadata and redeclares most of it as delegating defaults - and the JVM runs
    // DefaultMethods::generate_default_methods over that overlap every time it defines a class in the
    // hierarchy. An application defines one per bean, so it pays for the same resolution hundreds of
    // times. Implementing the methods here puts them in this class's vtable and the generated
    // definitions inherit them, taking the still-inherited count from 301 to 39.
    //
    // Measured on 500 identically shaped classes: 174ms of CPU to define them carrying the closure,
    // 95ms with the closure implemented by their base class. End to end that is -4% wall and -12%
    // CPU on a 528 bean application.
    //
    // SAFE BECAUSE: each body is exactly what the interface default did - delegate to
    // getAnnotationMetadata(). Of the 33 signatures where another interface in the closure also
    // declares a default, 32 come from AnnotationMetadataProvider and AnnotationSource, both
    // supertypes of AnnotationMetadataDelegate, so its body was already the one being inherited. The
    // one independent case, EnvironmentConfigurable#hasPropertyExpressions, was already implemented
    // concretely above and is not overridden here.
    //
    // Each body is the delegate's own: a virtual getAnnotationMetadata() call on this. That matters
    // because the field can hold an EvaluatedAnnotationMetadata wrapper, and going through the
    // wrapper is what the inherited default did - unwrapping here would silently drop expression
    // evaluation.
    //
    // Machine generated, carrying the nullability the interfaces declare so no suppression is
    // needed. Generating them into the class at build time, or removing the overlap at the source by
    // reconsidering whether BeanDefinition needs to be an AnnotationMetadataDelegate at all, would
    // both be better than keeping them checked in by hand.
    // ------------------------------------------------------------------------------------------
    @Override
    public java.util.Optional<java.lang.Boolean> booleanValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().booleanValue(p0);
    }

    @Override
    public java.util.Optional<java.lang.Boolean> booleanValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().booleanValue(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.Boolean> booleanValue(java.lang.String p0) {
        return getAnnotationMetadata().booleanValue(p0);
    }

    @Override
    public java.util.Optional<java.lang.Boolean> booleanValue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().booleanValue(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.Class> classValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().classValue(p0);
    }

    @Override
    public java.util.Optional<java.lang.Class> classValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().classValue(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.Class> classValue(java.lang.String p0) {
        return getAnnotationMetadata().classValue(p0);
    }

    @Override
    public java.util.Optional<java.lang.Class> classValue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().classValue(p0, p1);
    }

    @Override
    public <V> java.lang.Class<V>[] classValues(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().classValues(p0);
    }

    @Override
    public <V> java.lang.Class<V>[] classValues(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().classValues(p0, p1);
    }

    @Override
    public <V> java.lang.Class<V>[] classValues(java.lang.String p0) {
        return getAnnotationMetadata().classValues(p0);
    }

    @Override
    public <V> java.lang.Class<V>[] classValues(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().classValues(p0, p1);
    }

    @Override
    public io.micronaut.core.annotation.AnnotationMetadata copyAnnotationMetadata() {
        return getAnnotationMetadata().copyAnnotationMetadata();
    }

    @Override
    public java.util.OptionalDouble doubleValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().doubleValue(p0);
    }

    @Override
    public java.util.OptionalDouble doubleValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().doubleValue(p0, p1);
    }

    @Override
    public java.util.OptionalDouble doubleValue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().doubleValue(p0, p1);
    }

    @Override
    public <E extends java.lang.Enum<E>> java.util.Optional<E> enumValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.Class<E> p1) {
        return getAnnotationMetadata().enumValue(p0, p1);
    }

    @Override
    public <E extends java.lang.Enum<E>> java.util.Optional<E> enumValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1, java.lang.Class<E> p2) {
        return getAnnotationMetadata().enumValue(p0, p1, p2);
    }

    @Override
    public <E extends java.lang.Enum<E>> java.util.Optional<E> enumValue(java.lang.String p0, java.lang.Class<E> p1) {
        return getAnnotationMetadata().enumValue(p0, p1);
    }

    @Override
    public <E extends java.lang.Enum<E>> java.util.Optional<E> enumValue(java.lang.String p0, java.lang.String p1, java.lang.Class<E> p2) {
        return getAnnotationMetadata().enumValue(p0, p1, p2);
    }

    @Override
    public <E extends java.lang.Enum<E>> E[] enumValues(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.Class<E> p1) {
        return getAnnotationMetadata().enumValues(p0, p1);
    }

    @Override
    public <E extends java.lang.Enum<E>> E[] enumValues(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1, java.lang.Class<E> p2) {
        return getAnnotationMetadata().enumValues(p0, p1, p2);
    }

    @Override
    public <E extends java.lang.Enum<E>> E[] enumValues(java.lang.String p0, java.lang.Class<E> p1) {
        return getAnnotationMetadata().enumValues(p0, p1);
    }

    @Override
    public <E extends java.lang.Enum<E>> E[] enumValues(java.lang.String p0, java.lang.String p1, java.lang.Class<E> p2) {
        return getAnnotationMetadata().enumValues(p0, p1, p2);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.Optional<io.micronaut.core.annotation.AnnotationValue<A>> findAnnotation(java.lang.Class<A> p0) {
        return getAnnotationMetadata().findAnnotation(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.Optional<io.micronaut.core.annotation.AnnotationValue<A>> findAnnotation(java.lang.String p0) {
        return getAnnotationMetadata().findAnnotation(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.Optional<io.micronaut.core.annotation.AnnotationValue<A>> findDeclaredAnnotation(java.lang.Class<A> p0) {
        return getAnnotationMetadata().findDeclaredAnnotation(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.Optional<io.micronaut.core.annotation.AnnotationValue<A>> findDeclaredAnnotation(java.lang.String p0) {
        return getAnnotationMetadata().findDeclaredAnnotation(p0);
    }

    @Override
    public java.util.Optional<java.lang.String> findRepeatableAnnotation(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().findRepeatableAnnotation(p0);
    }

    @Override
    public java.util.Optional<java.lang.String> findRepeatableAnnotation(java.lang.String p0) {
        return getAnnotationMetadata().findRepeatableAnnotation(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> io.micronaut.core.annotation.@Nullable AnnotationValue<A> getAnnotation(java.lang.Class<A> p0) {
        return getAnnotationMetadata().getAnnotation(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> io.micronaut.core.annotation.@Nullable AnnotationValue<A> getAnnotation(java.lang.String p0) {
        return getAnnotationMetadata().getAnnotation(p0);
    }

    @Override
    public java.util.Optional<java.lang.String> getAnnotationNameByStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().getAnnotationNameByStereotype(p0);
    }

    @Override
    public java.util.Optional<java.lang.String> getAnnotationNameByStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().getAnnotationNameByStereotype(p0);
    }

    @Override
    public java.util.Set<java.lang.String> getAnnotationNames() {
        return getAnnotationMetadata().getAnnotationNames();
    }

    @Override
    public java.util.List<java.lang.String> getAnnotationNamesByStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().getAnnotationNamesByStereotype(p0);
    }

    @Override
    public java.util.List<java.lang.String> getAnnotationNamesByStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().getAnnotationNamesByStereotype(p0);
    }

    @Override
    public java.util.Optional<java.lang.Class<? extends java.lang.annotation.Annotation>> getAnnotationType(java.lang.String p0) {
        return getAnnotationMetadata().getAnnotationType(p0);
    }

    @Override
    public java.util.Optional<java.lang.Class<? extends java.lang.annotation.Annotation>> getAnnotationType(java.lang.String p0, java.lang.ClassLoader p1) {
        return getAnnotationMetadata().getAnnotationType(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.Class<? extends java.lang.annotation.Annotation>> getAnnotationTypeByStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().getAnnotationTypeByStereotype(p0);
    }

    @Override
    public java.util.Optional<java.lang.Class<? extends java.lang.annotation.Annotation>> getAnnotationTypeByStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().getAnnotationTypeByStereotype(p0);
    }

    @Override
    public java.util.List<java.lang.Class<? extends java.lang.annotation.Annotation>> getAnnotationTypesByStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().getAnnotationTypesByStereotype(p0);
    }

    @Override
    public java.util.List<java.lang.Class<? extends java.lang.annotation.Annotation>> getAnnotationTypesByStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.ClassLoader p1) {
        return getAnnotationMetadata().getAnnotationTypesByStereotype(p0, p1);
    }

    @Override
    public java.util.List<java.lang.Class<? extends java.lang.annotation.Annotation>> getAnnotationTypesByStereotype(java.lang.String p0) {
        return getAnnotationMetadata().getAnnotationTypesByStereotype(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.List<io.micronaut.core.annotation.AnnotationValue<A>> getAnnotationValuesByName(java.lang.String p0) {
        return getAnnotationMetadata().getAnnotationValuesByName(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.List<io.micronaut.core.annotation.AnnotationValue<A>> getAnnotationValuesByStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().getAnnotationValuesByStereotype(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.List<io.micronaut.core.annotation.AnnotationValue<A>> getAnnotationValuesByType(java.lang.Class<A> p0) {
        return getAnnotationMetadata().getAnnotationValuesByType(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> io.micronaut.core.annotation.@Nullable AnnotationValue<A> getDeclaredAnnotation(java.lang.Class<A> p0) {
        return getAnnotationMetadata().getDeclaredAnnotation(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> io.micronaut.core.annotation.@Nullable AnnotationValue<A> getDeclaredAnnotation(java.lang.String p0) {
        return getAnnotationMetadata().getDeclaredAnnotation(p0);
    }

    @Override
    public java.util.Optional<java.lang.String> getDeclaredAnnotationNameByStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().getDeclaredAnnotationNameByStereotype(p0);
    }

    @Override
    public java.util.Set<java.lang.String> getDeclaredAnnotationNames() {
        return getAnnotationMetadata().getDeclaredAnnotationNames();
    }

    @Override
    public java.util.List<java.lang.String> getDeclaredAnnotationNamesByStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().getDeclaredAnnotationNamesByStereotype(p0);
    }

    @Override
    public java.util.Optional<java.lang.Class<? extends java.lang.annotation.Annotation>> getDeclaredAnnotationTypeByStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().getDeclaredAnnotationTypeByStereotype(p0);
    }

    @Override
    public java.util.Optional<java.lang.Class<? extends java.lang.annotation.Annotation>> getDeclaredAnnotationTypeByStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().getDeclaredAnnotationTypeByStereotype(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.List<io.micronaut.core.annotation.AnnotationValue<A>> getDeclaredAnnotationValuesByName(java.lang.String p0) {
        return getAnnotationMetadata().getDeclaredAnnotationValuesByName(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> java.util.List<io.micronaut.core.annotation.AnnotationValue<A>> getDeclaredAnnotationValuesByType(java.lang.Class<A> p0) {
        return getAnnotationMetadata().getDeclaredAnnotationValuesByType(p0);
    }

    @Override
    public io.micronaut.core.annotation.AnnotationMetadata getDeclaredMetadata() {
        return getAnnotationMetadata().getDeclaredMetadata();
    }

    @Override
    public java.util.Set<java.lang.String> getDeclaredStereotypeAnnotationNames() {
        return getAnnotationMetadata().getDeclaredStereotypeAnnotationNames();
    }

    @Override
    public <V> java.util.Optional<V> getDefaultValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1, io.micronaut.core.type.Argument<V> p2) {
        return getAnnotationMetadata().getDefaultValue(p0, p1, p2);
    }

    @Override
    public <V> java.util.Optional<V> getDefaultValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1, java.lang.Class<V> p2) {
        return getAnnotationMetadata().getDefaultValue(p0, p1, p2);
    }

    @Override
    public <V> java.util.Optional<V> getDefaultValue(java.lang.String p0, java.lang.String p1, io.micronaut.core.type.Argument<V> p2) {
        return getAnnotationMetadata().getDefaultValue(p0, p1, p2);
    }

    @Override
    public <V> java.util.Optional<V> getDefaultValue(java.lang.String p0, java.lang.String p1, java.lang.Class<V> p2) {
        return getAnnotationMetadata().getDefaultValue(p0, p1, p2);
    }

    @Override
    public java.util.Map<java.lang.CharSequence, java.lang.Object> getDefaultValues(java.lang.String p0) {
        return getAnnotationMetadata().getDefaultValues(p0);
    }

    @Override
    public java.util.Set<java.lang.String> getStereotypeAnnotationNames() {
        return getAnnotationMetadata().getStereotypeAnnotationNames();
    }

    @Override
    public io.micronaut.core.annotation.AnnotationMetadata getTargetAnnotationMetadata() {
        return getAnnotationMetadata().getTargetAnnotationMetadata();
    }

    @Override
    public java.util.Optional<java.lang.Object> getValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().getValue(p0);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, io.micronaut.core.type.Argument<V> p1) {
        return getAnnotationMetadata().getValue(p0, p1);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.Class<V> p1) {
        return getAnnotationMetadata().getValue(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.Object> getValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().getValue(p0, p1);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1, io.micronaut.core.type.Argument<V> p2) {
        return getAnnotationMetadata().getValue(p0, p1, p2);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1, java.lang.Class<V> p2) {
        return getAnnotationMetadata().getValue(p0, p1, p2);
    }

    @Override
    public java.util.Optional<java.lang.Object> getValue(java.lang.String p0) {
        return getAnnotationMetadata().getValue(p0);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.String p0, io.micronaut.core.type.Argument<V> p1) {
        return getAnnotationMetadata().getValue(p0, p1);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.String p0, java.lang.Class<V> p1) {
        return getAnnotationMetadata().getValue(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.Object> getValue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().getValue(p0, p1);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.String p0, java.lang.String p1, io.micronaut.core.type.Argument<V> p2) {
        return getAnnotationMetadata().getValue(p0, p1, p2);
    }

    @Override
    public <V> java.util.Optional<V> getValue(java.lang.String p0, java.lang.String p1, java.lang.Class<V> p2) {
        return getAnnotationMetadata().getValue(p0, p1, p2);
    }

    @Override
    public <V> io.micronaut.core.value.OptionalValues<V> getValues(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.Class<V> p1) {
        return getAnnotationMetadata().getValues(p0, p1);
    }

    @Override
    public <V> io.micronaut.core.value.OptionalValues<V> getValues(java.lang.String p0, java.lang.Class<V> p1) {
        return getAnnotationMetadata().getValues(p0, p1);
    }

    @Override
    public boolean hasAnnotation(java.lang.@Nullable Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().hasAnnotation(p0);
    }

    @Override
    public boolean hasAnnotation(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().hasAnnotation(p0);
    }

    @Override
    public boolean hasDeclaredAnnotation(java.lang.@Nullable Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().hasDeclaredAnnotation(p0);
    }

    @Override
    public boolean hasDeclaredAnnotation(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().hasDeclaredAnnotation(p0);
    }

    @Override
    public boolean hasDeclaredStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> @Nullable ... p0) {
        return getAnnotationMetadata().hasDeclaredStereotype(p0);
    }

    @Override
    public boolean hasDeclaredStereotype(java.lang.@Nullable Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().hasDeclaredStereotype(p0);
    }

    @Override
    public boolean hasDeclaredStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().hasDeclaredStereotype(p0);
    }

    @Override
    public boolean hasSimpleAnnotation(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().hasSimpleAnnotation(p0);
    }

    @Override
    public boolean hasSimpleDeclaredAnnotation(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().hasSimpleDeclaredAnnotation(p0);
    }

    @Override
    public boolean hasStereotype(java.lang.Class<? extends java.lang.annotation.Annotation> @Nullable ... p0) {
        return getAnnotationMetadata().hasStereotype(p0);
    }

    @Override
    public boolean hasStereotype(java.lang.String @Nullable [] p0) {
        return getAnnotationMetadata().hasStereotype(p0);
    }

    @Override
    public boolean hasStereotype(java.lang.@Nullable Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().hasStereotype(p0);
    }

    @Override
    public boolean hasStereotype(java.lang.@Nullable String p0) {
        return getAnnotationMetadata().hasStereotype(p0);
    }

    @Override
    public java.util.OptionalInt intValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().intValue(p0);
    }

    @Override
    public java.util.OptionalInt intValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().intValue(p0, p1);
    }

    @Override
    public java.util.OptionalInt intValue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().intValue(p0, p1);
    }

    @Override
    public boolean isAnnotationPresent(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().isAnnotationPresent(p0);
    }

    @Override
    public boolean isDeclaredAnnotationPresent(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().isDeclaredAnnotationPresent(p0);
    }

    @Override
    public boolean isEmpty() {
        return getAnnotationMetadata().isEmpty();
    }

    @Override
    public boolean isFalse(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().isFalse(p0, p1);
    }

    @Override
    public boolean isFalse(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().isFalse(p0, p1);
    }

    @Override
    public boolean isPresent(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().isPresent(p0, p1);
    }

    @Override
    public boolean isPresent(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().isPresent(p0, p1);
    }

    @Override
    public boolean isRepeatableAnnotation(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().isRepeatableAnnotation(p0);
    }

    @Override
    public boolean isRepeatableAnnotation(java.lang.String p0) {
        return getAnnotationMetadata().isRepeatableAnnotation(p0);
    }

    @Override
    public boolean isTrue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().isTrue(p0, p1);
    }

    @Override
    public boolean isTrue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().isTrue(p0, p1);
    }

    @Override
    public java.util.OptionalLong longValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().longValue(p0, p1);
    }

    @Override
    public java.util.OptionalLong longValue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().longValue(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.String> stringValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().stringValue(p0);
    }

    @Override
    public java.util.Optional<java.lang.String> stringValue(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().stringValue(p0, p1);
    }

    @Override
    public java.util.Optional<java.lang.String> stringValue(java.lang.String p0) {
        return getAnnotationMetadata().stringValue(p0);
    }

    @Override
    public java.util.Optional<java.lang.String> stringValue(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().stringValue(p0, p1);
    }

    @Override
    public java.lang.String[] stringValues(java.lang.Class<? extends java.lang.annotation.Annotation> p0) {
        return getAnnotationMetadata().stringValues(p0);
    }

    @Override
    public java.lang.String[] stringValues(java.lang.Class<? extends java.lang.annotation.Annotation> p0, java.lang.String p1) {
        return getAnnotationMetadata().stringValues(p0, p1);
    }

    @Override
    public java.lang.String[] stringValues(java.lang.String p0) {
        return getAnnotationMetadata().stringValues(p0);
    }

    @Override
    public java.lang.String[] stringValues(java.lang.String p0, java.lang.String p1) {
        return getAnnotationMetadata().stringValues(p0, p1);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> @Nullable A synthesize(java.lang.Class<A> p0) {
        return getAnnotationMetadata().synthesize(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> @Nullable A synthesize(java.lang.Class<A> p0, java.lang.String p1) {
        return getAnnotationMetadata().synthesize(p0, p1);
    }

    @Override
    public java.lang.annotation.Annotation[] synthesizeAll() {
        return getAnnotationMetadata().synthesizeAll();
    }

    @Override
    public <A extends java.lang.annotation.Annotation> A[] synthesizeAnnotationsByType(java.lang.Class<A> p0) {
        return getAnnotationMetadata().synthesizeAnnotationsByType(p0);
    }

    @Override
    public java.lang.annotation.Annotation[] synthesizeDeclared() {
        return getAnnotationMetadata().synthesizeDeclared();
    }

    @Override
    public <A extends java.lang.annotation.Annotation> @Nullable A synthesizeDeclared(java.lang.Class<A> p0) {
        return getAnnotationMetadata().synthesizeDeclared(p0);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> @Nullable A synthesizeDeclared(java.lang.Class<A> p0, java.lang.String p1) {
        return getAnnotationMetadata().synthesizeDeclared(p0, p1);
    }

    @Override
    public <A extends java.lang.annotation.Annotation> A[] synthesizeDeclaredAnnotationsByType(java.lang.Class<A> p0) {
        return getAnnotationMetadata().synthesizeDeclaredAnnotationsByType(p0);
    }
}
