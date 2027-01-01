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

import io.micronaut.core.annotation.Blocking;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;

import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A Java object that calls what it is given between a begin and an end, as one that runs transactions does.
 */
public class Till {

    private final List<String> log = new CopyOnWriteArrayList<>();

    @Blocking
    public <R> R within(Work<R> work) throws Exception {
        log.add("begin");
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Open()).propagate()) {
            R result = work.run(this);
            log.add("commit");
            return result;
        } catch (Exception e) {
            log.add("rollback");
            throw e;
        }
    }

    @Blocking
    public String started(Supplier<CompletionStage<String>> work) {
        CompletionStage<String> started = work.get();
        log.add("started");
        return started.toCompletableFuture().join();
    }

    public Object made(Maker maker) {
        return maker.make();
    }

    @Blocking
    public void each(Consumer<String> consumer) {
        consumer.accept("a");
        consumer.accept("b");
        log.add("end");
    }

    @Blocking
    public String later() {
        return state();
    }

    @Blocking
    public String order(Paged by) {
        return "paged " + by.page();
    }

    @Blocking
    public String order(Sorted by) {
        return "sorted " + by.property();
    }

    public Sorted sorted() {
        return () -> "name";
    }

    public String state() {
        return PropagatedContext.getOrEmpty().find(Open.class).isPresent() ? "open" : "closed";
    }

    public void add(String entry) {
        log.add(entry);
    }

    public List<String> log() {
        return log;
    }

    /**
     * What runs in between.
     *
     * @param <R> The type of the result
     */
    @FunctionalInterface
    public interface Work<R> {
        R run(Till till) throws Exception;
    }

    /**
     * What makes something with a name.
     */
    public interface Maker {
        Sorted make();
    }

    /**
     * One order.
     */
    public interface Paged {
        int page();
    }

    /**
     * Another order.
     */
    public interface Sorted {
        String property();
    }

    private record Open() implements PropagatedContextElement {
    }
}
