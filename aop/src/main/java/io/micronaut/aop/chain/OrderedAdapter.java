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
package io.micronaut.aop.chain;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;

/**
 * Implemented by the adapter generated for an {@link io.micronaut.aop.Adapter} method, such as an event listener, if
 * the bean declaring the method is {@link Ordered}. The order is that of the bean.
 *
 * <p>The method is abstract, unlike the one of {@link Ordered}, so that it is introduced like the adapted one.</p>
 *
 * @since 5.4.0
 */
@Internal
public interface OrderedAdapter extends Ordered {

    @Override
    int getOrder();
}
