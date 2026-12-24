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
package io.micronaut.typescript.annotation.processing.test.fixture;

import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Implements the methods of a repository: it keeps what it is given, and returns pages of it.
 */
@Singleton
public class PagingInterceptor implements MethodInterceptor<Object, Object> {
    private final List<Object> kept = new ArrayList<>();

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return switch (context.getMethodName()) {
            case "save" -> {
                kept.add(context.getParameterValues()[0]);
                yield null;
            }
            case "page" -> new Slice<>(kept, 1);
            case "laterPage" -> CompletableFuture.supplyAsync(() -> new Slice<>(kept, 2));
            case "pages", "javaPages" -> List.of(new Slice<>(kept, 3));
            case "laterPages" -> CompletableFuture.supplyAsync(() -> List.of(new Slice<>(kept, 4)));
            case "findAll" -> context.getParameterValues().length == 0 ? CompletableFuture.completedFuture(List.copyOf(kept))
                : CompletableFuture.supplyAsync(() -> new Slice<>(kept, (Integer) context.getParameterValues()[0]));
            case "monoPage" -> Mono.fromSupplier(() -> new Slice<>(kept, 5)).subscribeOn(Schedulers.boundedElastic());
            case "fluxPages" -> Flux.range(6, 2).map(number -> new Slice<>(kept, number));
            case "monoPages" -> Mono.just(List.of(new Slice<>(kept, 8)));
            case "monoBook" -> Mono.just(kept.get(0));
            default -> CompletableFuture.completedFuture(null);
        };
    }
}
