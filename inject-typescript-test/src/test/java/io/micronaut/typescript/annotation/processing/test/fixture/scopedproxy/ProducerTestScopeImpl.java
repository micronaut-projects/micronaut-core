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
package io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy;

import io.micronaut.context.scope.AbstractConcurrentCustomScope;
import io.micronaut.context.scope.CreatedBean;
import io.micronaut.inject.BeanIdentifier;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The scope of {@link ProducerTestScope}, which a specification registers: it keeps a bean for as long as the context.
 */
public final class ProducerTestScopeImpl extends AbstractConcurrentCustomScope<ProducerTestScope> {
    private final Map<BeanIdentifier, CreatedBean<?>> beans = new ConcurrentHashMap<>();

    public ProducerTestScopeImpl() {
        super(ProducerTestScope.class);
    }

    @Override
    public boolean isRunning() {
        return true;
    }

    @Override
    protected Map<BeanIdentifier, CreatedBean<?>> getScopeMap(boolean forCreation) {
        return beans;
    }

    @Override
    public void close() {
        destroyScope(beans);
    }
}
