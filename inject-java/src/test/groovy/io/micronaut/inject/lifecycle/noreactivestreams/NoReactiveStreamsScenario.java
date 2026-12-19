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
package io.micronaut.inject.lifecycle.noreactivestreams;

import io.micronaut.context.ApplicationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Runs in a class loader without Reactive Streams, see {@code NoReactiveStreamsSpec}: creates {@link AsyncInitBean}
 * and reports what happened, as plain strings, since nothing else is shared with the loader of the spec.
 */
public final class NoReactiveStreamsScenario {

    private NoReactiveStreamsScenario() {
    }

    /**
     * @return Whether Reactive Streams was found, then the events of the bean when its lookup returned
     */
    public static List<String> run() {
        List<String> report = new ArrayList<>();
        try {
            Class.forName("org.reactivestreams.Publisher", false, NoReactiveStreamsScenario.class.getClassLoader());
            report.add("reactive streams present");
        } catch (ClassNotFoundException e) {
            report.add("reactive streams absent");
        }
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "NoReactiveStreamsSpec"))) {
            report.addAll(context.getBean(AsyncInitBean.class).events);
        }
        return report;
    }
}
