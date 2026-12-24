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

import java.util.function.Function;

/**
 * A stage or a publisher whose value or items hand out data in turn, on its way to JavaScript. It is handed over
 * itself, since Java may be given it back, and the loop that takes it knows what JavaScript is given for a value.
 *
 * @param later The stage, or the publisher of any reactive type
 * @param viewed What a value is to JavaScript
 */
record JsViewedResult(Object later, Function<Object, Object> viewed) {
}
