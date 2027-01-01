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

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.typescript.JsClassMapping;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Value;

/**
 * Stands for the mapping the build writes for the class, under the name it gives it. Only what is written about the
 * bean is read, before there is a context: no context has the bean.
 */
@Singleton
@Requires(property = "main.command.mapping")
public final class MainCommandTargetTypeMapping implements JsClassMapping<MainCommand> {

    @Override
    public Class<MainCommand> targetType() {
        return MainCommand.class;
    }

    @Override
    public MainCommand convert(Value value) {
        return new MainCommand();
    }

    @Override
    public boolean isInstance(Value value) {
        return false;
    }
}
