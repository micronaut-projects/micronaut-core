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
package io.micronaut.http.bind.binders;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.bind.annotation.AbstractArgumentBinder;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionError;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.format.Format;
import io.micronaut.core.convert.value.ConvertibleMultiValues;
import io.micronaut.core.type.Argument;
import io.micronaut.http.BasicHttpAttributes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.bind.ReadableArguments;
import io.micronaut.http.uri.UriMatchInfo;
import io.micronaut.http.uri.UriMatchVariable;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * A binder for binding arguments annotated with @QueryValue.
 *
 * @param <T> The argument type
 * @author James Kleeh
 * @author Andriy Dmytruk
 * @since 2.0.2
 */
public class QueryValueArgumentBinder<T> extends AbstractArgumentBinder<T> implements AnnotatedRequestArgumentBinder<QueryValue, T> {

    // Neither annotation is repeatable: the name lookups skip the repeatable container resolution of the class lookups
    private static final String QUERY_VALUE = QueryValue.class.getName();
    private static final String FORMAT = Format.class.getName();
    private static final Object NOT_RESOLVED = new Object();
    private static final Object NO_INTROSPECTION = new Object();

    private final boolean specific;
    /**
     * Whether the argument of a specific binder is annotated with {@link QueryValue}.
     */
    private final boolean hasQueryValue;
    /**
     * Whether the argument of a specific binder is annotated with {@link Format}.
     */
    private final boolean hasFormat;
    /**
     * Whether the argument of a specific binder is a {@link io.micronaut.core.io.Readable}, which is not bound.
     */
    private final boolean readable;
    /**
     * The introspection of the argument type of a specific binder, resolved on the first POJO binding:
     * {@link #NOT_RESOLVED}, {@link #NO_INTROSPECTION} or the introspection.
     */
    @SuppressWarnings("java:S3077") // holds immutable values: volatile only publishes them
    private volatile Object introspection = NOT_RESOLVED;

    /**
     * Constructor.
     *
     * @param conversionService conversion service
     */
    public QueryValueArgumentBinder(ConversionService conversionService) {
        super(conversionService);
        this.specific = false;
        this.hasQueryValue = false;
        this.hasFormat = false;
        this.readable = false;
    }

    /**
     * Constructor.
     *
     * @param conversionService conversion service
     * @param argument          The argument
     */
    public QueryValueArgumentBinder(ConversionService conversionService, Argument<T> argument) {
        super(conversionService, argument);
        this.specific = true;
        AnnotationMetadata annotationMetadata = argument.getAnnotationMetadata();
        this.hasQueryValue = annotationMetadata.hasAnnotation(QUERY_VALUE);
        this.hasFormat = annotationMetadata.hasAnnotation(FORMAT);
        this.readable = ReadableArguments.isReadable(argument);
    }

    @Override
    public RequestArgumentBinder<T> createSpecific(Argument<T> argument) {
        return new QueryValueArgumentBinder<>(conversionService, argument);
    }

    @Override
    public Class<QueryValue> getAnnotationType() {
        return QueryValue.class;
    }

    /**
     * Binds the argument with {@link QueryValue} annotation to the request
     * (Also binds without annotation if request body is not permitted).
     * <p>
     * It will first try to convert to ConvertibleMultiValues type and if conversion is successful, add the
     * corresponding parameters to the request. (By default the conversion will be successful if the {@link Format}
     * annotation is present and has one of the supported values - see
     * {@link io.micronaut.core.convert.converters.MultiValuesConverterFactory} for specific converters). Otherwise,
     * the uri template will be used to deduce what will be done with the request. For example, simple parameters are
     * converted to {@link String}
     */
    @Override
    public BindingResult<T> bind(ArgumentConversionContext<T> context, HttpRequest<?> source) {
        ConvertibleMultiValues<String> parameters = source.getParameters();
        Argument<T> argument = context.getArgument();
        AnnotationMetadata annotationMetadata = argument.getAnnotationMetadata();

        if (source.getMethod().permitsRequestBody() && !(specific ? hasQueryValue : annotationMetadata.hasAnnotation(QUERY_VALUE))) {
            // During the unmatched check avoid requests that don't allow bodies
            return BindingResult.unsatisfied();
        }
        if (specific ? readable : ReadableArguments.isReadable(argument)) {
            return ReadableArguments.refuse(context);
        }

        BindingResult<T> bindSimpleResult = bindSimple(context, source, annotationMetadata, parameters, argument);
        if (bindSimpleResult.isSatisfied()) {
            return bindSimpleResult;
        }
        return bindPojo(context, parameters, argument);
    }

    private BindingResult<T> bindSimple(ArgumentConversionContext<T> context,
                                        HttpRequest<?> source,
                                        AnnotationMetadata annotationMetadata,
                                        ConvertibleMultiValues<String> parameters,
                                        Argument<T> argument) {
        // First try converting from the ConvertibleMultiValues type and if conversion is successful, return it.
        // Otherwise, use the given uri template to deduce what to do with the variable
        Optional<T> multiValueConversion;
        if (specific ? hasFormat : annotationMetadata.hasAnnotation(FORMAT)) {
            Argument<?> readableProperty = findReadableProperty(argument);
            if (readableProperty != null) {
                context.reject(ReadableArguments.error(readableProperty));
                return propagateConversionError(context.getLastError());
            }
            multiValueConversion = conversionService.convert(parameters, context);
        } else {
            multiValueConversion = Optional.empty();
        }

        if (multiValueConversion.isPresent()) {
            return () -> multiValueConversion;
        }


        // If we need to bind all request params to command object
        // checks if the variable is defined with modifier char *, e.g. ?pojo*
        String parameterName = resolvedParameterName(argument);
        UriMatchInfo uriMatchInfo = BasicHttpAttributes.getRouteMatchInfo(source).orElse(null);
        UriMatchVariable uriMatchVariable = uriMatchInfo != null ? uriMatchInfo.getVariableMap().get(parameterName) : null;
        boolean bindAll = uriMatchVariable != null && uriMatchVariable.isExploded();

        if (bindAll) {
            Object value;
            // Only maps and POJOs will "bindAll", lists work like normal
            if (Iterable.class.isAssignableFrom(argument.getType())) {
                value = doResolve(context, parameters);
                if (value == null) {
                    value = Collections.emptyList();
                }
            } else {
                value = parameters.asMap();
            }
            return doConvert(value, context);
        }
        return doBind(context, parameters, BindingResult.unsatisfied());
    }

    private BindingResult<T> bindPojo(ArgumentConversionContext<T> context,
                                      ConvertibleMultiValues<String> parameters,
                                      Argument<T> argument) {
        Optional<BeanIntrospection<T>> introspectionOpt = findIntrospection(argument);
        if (introspectionOpt.isEmpty()) {
            // If bindPojo couldn't bind, propagate error from bindSimple if exists
            if (context.hasErrors()) {
                Optional<ConversionError> error = context.getLastError();
                return propagateConversionError(error);
            }
            return BindingResult.unsatisfied();
        }

        BeanIntrospection<T> introspection = introspectionOpt.get();
        BeanIntrospection.Builder<T> introspectionBuilder = introspection.builder();
        Argument<?>[] builderArguments = introspectionBuilder.getBuilderArguments();
        boolean hasAnyValue = false;

        for (int index = 0; index < builderArguments.length; index++) {
            Argument<?> builderArg = builderArguments[index];
            if (ReadableArguments.isReadable(builderArg)) {
                context.reject(ReadableArguments.error(builderArg));
                return propagateConversionError(context.getLastError());
            }
            String propertyName = builderArg.getAnnotationMetadata().stringValue(Introspected.Property.class, AnnotationMetadata.VALUE_MEMBER).orElse(builderArg.getName());
            List<String> values = parameters.getAll(propertyName);
            if (values.isEmpty() && !propertyName.equals(builderArg.getName())) {
                values = parameters.getAll(builderArg.getName());
            }
            boolean hasNoValue = values.isEmpty();
            @Nullable String defaultValue = hasNoValue ? builderArg
                .getAnnotationMetadata()
                .stringValue(Bindable.class, "defaultValue").orElse(null) : null;

            if (!hasNoValue || defaultValue != null) {
                hasAnyValue = true;
            }

            ArgumentConversionContext<?> conversionContext = context.with(builderArg);
            Optional<?> converted = hasNoValue ? conversionService.convert(defaultValue, conversionContext) : conversionService.convert(values, conversionContext);
            if (converted.isPresent()) {
                try {
                    @SuppressWarnings({"unchecked"})
                    Argument<Object> rawArg = (Argument<Object>) builderArg;
                    introspectionBuilder.with(index, rawArg, converted.get());
                } catch (Exception e) {
                    context.reject(builderArg, e);
                    return propagateConversionError(context.getLastError());
                }
            } else if (conversionContext.hasErrors()) {
                ConversionError conversionError = conversionContext.getLastError().orElse(null);
                if (conversionError != null) {
                    Exception cause = conversionError.getCause();
                    context.reject(builderArg, cause);
                    return propagateConversionError(context.getLastError());
                }
            }
        }

        if (!hasAnyValue) {
            // Nothing was supplied for the bean, don't instantiate an empty one
            return nullResult(argument);
        }

        try {
            T instance = introspectionBuilder.build();

            if (instance == null) {
                return nullResult(argument);
            }

            return () -> Optional.of(instance);
        } catch (Exception e) {
            return BindingResult.unsatisfied();
        }
    }

    private BindingResult<T> nullResult(Argument<T> argument) {
        if (argument.isNullable()) {
            return BindingResult.empty();
        }
        return BindingResult.unsatisfied();
    }

    private BindingResult<T> propagateConversionError(Optional<ConversionError> conversionError) {
        return new BindingResult<T>() {
            @Override
            public Optional<T> getValue() {
                return Optional.empty();
            }

            @Override
            public List<ConversionError> getConversionErrors() {
                return conversionError.map(List::of).orElseGet(List::of);
            }
        };
    }

    @Override
    protected String getParameterName(Argument<T> argument) {
        return argument.getAnnotationMetadata().stringValue(QueryValue.class).orElse(argument.getName());
    }

    /**
     * The {@link io.micronaut.core.io.Readable} that the conversion of the parameters to a bean would set.
     */
    private @Nullable Argument<?> findReadableProperty(Argument<T> argument) {
        BeanIntrospection<T> bean = findIntrospection(argument).orElse(null);
        if (bean == null) {
            return null;
        }
        for (Argument<?> constructorArgument : bean.getConstructorArguments()) {
            if (ReadableArguments.isReadable(constructorArgument)) {
                return constructorArgument;
            }
        }
        for (BeanProperty<T, Object> property : bean.getBeanProperties()) {
            if (!property.isReadOnly() && ReadableArguments.isReadable(property.asArgument())) {
                return property.asArgument();
            }
        }
        return null;
    }

    /**
     * Finds the introspection of the argument type. A specific binder looks it up once: the introspections do not
     * change, and the lookup is most of the cost of binding a missing simple value.
     *
     * @param argument The argument
     * @return The introspection
     */
    @SuppressWarnings("unchecked")
    private Optional<BeanIntrospection<T>> findIntrospection(Argument<T> argument) {
        if (!specific) {
            return BeanIntrospector.SHARED.findIntrospection(argument.getType());
        }
        Object resolved = introspection;
        if (resolved == NOT_RESOLVED) {
            Optional<BeanIntrospection<T>> found = BeanIntrospector.SHARED.findIntrospection(argument.getType());
            resolved = found.isPresent() ? found.get() : NO_INTROSPECTION;
            introspection = resolved;
        }
        return resolved == NO_INTROSPECTION ? Optional.empty() : Optional.of((BeanIntrospection<T>) resolved);
    }

}
