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
package io.micronaut.core.type;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.CollectionUtils;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.SortedSet;
import java.util.Vector;

/**
 * Represents an argument to a constructor or method.
 *
 * @param <T> The argument type
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public class DefaultArgument<T> implements Argument<T>, ArgumentCoercible<T> {

    public static final Set<String> CONTAINER_TYPES = CollectionUtils.setOf(
        List.class.getName(),
        Set.class.getName(),
        Collection.class.getName(),
        Queue.class.getName(),
        SortedSet.class.getName(),
        Deque.class.getName(),
        Vector.class.getName(),
        ArrayList.class.getName()
    );
    public static final Set<String> PROVIDER_TYPES = CollectionUtils.setOf(
            "io.micronaut.context.BeanProvider",
            "javax.inject.Provider",
            "jakarta.inject.Provider"
    );

    private final Class<T> type;
    @Nullable
    private final String name;
    private final Map<String, Argument<?>> typeParameters;
    private final Argument<?> @Nullable [] typeParameterArray;
    private final AnnotationMetadata annotationMetadata;
    private final boolean isTypeVar;
    /**
     * The component this array was written with, {@code null} when it is rebuilt from the array.
     */
    @Nullable
    private final Argument<?> componentType;
    @Nullable
    private String namePrecalculated;
    @Nullable
    private Boolean reactive;
    // the type hash code of a parameterized argument, 0 until computed
    private int typeHashCode;

    /**
     * @param type               The type
     * @param name               The name
     * @param annotationMetadata The annotation metadata
     * @param genericTypes       The generic types
     */
    public DefaultArgument(Class<T> type, @Nullable String name, @Nullable AnnotationMetadata annotationMetadata, Argument<?> @Nullable ... genericTypes) {
        this(type,
             name,
             annotationMetadata,
             ArrayUtils.isNotEmpty(genericTypes) ? initializeTypeParameters(genericTypes) : Collections.emptyMap(),
             genericTypes
        );
    }

    /**
     * @param type               The type
     * @param annotationMetadata The annotation metadata
     * @param genericTypes       The generic types
     */
    public DefaultArgument(Class<T> type, @Nullable AnnotationMetadata annotationMetadata, Argument<?> @Nullable ... genericTypes) {
        this(type,
                null,
                annotationMetadata,
                ArrayUtils.isNotEmpty(genericTypes) ? initializeTypeParameters(genericTypes) : Collections.emptyMap(),
                genericTypes
        );
    }

    /**
     * @param type               The type
     * @param name               The name
     * @param annotationMetadata The annotation metadata
     * @param typeParameters     The map of parameters
     * @param typeParameterArray The array of arguments
     */
    public DefaultArgument(Class<T> type, @Nullable String name, @Nullable AnnotationMetadata annotationMetadata, Map<String, Argument<?>> typeParameters, Argument<?> @Nullable [] typeParameterArray) {
        this(type, name, annotationMetadata, typeParameters, typeParameterArray, false);
    }

    /**
     * @param type               The type
     * @param name               The name
     * @param annotationMetadata The annotation metadata
     * @param isTypeVariable     Is this argument a type variable
     * @param genericTypes       The generic types
     */
    public DefaultArgument(Class<T> type, @Nullable String name, @Nullable AnnotationMetadata annotationMetadata, boolean isTypeVariable, Argument<?> @Nullable ... genericTypes) {
        this(type,
                name,
                annotationMetadata,
                ArrayUtils.isNotEmpty(genericTypes) ? initializeTypeParameters(genericTypes) : Collections.emptyMap(),
                genericTypes,
                isTypeVariable
        );
    }

    /**
     * @param type               The type
     * @param name               The name
     * @param annotationMetadata The annotation metadata
     * @param typeParameters     The map of parameters
     * @param typeParameterArray The array of arguments
     * @param isTypeVariable     Is the argument a type variable
     */
    protected DefaultArgument(Class<T> type,
                              @Nullable String name,
                              @Nullable AnnotationMetadata annotationMetadata,
                              Map<String, Argument<?>> typeParameters,
                              Argument<?> @Nullable [] typeParameterArray, boolean isTypeVariable) {
        this(type, name, annotationMetadata, typeParameters, typeParameterArray, isTypeVariable, null);
    }

    private DefaultArgument(Class<T> type,
                            @Nullable String name,
                            @Nullable AnnotationMetadata annotationMetadata,
                            Map<String, Argument<?>> typeParameters,
                            Argument<?> @Nullable [] typeParameterArray,
                            boolean isTypeVariable,
                            @Nullable Argument<?> componentType) {
        this.type = Objects.requireNonNull(type, "Type cannot be null");
        this.name = name;
        this.annotationMetadata = annotationMetadata != null ? annotationMetadata : AnnotationMetadata.EMPTY_METADATA;
        this.typeParameters = typeParameters;
        this.typeParameterArray = typeParameterArray;
        this.isTypeVar = isTypeVariable;
        this.componentType = componentType;
    }

    /**
     * A copy of an argument with the component it was written with.
     *
     * @param argument      The argument
     * @param componentType The component, {@code null} to rebuild it from the array
     * @since 5.3.0
     */
    protected DefaultArgument(DefaultArgument<T> argument, @Nullable Argument<?> componentType) {
        this(argument.type, argument.name, argument.annotationMetadata, argument.typeParameters,
            argument.typeParameterArray, argument.isTypeVar, componentType);
    }

    /**
     * @param type               The type
     * @param name               The name
     * @param annotationMetadata The annotation metadata
     */
    public DefaultArgument(@Nullable Type type, @Nullable String name, @Nullable AnnotationMetadata annotationMetadata) {
        this.annotationMetadata = annotationMetadata != null ? annotationMetadata : AnnotationMetadata.EMPTY_METADATA;
        if (type == null) {
            type = getClass().getGenericSuperclass();
            if (type instanceof ParameterizedType parameterizedType) {
                type = parameterizedType.getActualTypeArguments()[0];
            } else {
                throw new IllegalArgumentException(type + " is not parameterized");
            }
        }
        if (type instanceof Class) {
            //noinspection unchecked
            this.type = (Class<T>) type;
            this.typeParameterArray = Argument.ZERO_ARGUMENTS;
        } else if (type instanceof ParameterizedType parameterizedType) {
            //noinspection unchecked
            this.type = (Class<T>) parameterizedType.getRawType();
            TypeVariable<Class<T>>[] params = this.type.getTypeParameters();
            Type[] paramValues = parameterizedType.getActualTypeArguments();
            typeParameterArray = new Argument[params.length];
            for (int i = 0; i < params.length; i++) {
                TypeVariable<?> param = params[i];
                Type value = paramValues[i];
                typeParameterArray[i] = new DefaultArgument<>(value, param.getName(), AnnotationMetadata.EMPTY_METADATA);
            }
        } else {
            throw new IllegalArgumentException(type.getClass().getSimpleName() + " types are not supported");
        }
        this.name = name;
        this.typeParameters = initializeTypeParameters(this.typeParameterArray);
        this.isTypeVar = false;
        this.componentType = null;
    }

    @Override
    public Argument<T> withName(@Nullable String name) {
        return new DefaultArgument<>(type, name, annotationMetadata, typeParameters, typeParameterArray, isTypeVar, componentType);
    }

    @Override
    public Argument<T> withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return new DefaultArgument<>(type, name, annotationMetadata, typeParameters, typeParameterArray, isTypeVar, componentType);
    }

    @Override
    public @Nullable Argument<?> componentType() {
        return componentType != null ? componentType : Argument.super.componentType();
    }

    @Override
    public Argument<T> withComponentType(Argument<?> componentType) {
        ArgumentStructure.checkComponentType(this, componentType);
        DefaultArgument<T> copy = copyWithComponentType(componentType);
        return copy != null ? copy : this;
    }

    /**
     * A copy of this argument of the same kind with the component it was written with, see
     * {@link #DefaultArgument(DefaultArgument, Argument)}.
     *
     * @param componentType The component, {@code null} to rebuild it from the array
     * @return The copy, or {@code null} if this kind of argument does not keep a component
     * @since 5.3.0
     */
    protected @Nullable DefaultArgument<T> copyWithComponentType(@Nullable Argument<?> componentType) {
        return getClass() == DefaultArgument.class ? new DefaultArgument<>(this, componentType) : null;
    }

    /**
     * Gives a copy of this argument the component this argument was written with.
     *
     * @param copy The copy, of the same kind as this argument
     * @return The copy with the component
     */
    final Argument<T> keepComponentType(DefaultArgument<T> copy) {
        if (componentType == null) {
            return copy;
        }
        DefaultArgument<T> withComponent = copy.copyWithComponentType(componentType);
        return withComponent != null ? withComponent : copy;
    }

    @Override
    public Argument<T> withTypeParameters(Argument<?>... typeParameters) {
        if (isRawType()) {
            // a subclass, such as the arguments the bean context wraps, may answer raw without being a DefaultRawArgument
            return new DefaultRawArgument<>(type, name, annotationMetadata, typeParameters);
        }
        return new DefaultArgument<>(type, name, annotationMetadata, initializeTypeParameters(typeParameters), typeParameters, isTypeVar);
    }

    @Override
    public boolean isTypeVariable() {
        return isTypeVar;
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return annotationMetadata;
    }

    @Override
    public Optional<Argument<?>> getFirstTypeVariable() {
        if (typeParameterArray != null && typeParameterArray.length > 0 && typeParameters.size() == typeParameterArray.length) {
            return Optional.of(typeParameterArray[0]);
        }
        if (!typeParameters.isEmpty()) {
            return Optional.of(typeParameters.values().iterator().next());
        }
        return Optional.empty();
    }

    @Override
    public Argument<?>[] getTypeParameters() {
        if (typeParameterArray == null) {
            return Argument.ZERO_ARGUMENTS;
        }
        return typeParameterArray;
    }

    @Override
    public Map<String, Argument<?>> getTypeVariables() {
        return this.typeParameters;
    }

    @Override
    public Class<T> getType() {
        return type;
    }

    @Override
    public boolean isReactive() {
        Boolean reactive = this.reactive;
        if (reactive == null) {
            reactive = Argument.super.isReactive();
            this.reactive = reactive;
        }
        return reactive;
    }

    @Override
    public String getName() {
        if (name != null) {
            return name;
        }
        if (namePrecalculated == null) {
            namePrecalculated = NameUtils.decapitalize(type.getSimpleName());
        }
        return namePrecalculated;
    }

    @Override
    public String toString() {
        StringBuilder builder = new StringBuilder(getType().getSimpleName());
        if (typeParameterArray != null && typeParameterArray.length > 0) {
            builder.append("<");
            for (int i = 0, typeParameterArrayLength = typeParameterArray.length; i < typeParameterArrayLength; i++) {
                Argument<?> argument = typeParameterArray[i];
                builder.append(argument.toString());
                if (i + 1 != typeParameterArrayLength) {
                    builder.append(", ");
                }
            }
            builder.append(">");
        }
        if (this.name != null) {
            builder.append(" ").append(getName());
        }
        return builder.toString();
    }

    @Override
    public boolean equalsType(@Nullable Argument<?> o) {
        if (this == o) {
            return true;
        }
        if (o == null) {
            return false;
        }
        return Objects.equals(type, o.getType()) &&
            equalsTypeVariables(typeParameters, o.getTypeVariables());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DefaultArgument)) {
            return false;
        }
        DefaultArgument<?> that = (DefaultArgument<?>) o;
        // A wildcard only equals a wildcard with the same bounds, so a plain argument must not equal one either
        return (this instanceof WildcardArgument<?>) == (that instanceof WildcardArgument<?>) &&
            Objects.equals(type, that.type) &&
            Objects.equals(getName(), that.getName()) &&
            Objects.equals(typeParameters, that.typeParameters);
    }

    @Override
    public int typeHashCode() {
        if (typeParameters.isEmpty()) {
            return 31 * (31 + Objects.hashCode(type));
        }
        int hash = typeHashCode;
        if (hash == 0) {
            hash = computeTypeHashCode();
            typeHashCode = hash;
        }
        return hash;
    }

    private int computeTypeHashCode() {
        // Summed the way Map.hashCode sums its entries, but over the type hash codes, to agree with equalsType
        int typeParametersHash = 0;
        for (Map.Entry<String, Argument<?>> entry : typeParameters.entrySet()) {
            typeParametersHash += entry.getKey().hashCode() ^ entry.getValue().typeHashCode();
        }
        return 31 * (31 + Objects.hashCode(type)) + typeParametersHash;
    }

    /**
     * Compares type variables by their types at every depth, so that a type argument compiled to a
     * {@link WildcardArgument} has the same type as a plain argument of the type the wildcard is bounded by, as
     * it had before the bounds were kept: {@code Map<String, ? extends Object>}, which is what a Kotlin
     * {@code Map<String, Any>} compiles to, has the type of {@code Map<String, Object>}.
     *
     * @param typeParameters The type variables of this argument
     * @param other          The type variables of the other argument
     * @return Whether they have the same types
     */
    private static boolean equalsTypeVariables(Map<String, Argument<?>> typeParameters, Map<String, Argument<?>> other) {
        if (typeParameters == other) {
            return true;
        }
        int size = typeParameters.size();
        if (size != other.size()) {
            return false;
        }
        if (size == 0) {
            return true;
        }
        for (Map.Entry<String, Argument<?>> entry : typeParameters.entrySet()) {
            Argument<?> otherTypeParameter = other.get(entry.getKey());
            if (otherTypeParameter == null || !entry.getValue().equalsType(otherTypeParameter)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int result = 31 + Objects.hashCode(type);
        result = 31 * result + Objects.hashCode(getName());
        result = 31 * result + typeParameters.hashCode();
        return result;
    }

    private static Map<String, Argument<?>> initializeTypeParameters(Argument<?> @Nullable [] genericTypes) {
        if (genericTypes == null || genericTypes.length == 0) {
            return Collections.emptyMap();
        }
        if (genericTypes.length == 1) {
            Argument<?> genericType = genericTypes[0];
            String genericTypeName = genericType.getName();
            if (genericTypeName != null) {
                return Collections.singletonMap(genericTypeName, genericType);
            }
            return Collections.emptyMap();
        }
        Map<String, Argument<?>> typeParameters = LinkedHashMap.newLinkedHashMap(genericTypes.length);
        for (Argument<?> genericType : genericTypes) {
            String genericTypeName = genericType.getName();
            //noinspection ConstantValue
            if (genericTypeName != null) {
                typeParameters.put(genericTypeName, genericType);
            }
        }
        return typeParameters;
    }

    @Override
    public Argument<T> asArgument() {
        return this;
    }
}
