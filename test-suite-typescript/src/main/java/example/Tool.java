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
package example;

/**
 * What the main.ts of this suite runs where it is started as a command-line tool: a bean written in TypeScript,
 * which main.ts asks its context for by this type, since it imports no module of the application.
 */
public interface Tool {

    /**
     * @param name The argument of the command line that follows the name of the tool
     * @return The status the process ends with, or a stage of it: a method of TypeScript that is {@code async}
     *     returns a promise, which is a stage to Java
     */
    Object run(String name);
}
