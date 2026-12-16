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
package io.micronaut.core.beans;

import io.micronaut.core.annotation.AnnotationMetadataDelegate;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.beans.exceptions.IntrospectionException;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.reflect.exception.InstantiationException;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArgumentUtils;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * A {@link BeanIntrospection} is the result of compile time computation of a beans properties and annotation metadata.
 *
 * <p>This interface allows you to instantiate and read and write to bean properties without using reflection or caching reflective metadata, which is
 * expensive from a memory consumption perspective.</p>
 *
 * <p>{@link BeanIntrospection} instances can be obtained either via {@link #getIntrospection(Class)} or via the {@link BeanIntrospector}.</p>
 *
 * <p>A {@link BeanIntrospection} is only computed at compilation time if the class is annotated with {@link io.micronaut.core.annotation.Introspected}. </p>
 *
 * @param <T> The bean type
 * @author graemerocher
 * @see BeanIntrospector
 * @see io.micronaut.core.annotation.Introspected
 * @since 1.1
 */
public interface BeanIntrospection<T> extends AnnotationMetadataDelegate, BeanInfo<T> {

    /**
     * @return An immutable collection of properties.
     */
    Collection<BeanProperty<T, Object>> getBeanProperties();

    /**
     * @return An immutable collection of read properties.
     * @since 4.4.0
     */
    default List<BeanReadProperty<T, Object>> getBeanReadProperties() {
        return List.of();
    }

    /**
     * @return An immutable collection of write properties.
     * @since 4.4.0
     */
    default List<BeanWriteProperty<T, Object>> getBeanWriteProperties() {
        return List.of();
    }

    /**
     * Get all the bean properties annotated for the given annotation type. If the annotation is {@link io.micronaut.core.annotation.Introspected#indexed()} by the given annotation,
     * then it will be included in the resulting list.
     *
     * @param annotationType The annotation type
     * @return An immutable collection of properties.
     * @see io.micronaut.core.annotation.Introspected#indexed()
     */
    Collection<BeanProperty<T, Object>> getIndexedProperties(Class<? extends Annotation> annotationType);

    /**
     * @return Obtain a builder for this introspection.
     * @since 4.1.0
     */
    Builder<T> builder();

    /**
     * Can the introspection be constructed with {@link #builder()}.
     *
     * @return True if it can
     * @since 4.1.0
     */
    default boolean isBuildable() {
        return false;
    }

    /**
     * Does the introspection have a backing builder.
     *
     * <p>This method exists so that consumers can choose to optimize towards direct instantiation using {@link #instantiate()} if no builder is present.</p>
     *
     * @return True if a backing builder is present.
     * @since 4.1.0
     */
    default boolean hasBuilder() {
        return false;
    }

    /**
     * Instantiates an instance of the bean, throwing an exception is instantiation is not possible.
     *
     * @return An instance
     * @throws InstantiationException If the bean cannot be instantiated or the arguments are not satisfied.
     */
    T instantiate() throws InstantiationException;

    /**
     * Instantiates an instance of the bean, throwing an exception is instantiation is not possible.
     *
     * @param arguments The arguments required to instantiate bean. Should match the types returned by {@link #getConstructorArguments()}
     * @return An instance
     * @throws InstantiationException If the bean cannot be instantiated.
     */
    default T instantiate(@Nullable Object... arguments) throws InstantiationException {
        return instantiate(true, arguments);
    }

    /**
     * Instantiates an instance of the bean, throwing an exception is instantiation is not possible.
     *
     * @param strictNullable If true, require null parameters to be annotated with a nullable annotation
     * @param arguments      The arguments required to instantiate bean. Should match the types returned by {@link #getConstructorArguments()}
     * @return An instance
     * @throws InstantiationException If the bean cannot be instantiated.
     */
    T instantiate(boolean strictNullable, @Nullable Object... arguments) throws InstantiationException;

    /**
     * Instantiates an instance of the bean, stating which of the arguments the caller provided.
     *
     * <p>An argument that was not provided takes the default value that its constructor parameter
     * declares, such as a Kotlin default value, and its value in {@code arguments} is ignored. An
     * argument that was provided is passed as given, {@code null} included, so that a {@code null}
     * for a nullable parameter that declares a non-null default stays {@code null}. This lets a
     * caller that binds data in which a field may be absent or explicitly {@code null} tell the two
     * apart, which {@link #instantiate(boolean, Object...)} cannot: it treats every {@code null} as
     * absent and passes the default in its place.</p>
     *
     * <p>A parameter that declares no default receives {@code null}, or the default value of its
     * primitive type, when its argument is not provided, as it does from
     * {@link #instantiate(boolean, Object...)}. With {@code strictNullable} a provided {@code null}
     * for a parameter that is not nullable fails as it does there. A Kotlin parameter that declares a
     * default counts as nullable to the introspection, since a {@code null} passed to
     * {@link #instantiate(boolean, Object...)} gives it its default, so a provided {@code null} for one
     * declared non-null fails in the constructor, with Kotlin's {@link NullPointerException}.</p>
     *
     * <p>An introspection generated by a compiler older than this method, and an implementation
     * that does not override it, cannot tell a provided {@code null} apart from an argument that was
     * not provided: an argument that was not provided is passed as {@code null} to
     * {@link #instantiate(boolean, Object...)}.</p>
     *
     * @param strictNullable If true, require null parameters to be annotated with a nullable annotation
     * @param arguments      The arguments required to instantiate bean. Should match the types returned by {@link #getConstructorArguments()}
     * @param provided       Whether each argument was provided, one entry for each argument
     * @return An instance
     * @throws InstantiationException If the bean cannot be instantiated, or {@code provided} and {@code arguments} differ in length
     * @since 5.3.3
     */
    default T instantiateProvided(boolean strictNullable, @Nullable Object[] arguments, boolean[] provided) throws InstantiationException {
        ArgumentUtils.requireNonNull("arguments", arguments);
        ArgumentUtils.requireNonNull("provided", provided);
        if (provided.length != arguments.length) {
            throw new InstantiationException("Provided flag count [" + provided.length + "] doesn't match argument count: " + arguments.length);
        }
        @Nullable Object[] values = arguments;
        Argument<?>[] constructorArguments = getConstructorArguments();
        for (int i = 0; i < provided.length; i++) {
            if (!provided[i]) {
                if (values == arguments) {
                    // copied on the first absent argument, into an actual Object[]: the caller's array may be
                    // of a narrower component type
                    values = Arrays.copyOf(arguments, arguments.length, Object[].class);
                }
                values[i] = i < constructorArguments.length ? absentValue(constructorArguments[i]) : null;
            }
        }
        return instantiate(strictNullable, values);
    }

    /**
     * The value passed for an argument that was not provided: {@code null}, which reads as "take the
     * default", except for a primitive parameter that is not declared nullable. Such a parameter
     * declares no default (one with a default is reported nullable), so it receives the zero value
     * of its type, which it cannot receive as {@code null}.
     *
     * @param argument The constructor argument
     * @return The value
     */
    private static @Nullable Object absentValue(Argument<?> argument) {
        Class<?> type = argument.getType();
        if (!type.isPrimitive() || argument.isDeclaredNullable()) {
            return null;
        } else if (type == boolean.class) {
            return false;
        } else if (type == char.class) {
            return (char) 0;
        } else if (type == byte.class) {
            return (byte) 0;
        } else if (type == short.class) {
            return (short) 0;
        } else if (type == int.class) {
            return 0;
        } else if (type == long.class) {
            return 0L;
        } else if (type == float.class) {
            return 0F;
        } else if (type == double.class) {
            return 0D;
        }
        return null;
    }

    /**
     * The bean type.
     *
     * @return The bean type
     */
    @Override
    Class<T> getBeanType();

    /**
     * Get all the bean properties annotated for the given type.
     *
     * @param annotationType  The annotation type
     * @param annotationValue The annotation value
     * @return An immutable collection of properties.
     * @see io.micronaut.core.annotation.Introspected#indexed()
     */
    Optional<BeanProperty<T, Object>> getIndexedProperty(
        Class<? extends Annotation> annotationType,
        String annotationValue);

    /**
     * Returns the {@link BeanMethod} instances for this introspection.
     *
     * <p>The {@link BeanMethod} instances are only those methods annotated with {@code io.micronaut.context.annotation.Executable} and hence represent a subset
     * of the actual methods of the class and do not include any methods that are exposed as {@link BeanProperty} instances.</p>
     *
     * @return An immutable collection of methods.
     * @since 2.3.0
     */
    default Collection<BeanMethod<T, Object>> getBeanMethods() {
        return Collections.emptyList();
    }

    /**
     * Get first bean properties annotated for the given type.
     *
     * @param annotationType The annotation type
     * @return An immutable collection of properties.
     * @see io.micronaut.core.annotation.Introspected#indexed()
     */
    default Optional<BeanProperty<T, Object>> getIndexedProperty(
        Class<? extends Annotation> annotationType) {
        return getIndexedProperties(annotationType).stream().findFirst();
    }

    /**
     * The constructor arguments needed to instantiate the bean.
     *
     * @return An argument array
     */
    default Argument<?>[] getConstructorArguments() {
        return Argument.ZERO_ARGUMENTS;
    }

    /**
     * If the bean itself declares any type arguments this method will return the arguments that represent those
     * types.
     *
     * <p>Note this returns the type arguments the bean type <em>declares</em>, not the arguments it binds in a
     * super type. Use {@link #getTypeArguments(Class)} for the latter.</p>
     *
     * @return The type arguments
     * @since 5.2.0
     */
    default List<Argument<?>> getTypeArguments() {
        return getTypeArguments(getBeanType());
    }

    /**
     * Return the type arguments this bean binds in the given interface or super type.
     *
     * <p>For example a type declared as {@code class Foo implements Function<String, Integer>} answers
     * {@code [String T, Integer R]} for {@code Function.class}.</p>
     *
     * @param type The super class or interface type
     * @return The type arguments, never {@code null}
     * @since 5.2.0
     */
    default List<Argument<?>> getTypeArguments(@Nullable Class<?> type) {
        if (type == null) {
            return Collections.emptyList();
        }
        return getTypeArguments(type.getName());
    }

    /**
     * Return the type arguments this bean binds in the given interface or super type.
     *
     * @param type The super class or interface type name
     * @return The type arguments, never {@code null}
     * @since 5.2.0
     */
    default List<Argument<?>> getTypeArguments(@Nullable String type) {
        return Collections.emptyList();
    }

    /**
     * Obtain a property by name.
     *
     * @param name The name of the property
     * @return A bean property if found
     */
    default Optional<BeanProperty<T, Object>> getProperty(String name) {
        return getBeanProperties().stream().filter(p -> p.getName().equals(name)).findFirst();
    }

    /**
     * Obtain a read property by name.
     *
     * @param name The name of the property
     * @return A bean read property if found
     * @since 4.4.0
     */
    default Optional<BeanReadProperty<T, Object>> getReadProperty(String name) {
        return getBeanReadProperties().stream().filter(p -> p.getName().equals(name)).findFirst();
    }

    /**
     * Obtain a write property by name.
     *
     * @param name The name of the property
     * @return A bean write property if found
     * @since 4.4.0
     */
    default Optional<BeanWriteProperty<T, Object>> getWriteProperty(String name) {
        return getBeanWriteProperties().stream().filter(p -> p.getName().equals(name)).findFirst();
    }

    /**
     * Obtain the property index position.
     *
     * <p>Property names are expected to be unique.</p>
     *
     * @param name The name of the property
     * @return A property index or -1 of not found.
     * @throws NullPointerException if {@code name} is null
     * @since 3.1
     */
    default int propertyIndexOf(String name) {
        ArgumentUtils.requireNonNull("name", name);
        int index = 0;
        for (BeanProperty<T, Object> property : getBeanProperties()) {
            if (property.getName().equals(name)) {
                return index;
            }
            index++;
        }
        return -1;
    }

    /**
     * Finds the index of the constructor argument with the given name.
     *
     * @param name The argument name
     * @return The index into {@link #getConstructorArguments()}, or {@code -1} if there is no such
     * argument. Argument names are expected to be unique; if they are not, implementations may
     * throw {@link IllegalArgumentException}. This default returns the first match.
     * @throws NullPointerException if {@code name} is null
     * @since 5.3.0
     */
    default int constructorArgumentIndexOf(String name) {
        ArgumentUtils.requireNonNull("name", name);
        Argument<?>[] arguments = getConstructorArguments();
        for (int i = 0; i < arguments.length; i++) {
            if (arguments[i].getName().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Finds the constructor argument with the given name.
     *
     * @param name The argument name
     * @return The constructor argument, or an empty {@link Optional} if there is no such argument
     * @throws NullPointerException if {@code name} is null
     * @see #constructorArgumentIndexOf(String)
     * @since 5.3.0
     */
    default Optional<Argument<?>> getConstructorArgument(String name) {
        int index = constructorArgumentIndexOf(name);
        return index == -1 ? Optional.empty() : Optional.of(getConstructorArguments()[index]);
    }

    /**
     * Gets a property of the given name and type or throws {@link IntrospectionException} if the property is not present.
     *
     * @param name The name
     * @param type The type
     * @param <P>  The property generic type
     * @return The property
     */
    default <P> BeanProperty<T, P> getRequiredProperty(String name, Class<P> type) {
        return getProperty(name, type)
            .orElseThrow(() -> new IntrospectionException("No property [" + name + "] of type [" + type + "] present"));
    }

    /**
     * Gets a read property of the given name and type or throws {@link IntrospectionException} if the property is not present.
     *
     * @param name The name
     * @param type The type
     * @param <P>  The property generic type
     * @return The property
     * @since 4.4.0
     */
    default <P> BeanReadProperty<T, P> getRequiredReadProperty(String name, Class<P> type) {
        return getReadProperty(name, type)
            .orElseThrow(() -> new IntrospectionException("No read property [" + name + "] of type [" + type + "] present"));
    }

    /**
     * Gets a write property of the given name and type or throws {@link IntrospectionException} if the property is not present.
     *
     * @param name The name
     * @param type The type
     * @param <P>  The property generic type
     * @return The property
     * @since 4.4.0
     */
    default <P> BeanWriteProperty<T, P> getRequiredWriteProperty(String name, Class<P> type) {
        return getWriteProperty(name, type)
            .orElseThrow(() -> new IntrospectionException("No write property [" + name + "] of type [" + type + "] present"));
    }

    /**
     * Obtain a property by name and type.
     *
     * @param name The name of the property
     * @param type The property type to search for
     * @param <P>  The property type
     * @return A bean property if found
     */
    default <P> Optional<BeanProperty<T, P>> getProperty(String name, Class<P> type) {
        ArgumentUtils.requireNonNull("name", name);
        ArgumentUtils.requireNonNull("type", type);

        final BeanProperty<T, ?> prop = getProperty(name).orElse(null);
        if (prop != null && ReflectionUtils.getWrapperType(type).isAssignableFrom(ReflectionUtils.getWrapperType(prop.getType()))) {
            //noinspection unchecked
            return Optional.of((BeanProperty<T, P>) prop);
        }
        return Optional.empty();
    }

    /**
     * Obtain a read property by name and type.
     *
     * @param name The name of the property
     * @param type The property type to search for
     * @param <P>  The property type
     * @return A bean read property if found
     */
    default <P> Optional<BeanReadProperty<T, P>> getReadProperty(String name, Class<P> type) {
        ArgumentUtils.requireNonNull("name", name);
        ArgumentUtils.requireNonNull("type", type);

        final BeanReadProperty<T, ?> prop = getReadProperty(name).orElse(null);
        if (prop != null && ReflectionUtils.getWrapperType(type).isAssignableFrom(ReflectionUtils.getWrapperType(prop.getType()))) {
            //noinspection unchecked
            return Optional.of((BeanReadProperty<T, P>) prop);
        }
        return Optional.empty();
    }

    /**
     * Obtain a write property by name and type.
     *
     * @param name The name of the property
     * @param type The property type to search for
     * @param <P>  The property type
     * @return A bean write property if found
     * @since 4.4.0
     */
    default <P> Optional<BeanWriteProperty<T, P>> getWriteProperty(String name, Class<P> type) {
        ArgumentUtils.requireNonNull("name", name);
        ArgumentUtils.requireNonNull("type", type);

        final BeanWriteProperty<T, ?> prop = getWriteProperty(name).orElse(null);
        if (prop != null && ReflectionUtils.getWrapperType(type).isAssignableFrom(ReflectionUtils.getWrapperType(prop.getType()))) {
            //noinspection unchecked
            return Optional.of((BeanWriteProperty<T, P>) prop);
        }
        return Optional.empty();
    }

    /**
     * The property names as an array.
     *
     * @return The property names
     */
    default String[] getPropertyNames() {
        return getBeanProperties().stream().map(BeanProperty::getName).toArray(String[]::new);
    }

    /**
     * The read property names as an array.
     *
     * @return The property names
     * @since 4.4.0
     */
    default String[] getReadPropertyNames() {
        return getBeanReadProperties().stream().map(BeanReadProperty::getName).toArray(String[]::new);
    }

    /**
     * @return The bean constructor.
     * @since 3.0.0
     */
    default BeanConstructor<T> getConstructor() {
        return new BeanConstructor<T>() {
            @Override
            public Class<T> getDeclaringBeanType() {
                return getBeanType();
            }

            @Override
            public Argument<?>[] getArguments() {
                return getConstructorArguments();
            }

            @Override
            public T instantiate(Object... parameterValues) {
                return BeanIntrospection.this.instantiate(parameterValues);
            }
        };
    }

    /**
     * Returns the constructors this introspection describes.
     *
     * <p>By default an introspection only describes the constructor used to instantiate beans, in
     * which case this method returns a singleton list containing {@link #getConstructor()}. When the
     * introspected type opts in via {@link io.micronaut.core.annotation.Introspected#constructors()},
     * or by annotating individual constructors with {@code io.micronaut.context.annotation.Executable},
     * every described constructor is returned, including its own annotation metadata and the
     * annotation metadata of its parameters.</p>
     *
     * <p>A described constructor reports the parameters of its JVM signature, which for a non-static
     * inner class means that {@link BeanConstructor#getArguments()} starts with the implicit enclosing
     * instance, named {@code this$0}, exactly as {@link java.lang.reflect.Constructor#getParameterTypes()}
     * reports it. The enclosing instance must therefore be passed first to
     * {@link BeanConstructor#instantiate(Object...)}. {@link #getConstructor()} and
     * {@link #getConstructorArguments()} keep the source level view and never describe it, so for a
     * non-static inner class the first element of this list does not report the same arguments as
     * {@link #getConstructor()}.</p>
     *
     * @return Every described constructor of the type, {@link #getConstructor()} first
     * @since 5.2.0
     */
    default List<BeanConstructor<T>> getConstructors() {
        return List.of(getConstructor());
    }

    /**
     * Whether this introspection tells the declarations of the bean type apart from the ones it inherits.
     *
     * <p>A property merges what its field, its accessors and every super type declaring one of them carry
     * into one annotation metadata, and a method merges the annotations of the methods it overrides. A
     * specification attributing an annotation to the element declaring it - Jakarta Validation puts a
     * constraint an interface declares in the implicit group of that interface, validates a constraint of a
     * field against the field rather than the getter, and reports the constraints of an element apart from the
     * inherited ones - needs them apart. An introspection separating them lists in
     * {@link BeanProperty#getMembers()} the field of a property and the accessor of every type of the
     * hierarchy declaring one, each carrying the annotations of its own declaration only, and answers what a
     * method declares itself through {@link BeanMethod#getDeclaredMethodAnnotationMetadata()}.</p>
     *
     * <p>A generated introspection separates the declarations when it is compiled with
     * {@link io.micronaut.core.annotation.Introspected#members()}; by default it does not, and the members of
     * its properties are empty.</p>
     *
     * @return True if the members of a property and the annotations of a method are reported by the type
     * declaring them
     * @since 5.2.0
     */
    @Experimental
    default boolean separatesDeclarations() {
        return false;
    }

    /**
     * The hierarchy of the bean type: its super classes and interfaces, with what each of them extends and
     * implements, and the methods the bean type declares itself.
     *
     * <p>A generated introspection describes it when it is compiled with
     * {@link io.micronaut.core.annotation.Introspected#hierarchy()}; by default it does not.</p>
     *
     * @return The hierarchy, or empty if the introspection does not describe it
     * @since 5.3.0
     */
    @Experimental
    default Optional<BeanTypeHierarchy> getTypeHierarchy() {
        return Optional.empty();
    }

    /**
     * Whether this introspection was generated at compile time, rather than built at runtime by a
     * {@link BeanIntrospectionFallback} such as the reflective one of {@code micronaut-reflection}.
     *
     * @return True if the introspection was generated at compile time
     * @since 5.3.0
     * @see BeanIntrospector#withoutFallbacks()
     */
    @Experimental
    default boolean isGenerated() {
        return false;
    }

    /**
     * Obtains an introspection from the default {@link BeanIntrospector}.
     *
     * @param type The type
     * @param <T2> The generic type
     * @return The introspection
     * @throws io.micronaut.core.beans.exceptions.IntrospectionException If the introspection cannot be found or errors when loading
     */
    static <T2> BeanIntrospection<T2> getIntrospection(Class<T2> type) {
        return BeanIntrospector.SHARED.getIntrospection(type);
    }

    /**
     * A builder style API for creating instances that abstracts whether the instance is a record, bean or created by another builder.
     *
     * @param <T> The bean type.
     * @since 4.1.0
     */
    interface Builder<T> {
        /**
         * All the arguments possible for creating the instance.
         *
         * @return The arguments
         */
        Argument<?>[] getBuilderArguments();

        /**
         * Any arguments required by the build method. If the build method has arguments these should be provided by {@link #build()}.
         *
         * @return The arguments
         */
        Argument<?>[] getBuildMethodArguments();

        /**
         * @param name The argument name
         * @return The index.
         */
        int indexOf(String name);

        /**
         * Create the instance with the given value for the given property.
         *
         * @param name  The name of the argument
         * @param value The value
         * @return This builder
         */
        Builder<T> with(String name, @Nullable Object value);

        /**
         * Create the instance copying properties from the given instance to start.
         *
         * @param existing The existing bean
         * @return This builder
         */
        Builder<T> with(T existing);

        /**
         * Create the instance with the given value for the given property.
         *
         * @param index    The index of the argument
         * @param argument The argument
         * @param value    The value
         * @param <A>      The generic type
         * @return This builder
         */
        <A> Builder<T> with(int index, Argument<A> argument, @Nullable A value);

        /**
         * Sets the given argument to {@code null}, as a provided value.
         *
         * <p>{@link #with(String, Object)} with a {@code null} value leaves the argument unset, so a
         * constructor parameter that declares a default, such as a Kotlin default value, takes its
         * default. An argument set with this method is passed as {@code null} instead, as
         * {@link BeanIntrospection#instantiateProvided(boolean, Object[], boolean[])} passes a provided
         * {@code null}. Setting a value with {@code with} afterwards replaces the {@code null}.</p>
         *
         * <p>Once this method is called, a type created by a builder of its own (see
         * {@code Introspected.IntrospectionBuilder}) is passed only the arguments that were set, values
         * and {@code null}s set with this method, so an argument left unset keeps that builder's
         * default. Without it a nullable argument left unset is passed as {@code null}.</p>
         *
         * <p>A builder that cannot tell the two apart, such as one that does not override this method,
         * treats it as {@code with(name, null)}.</p>
         *
         * @param name The name of the argument
         * @return This builder
         * @since 5.3.3
         */
        default Builder<T> withNull(String name) {
            return with(name, null);
        }

        /**
         * Sets the argument at the given index to {@code null}, as a provided value.
         *
         * @param index The index of the argument
         * @return This builder
         * @see #withNull(String)
         * @since 5.3.3
         */
        default Builder<T> withNull(int index) {
            @SuppressWarnings("unchecked")
            Argument<Object> argument = (Argument<Object>) getBuilderArguments()[index];
            return with(index, argument, null);
        }

        /**
         * Create the instance with the given value for the given property.
         *
         * @param index             The index of the argument
         * @param argument          The argument
         * @param value             The value
         * @param conversionService The conversion service
         * @param <A>               The generic type
         * @return This builder
         */
        <A> Builder<T> convert(int index, ArgumentConversionContext<A> argument, @Nullable Object value, ConversionService conversionService);

        /**
         * Build the instance from the current state.
         *
         * @return The built instance.
         * @throws IllegalArgumentException If one of the supplied inputs is invalid
         */
        T build();

        /**
         * Build the instance from the current state and given parameters to the build method.
         *
         * @param params The params
         * @return The built instance.
         * @throws IllegalArgumentException If one of the supplied inputs is invalid
         */
        T build(Object... params);
    }
}
