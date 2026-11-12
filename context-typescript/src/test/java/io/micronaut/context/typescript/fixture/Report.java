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
package io.micronaut.context.typescript.fixture;

/**
 * A Java class for a class written in JavaScript to extend: a method to override, a method that calls the ones a
 * subclass writes, and a static method.
 */
public abstract class Report {

    private final String author;

    protected Report() {
        this("nobody");
    }

    public Report(String author) {
        this.author = author;
    }

    public String title() {
        return "Report by " + author;
    }

    public String render() {
        return title() + ": " + body();
    }

    protected abstract String body();

    public static String kind() {
        return "report";
    }
}
