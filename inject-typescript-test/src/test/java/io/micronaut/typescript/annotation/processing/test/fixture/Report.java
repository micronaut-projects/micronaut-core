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

import io.micronaut.context.BeanContext;
import io.micronaut.http.annotation.Get;
import jakarta.inject.Inject;

import java.util.List;

/**
 * A Java class for a class written in TypeScript to extend: a method to override, a method that calls the ones a
 * subclass writes, a method Micronaut injects, a route, and a static method.
 *
 * @param <T> What a line of the report is about
 */
public abstract class Report<T> {

    @Inject
    protected BeanContext injected;

    private final String author;
    private final int edition;
    private boolean running;

    protected Report() {
        this("nobody");
    }

    public Report(String author) {
        this(author, 1);
    }

    protected Report(String author, int edition) {
        this.author = author;
        this.edition = edition;
    }

    public boolean fieldInjected() {
        return injected != null;
    }

    public T first() {
        return lines().get(0);
    }

    protected String footer() {
        return "edition " + edition;
    }

    public String title() {
        return "Report by " + author;
    }

    public String render() {
        return title() + ": " + String.join(", ", lines().stream().map(this::line).toList());
    }

    @Get("/report/running")
    public boolean running() {
        return running;
    }

    /**
     * @param separator What goes between the parts
     * @param parts The parts, as many as the caller gives
     * @return The parts, joined
     */
    public String joined(String separator, String... parts) {
        return parts.length + ": " + String.join(separator, parts);
    }

    /**
     * @param single One part
     * @return The part alone, which the overload of fewer parameters says
     */
    public String joined(String single) {
        return "one: " + single;
    }

    @Inject
    public void context(BeanContext context) {
        this.running = context.isRunning();
    }

    protected String line(T item) {
        return "- " + item;
    }

    public abstract List<T> lines();

    public static String kind() {
        return "report";
    }
}
