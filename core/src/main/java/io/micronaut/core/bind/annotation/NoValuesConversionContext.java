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
package io.micronaut.core.bind.annotation;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationSource;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionError;
import io.micronaut.core.type.Argument;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.nio.charset.Charset;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The context of a conversion from a source which has no values, so that it is no error if no converter accepts
 * them. Everything else is left to the original context, including what the interfaces have a default for, as it can
 * answer differently, such as a child context which also finds the annotations of its parent.
 *
 * @param delegate The original context
 * @param <T>      The argument type
 */
record NoValuesConversionContext<T>(ArgumentConversionContext<T> delegate) implements ArgumentConversionContext<T> {

    @Override
    public Argument<T> getArgument() {
        return delegate.getArgument();
    }

    @Override
    public Argument[] getTypeParameters() {
        return delegate.getTypeParameters();
    }

    @Override
    public Map<String, Argument<?>> getTypeVariables() {
        return delegate.getTypeVariables();
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return delegate.getAnnotationMetadata();
    }

    @Override
    public Locale getLocale() {
        return delegate.getLocale();
    }

    @Override
    public Charset getCharset() {
        return delegate.getCharset();
    }

    @Override
    public void reject(Exception exception) {
        delegate.reject(exception);
    }

    @Override
    public void reject(Object value, Exception exception) {
        delegate.reject(value, exception);
    }

    @Override
    public Iterator<ConversionError> iterator() {
        return delegate.iterator();
    }

    @Override
    public Optional<ConversionError> getLastError() {
        return delegate.getLastError();
    }

    @Override
    public boolean hasErrors() {
        return delegate.hasErrors();
    }

    @Override
    public <U> ArgumentConversionContext<U> with(Argument<U> argument) {
        return delegate.with(argument);
    }

    @Override
    public ArgumentConversionContext<T> with(AnnotationMetadata annotationMetadata) {
        return delegate.with(annotationMetadata);
    }

    @Override
    public Optional<Argument<?>> getFirstTypeVariable() {
        return delegate.getFirstTypeVariable();
    }

    @Override
    public Optional<Argument<?>> getTypeVariable(String name) {
        return delegate.getTypeVariable(name);
    }

    @Override
    @Nullable
    public <A extends Annotation> A synthesize(Class<A> annotationClass) {
        return delegate.synthesize(annotationClass);
    }

    @Override
    @Nullable
    public <A extends Annotation> A synthesizeDeclared(Class<A> annotationClass) {
        return delegate.synthesizeDeclared(annotationClass);
    }

    @Override
    @Nullable
    public <A extends Annotation> A synthesize(Class<A> annotationClass, String sourceAnnotation) {
        return delegate.synthesize(annotationClass, sourceAnnotation);
    }

    @Override
    @Nullable
    public <A extends Annotation> A synthesizeDeclared(Class<A> annotationClass, String sourceAnnotation) {
        return delegate.synthesizeDeclared(annotationClass, sourceAnnotation);
    }

    @Override
    public Annotation[] synthesizeAll() {
        return delegate.synthesizeAll();
    }

    @Override
    public Annotation[] synthesizeDeclared() {
        return delegate.synthesizeDeclared();
    }

    @Override
    public <A extends Annotation> A[] synthesizeAnnotationsByType(Class<A> annotationClass) {
        return delegate.synthesizeAnnotationsByType(annotationClass);
    }

    @Override
    public <A extends Annotation> A[] synthesizeDeclaredAnnotationsByType(Class<A> annotationClass) {
        return delegate.synthesizeDeclaredAnnotationsByType(annotationClass);
    }

    @Override
    public <A extends Annotation> Optional<AnnotationValue<A>> findAnnotation(String annotation) {
        return delegate.findAnnotation(annotation);
    }

    @Override
    public <A extends Annotation> Optional<AnnotationValue<A>> findAnnotation(Class<A> annotation) {
        return delegate.findAnnotation(annotation);
    }

    @Override
    public <A extends Annotation> Optional<AnnotationValue<A>> findDeclaredAnnotation(String annotation) {
        return delegate.findDeclaredAnnotation(annotation);
    }

    @Override
    public <A extends Annotation> Optional<AnnotationValue<A>> findDeclaredAnnotation(Class<A> annotation) {
        return delegate.findDeclaredAnnotation(annotation);
    }

    @Override
    @Nullable
    public <A extends Annotation> AnnotationValue<A> getAnnotation(String annotation) {
        return delegate.getAnnotation(annotation);
    }

    @Override
    @Nullable
    public <A extends Annotation> AnnotationValue<A> getAnnotation(Class<A> annotation) {
        return delegate.getAnnotation(annotation);
    }

    @Override
    @Nullable
    public <A extends Annotation> AnnotationValue<A> getDeclaredAnnotation(String annotation) {
        return delegate.getDeclaredAnnotation(annotation);
    }

    @Override
    @Nullable
    public <A extends Annotation> AnnotationValue<A> getDeclaredAnnotation(Class<A> annotation) {
        return delegate.getDeclaredAnnotation(annotation);
    }

    @Override
    public boolean isAnnotationPresent(String annotation) {
        return delegate.isAnnotationPresent(annotation);
    }

    @Override
    public boolean isAnnotationPresent(Class<? extends Annotation> annotation) {
        return delegate.isAnnotationPresent(annotation);
    }

    @Override
    public boolean isDeclaredAnnotationPresent(String annotation) {
        return delegate.isDeclaredAnnotationPresent(annotation);
    }

    @Override
    public boolean isDeclaredAnnotationPresent(Class<? extends Annotation> annotation) {
        return delegate.isDeclaredAnnotationPresent(annotation);
    }

    @Override
    public AnnotationSource getTargetAnnotationMetadata() {
        return delegate.getTargetAnnotationMetadata();
    }
}
