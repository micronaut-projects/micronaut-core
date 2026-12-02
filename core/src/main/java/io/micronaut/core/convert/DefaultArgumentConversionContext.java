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
package io.micronaut.core.convert;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ObjectUtils;
import org.jspecify.annotations.Nullable;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Default implementation of the {@link ConversionContext} interface.
 *
 * @param <T> type Generic
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
class DefaultArgumentConversionContext<T> implements ArgumentConversionContext<T> {

    private final Argument<T> argument;
    @Nullable
    private final Locale finalLocale;
    @Nullable
    private final Charset finalCharset;
    @Nullable
    private List<ConversionError> conversionErrors;

    /**
     * @param argument     The argument
     * @param finalLocale  The final locale
     * @param finalCharset The final charset
     */
    DefaultArgumentConversionContext(Argument<T> argument, @Nullable Locale finalLocale, @Nullable Charset finalCharset) {
        this.argument = argument;
        this.finalLocale = finalLocale;
        this.finalCharset = finalCharset;
    }

    @Override
    public Locale getLocale() {
        return finalLocale != null ? finalLocale : Locale.getDefault();
    }

    @Override
    public Charset getCharset() {
        return finalCharset != null ? finalCharset : StandardCharsets.UTF_8;
    }

    @Override
    public void reject(Exception exception) {
        if (exception != null) {
            addError(() -> exception);
        }
    }

    @Override
    public void reject(Object value, Exception exception) {
        if (exception != null) {
            addError(new ConversionError() {
                @Override
                public Optional<Object> getOriginalValue() {
                    return value != null ? Optional.of(value) : Optional.empty();
                }

                @Override
                public Exception getCause() {
                    return exception;
                }
            });
        }
    }

    private void addError(ConversionError error) {
        List<ConversionError> errors = conversionErrors;
        if (errors == null) {
            errors = new ArrayList<>(3);
            conversionErrors = errors;
        }
        errors.add(error);
    }

    @Override
    public Optional<ConversionError> getLastError() {
        List<ConversionError> errors = conversionErrors;
        if (errors != null && !errors.isEmpty()) {
            return Optional.of(errors.get(errors.size() - 1));
        }
        return Optional.empty();
    }

    @Override
    public Iterator<ConversionError> iterator() {
        List<ConversionError> errors = conversionErrors;
        if (errors == null) {
            return Collections.emptyIterator();
        }
        return Collections.unmodifiableCollection(errors).iterator();
    }

    @Override
    public Argument<T> getArgument() {
        return argument;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        DefaultArgumentConversionContext<?> that = (DefaultArgumentConversionContext<?>) o;
        return Objects.equals(getArgument(), that.getArgument()) &&
            Objects.equals(getLocale(), that.getLocale()) &&
            Objects.equals(getCharset(), that.getCharset());
    }

    @Override
    public int hashCode() {
        return ObjectUtils.hash(argument, getLocale(), getCharset());
    }

    @Override
    public String toString() {
        return argument.toString();
    }
}
