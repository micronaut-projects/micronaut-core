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
package io.micronaut.context.typescript;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import io.micronaut.http.server.exceptions.response.Error;
import io.micronaut.http.server.exceptions.response.ErrorContext;
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Answers a request whose data a schema of TypeScript refused with the status 400 and what the schema found, as the
 * server answers one that Jakarta Validation refused.
 */
@Singleton
@Produces
@Requires(classes = {ExceptionHandler.class, ErrorResponseProcessor.class})
@Internal
final class SchemaValidationExceptionHandler implements ExceptionHandler<SchemaValidationException, HttpResponse<?>> {

    private final ErrorResponseProcessor<?> responseProcessor;

    SchemaValidationExceptionHandler(ErrorResponseProcessor<?> responseProcessor) {
        this.responseProcessor = responseProcessor;
    }

    @Override
    public HttpResponse<?> handle(HttpRequest request, SchemaValidationException exception) {
        List<Error> errors = new ArrayList<>();
        for (SchemaValidationException.Issue issue : exception.getIssues()) {
            errors.add(new Error() {
                @Override
                public Optional<String> getPath() {
                    return issue.path().isEmpty() ? Optional.empty() : Optional.of(issue.path());
                }

                @Override
                public String getMessage() {
                    return issue.toString();
                }
            });
        }
        return responseProcessor.processResponse(ErrorContext.builder(request).cause(exception).errors(errors).build(), HttpResponse.badRequest());
    }
}
