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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * What tells JavaScript where it runs: a {@code process} with the environment of the JVM, or the variables of it
 * that the configuration names, and the few facts of it that are true here, and {@code self}, {@code navigator.userAgent} and {@code reportError} of the web. It is no
 * process of Node.js: there is no {@code argv}, no {@code exit}, no {@code nextTick}, no standard streams and no
 * {@code versions.node}, so that code which asks whether it runs on Node.js is told that it does not. The script
 * {@link JsScript#PROCESS} defines them with what this class hands it.
 */
@Internal
final class JsProcess {

    private JsProcess() {
    }

    /**
     * @param names The names of the variables that are handed out, or null for all of them
     * @return The variables of the environment of the JVM, each name followed by its value
     */
    static String[] environment(@Nullable Collection<String> names) {
        if (names != null) {
            // asked for by its name, which finds a variable of Windows however its name is written there
            return named(names, System::getenv);
        }
        List<String> pairs = new ArrayList<>();
        for (Map.Entry<String, String> variable : System.getenv().entrySet()) {
            pairs.add(variable.getKey());
            pairs.add(variable.getValue());
        }
        return pairs.toArray(String[]::new);
    }

    /**
     * @param names The names of the variables that are handed out
     * @param environment Gives the value of a variable, or null where the environment has none of the name
     * @return The variables that are there, each name followed by its value
     */
    static String[] named(Collection<String> names, Function<String, @Nullable String> environment) {
        List<String> pairs = new ArrayList<>();
        for (String name : names) {
            String value = environment.apply(name);
            if (value != null) {
                pairs.add(name);
                pairs.add(value);
            }
        }
        return pairs.toArray(String[]::new);
    }

    /**
     * @return The operating system as {@code process.platform} of Node.js names it
     */
    static String platform() {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.startsWith("mac") || name.startsWith("darwin")) {
            return "darwin";
        }
        if (name.startsWith("windows")) {
            return "win32";
        }
        if (name.startsWith("sunos") || name.startsWith("solaris")) {
            return "sunos";
        }
        return name.replace(" ", "");
    }

    /**
     * @return The architecture of the processor as {@code process.arch} of Node.js names it
     */
    static String arch() {
        String name = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return switch (name) {
            case "amd64", "x86_64" -> "x64";
            case "aarch64" -> "arm64";
            case "x86", "i386", "i486", "i586", "i686" -> "ia32";
            default -> name;
        };
    }
}
