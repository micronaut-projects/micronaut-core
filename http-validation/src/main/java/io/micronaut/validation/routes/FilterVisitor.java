/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.validation.routes;

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.propagation.MutablePropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.PathVariables;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.CookieValue;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Part;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.body.AsyncRequestBody;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.form.FileUpload;
import io.micronaut.http.form.FormData;
import io.micronaut.http.form.FormPart;
import io.micronaut.http.form.FormParts;
import io.micronaut.http.multipart.CompletedPart;
import io.micronaut.http.multipart.PartData;
import io.micronaut.http.multipart.StreamingFileUpload;
import io.micronaut.http.server.annotation.PreMatching;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.utils.DeclaredAsyncTypes;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.web.router.RouteInfo;
import io.micronaut.web.router.RouteMatch;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Visitor that checks validity of {@link ServerFilter} and {@link ClientFilter} classes.
 */
public final class FilterVisitor implements TypeElementVisitor<Object, Object> {
    private static final Set<Class<?>> PERMITTED_CLASSES = Set.of(
        void.class,
        HttpRequest.class,
        MutableHttpRequest.class,
        HttpResponse.class,
        MutableHttpResponse.class,
        FilterContinuation.class,
        Optional.class,
        Throwable.class,
        MutablePropagatedContext.class,
        RouteMatch.class,
        RouteInfo.class
    );
    /**
     * The types that read the body of a server request, which a request filter method of a
     * {@link ServerFilter} can declare, as a controller method can.
     */
    private static final Set<Class<?>> SERVER_REQUEST_BODY_CLASSES = Set.of(
        AsyncRequestBody.class,
        FormData.class,
        FormParts.class,
        FormPart.class,
        FileUpload.class
    );
    /**
     * The types of a {@link Part} that are read while the arguments of the route are fulfilled,
     * after the filters ran: a filter method that declares one would wait for a part that is
     * never read.
     */
    private static final Set<Class<?>> ROUTE_PART_CLASSES = Set.of(
        CompletedPart.class,
        StreamingFileUpload.class,
        PartData.class,
        Publisher.class
    );
    private static final Set<String> PERMITTED_BINDING_ANNOTATIONS = Set.of(
        Body.class.getName(),
        Header.class.getName(),
        QueryValue.class.getName(),
        CookieValue.class.getName()
    );

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(
            ServerFilter.class.getName(),
            ClientFilter.class.getName(),
            RequestFilter.class.getName(),
            ResponseFilter.class.getName()
        );
    }

    @Override
    public TypeElementQuery query() {
        return TypeElementQuery.onlyMethods();
    }

    @Override
    public void visitMethod(MethodElement element, VisitorContext context) {
        AnnotationValue<RequestFilter> requestFilterAnnotation = element.getAnnotation(RequestFilter.class);
        AnnotationValue<ResponseFilter> responseFilterAnnotation = element.getAnnotation(ResponseFilter.class);
        if (requestFilterAnnotation == null && responseFilterAnnotation == null) {
            return;
        }

        if (!element.getDeclaringType().isAnnotationPresent(ServerFilter.class) &&
            !element.getDeclaringType().isAnnotationPresent(ClientFilter.class)) {

            context.fail("Filter method must be declared on a @ServerFilter or @ClientFilter bean", element);
            return;
        }

        try {
            ParameterElement[] parameters = element.getParameters();
            boolean isResponseFilter = responseFilterAnnotation != null;
            ParameterElement continuationCreator = null;
            for (ParameterElement parameter : parameters) {
                ClassElement parameterType = parameter.getGenericType();
                boolean serverRequestFilter = !isResponseFilter && element.getDeclaringType().isAnnotationPresent(ServerFilter.class);
                if (parameter.hasStereotype(Bindable.class)) {
                    String annotationName = parameter.getAnnotationNameByStereotype(Bindable.class).orElse(null);
                    if (Part.class.getName().equals(annotationName)) {
                        if (!serverRequestFilter) {
                            context.fail("@Part can only be bound in a request filter method of a @ServerFilter", parameter);
                            return;
                        }
                        ClassElement routePartType = findRoutePartType(parameterType);
                        if (routePartType != null) {
                            context.fail("A @Part of type " + routePartType.getName() + " cannot be bound in a filter method: it is read with the arguments of the route, after the filters. To read a part of the form in a filter, use "
                                + FileUpload.class.getName() + ", " + FormPart.class.getName() + " or " + FormData.class.getName(), parameter);
                            return;
                        }
                        continue;
                    }
                    if (!PERMITTED_BINDING_ANNOTATIONS.contains(annotationName)) {
                        context.fail("Unsupported binding annotation on filter method: " + annotationName, parameter);
                        return;
                    } else if (Body.class.getName().equals(annotationName) && isResponseFilter) {
                        context.fail("Cannot bind @Body for response filter method", parameter);
                        return;
                    } else if (Body.class.getName().equals(annotationName) && !isPermittedRawType(context, parameterType)) {
                        context.fail("The @Body to a filter method can only be a raw type (byte[], String, ByteBuffer etc.)", parameter);
                        return;
                    }
                    continue;
                }
                if (isServerRequestBodyType(parameterType)) {
                    if (!serverRequestFilter) {
                        context.fail("The body of the request (" + parameterType.getName() + ") can only be bound in a request filter method of a @ServerFilter", parameter);
                        return;
                    }
                    continue;
                }
                if (parameterType.getName().equals(PathVariables.class.getName())) {
                    if (!element.getDeclaringType().isAnnotationPresent(ServerFilter.class)) {
                        context.fail("The path variables of the route (" + parameterType.getName() + ") can only be bound in a filter method of a @ServerFilter", parameter);
                        return;
                    }
                    if (element.hasAnnotation(PreMatching.class)) {
                        context.fail("A @PreMatching filter method runs before the request is routed and cannot bind the path variables of the route (" + parameterType.getName() + ")", parameter);
                        return;
                    }
                    continue;
                }
                if (isInvalidType(context, parameter, parameterType, "Unsupported filter method parameter type")) {
                    return;
                }
                if (parameterType.isAssignable(HttpResponse.class)) {
                    if (!isResponseFilter) {
                        context.fail("Filter is called before the response is known, can't have a response argument", parameter);
                        return;
                    }
                } else if (parameterType.isAssignable(Throwable.class)) {
                    if (!isResponseFilter) {
                        context.fail("Request filters cannot handle exceptions", parameter);
                        return;
                    }
                } else if (parameterType.isAssignable(FilterContinuation.class)) {
                    if (isResponseFilter) {
                        context.fail("Response filters cannot use filter continuations", parameter);
                        return;
                    }

                    if (continuationCreator != null) {
                        context.fail("Only one continuation per filter is allowed", parameter);
                        return;
                    }
                    continuationCreator = parameter;
                    ClassElement continuationWrapper = parameterType.getFirstTypeArgument().orElse(null);
                    if (continuationWrapper != null && continuationWrapper.isAssignable(CompletionStage.class)
                        && !continuationWrapper.getName().equals(CompletionStage.class.getName())
                        && !continuationWrapper.getName().equals(CompletableFuture.class.getName())) {
                        // the continuation yields a CompletableFuture
                        context.fail("Unsupported continuation type: " + continuationWrapper.getName() + ", declare it as CompletionStage or CompletableFuture", parameter);
                        return;
                    }
                    ClassElement continuationReturnType = resolveType(parameterType.getFirstTypeArgument().orElse(ClassElement.of(Object.class)));
                    if (!continuationReturnType.isAssignable(HttpResponse.class) && !continuationReturnType.isAssignable(MutableHttpResponse.class)) {
                        context.fail("Unsupported continuation type: " + continuationReturnType.getName(), parameter);
                        return;
                    }
                }
            }
            ClassElement genericReturnType = element.getGenericReturnType();
            // a method can return a type that a module declares to be asynchronous, but neither a
            // continuation nor another parameter can have one
            boolean returnsAsync = isAsyncWrapper(genericReturnType) || DeclaredAsyncTypes.contains(genericReturnType);
            ClassElement returnType = returnsAsync
                ? genericReturnType.getFirstTypeArgument().orElse(genericReturnType)
                : resolveType(genericReturnType);
            // a publisher, completion stage or execution flow of Void delays the filter until it
            // completes, and is otherwise treated as a void method
            boolean returnsVoid = returnType.isVoid()
                || (returnsAsync && returnType.getName().equals(Void.class.getName()));
            if (continuationCreator != null && returnsVoid) {
                ClassElement continuationType = continuationCreator.getGenericType().getFirstTypeArgument().orElse(null);
                if (continuationType != null && isResultWrapper(continuationType)) {
                    // the filter result is the response: a void method would complete the filter
                    // before the downstream produced it, the same check as at runtime
                    String simpleName = continuationType.getSimpleName();
                    context.fail("A filter method with a FilterContinuation<" + simpleName + "<HttpResponse<?>>> must return the response, e.g. as "
                        + simpleName + "<HttpResponse<?>>: a void method completes before the downstream produced the response", element);
                    return;
                }
            }
            if (!returnsVoid) {
                if (isInvalidType(context, element, returnType, "Unsupported filter return type")) {
                    return;
                }
                if (isResponseFilter) {
                    if (!returnType.isAssignable(HttpResponse.class)) {
                        context.fail("Unsupported filter return type: " + returnType.getName(), element);
                    }
                } else {
                    if (continuationCreator != null && returnType.isAssignable(HttpRequest.class)) {
                        context.fail("Filter method that accepts a continuation cannot return an HttpRequest", element);
                        return;
                    }
                    if (!returnType.isAssignable(HttpRequest.class) && !returnType.isAssignable(HttpResponse.class)) {
                        context.fail("Unsupported filter return type: " + returnType.getName(), element);
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            context.fail(Objects.requireNonNullElse(e.getMessage(), "Illegal argument"), element);
        }
    }

    /**
     * @param parameterType The type of a parameter
     * @return Whether it reads the body of a server request: one of the types, or a {@code List}
     * or {@code Optional} of one
     */
    private static boolean isServerRequestBodyType(ClassElement parameterType) {
        ClassElement type = parameterType;
        if (type.isAssignable(List.class) || type.isOptional()) {
            type = type.getFirstTypeArgument().orElse(type);
        }
        String name = type.getName();
        return SERVER_REQUEST_BODY_CLASSES.stream().anyMatch(c -> c.getName().equals(name));
    }

    /**
     * @param parameterType The type of a {@link Part} parameter
     * @return The type that is only read with the arguments of the route, which is the type of
     * the parameter or of the elements of its {@code List} or {@code Optional}, or {@code null}
     */
    private static @Nullable ClassElement findRoutePartType(ClassElement parameterType) {
        ClassElement type = parameterType;
        if (type.isAssignable(List.class) || type.isOptional()) {
            type = type.getFirstTypeArgument().orElse(type);
        }
        for (Class<?> c : ROUTE_PART_CLASSES) {
            if (type.isAssignable(c)) {
                return type;
            }
        }
        return null;
    }

    /**
     * The filter binder buffers the body into a {@code byte[]}, a {@link ByteBuffer} or a
     * {@link String}, so the parameter must be one of those or one of their supertypes.
     *
     * @param context       The visitor context
     * @param parameterType The type of the {@code @Body} parameter
     * @return Whether the filter binder can bind the body to the parameter
     */
    private static boolean isPermittedRawType(VisitorContext context, ClassElement parameterType) {
        if (parameterType instanceof GenericPlaceholderElement placeholder) {
            // the type argument is only known to the subclass, the binder checks it at runtime
            parameterType = placeholder.getResolved().orElseGet(() -> placeholder.getBounds().get(0));
        }
        if (parameterType.isArray()) {
            return parameterType.isPrimitive() && parameterType.getName().equals("byte");
        }
        String name = parameterType.getName();
        return isAssignableTo(context, String.class, name) || isAssignableTo(context, ByteBuffer.class, name);
    }

    private static boolean isAssignableTo(VisitorContext context, Class<?> bodyType, String parameterTypeName) {
        return context.getClassElement(bodyType).map(e -> e.isAssignable(parameterTypeName)).orElse(false);
    }

   private static ClassElement resolveType(ClassElement returnType) {
        if (isAsyncWrapper(returnType) || returnType.isOptional()) {
            returnType = returnType.getFirstTypeArgument().orElse(returnType);
        }
        return returnType;
    }

    /**
     * @param type The type a continuation produces
     * @return Whether it produces the response later, and must be returned by the filter method
     * (an {@link ExecutionFlow} or a {@link CompletionStage}; a reactive continuation is
     * subscribed to by the method)
     */
    private static boolean isResultWrapper(ClassElement type) {
        return type.isAssignable(CompletionStage.class) || type.isAssignable(ExecutionFlow.class);
    }

    private static boolean isAsyncWrapper(ClassElement type) {
        return type.isAssignable(Publisher.class) || type.isAssignable(CompletionStage.class) || type.isAssignable(ExecutionFlow.class);
    }

    private static boolean isInvalidType(VisitorContext context, Element parameter, ClassElement parameterType, String message) {
        if (isAsyncWrapper(parameterType)) {
            parameterType = parameterType.getFirstTypeArgument().orElse(parameterType);
        }
        boolean valid = PERMITTED_CLASSES.stream().anyMatch(parameterType::isAssignable);
        if (!valid) {
            context.fail(message + ": " + parameterType.getName(), parameter);
            return true;
        }
        return false;
    }

}
