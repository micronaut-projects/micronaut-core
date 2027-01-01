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
package example.transactions;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.micronaut.test.context.TestMethodInterceptor;
import io.micronaut.test.context.TestMethodInvocationContext;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the transactions of Micronaut Data are to a test: an interceptor of its method, which begins a transaction the
 * propagated context carries, lets the test run, and ends the transaction. A test asks which one it runs in.
 */
@Singleton
@Requires(property = "example.transactions")
@Requires(property = "micronaut.test.transactional", value = "true", defaultValue = "true")
public class TestTransactions implements TestMethodInterceptor<Object> {

    /**
     * How the transactions ended, by the name of the test, in the order they did.
     */
    public static final List<String> ENDED = new CopyOnWriteArrayList<>();

    private final AtomicInteger numbers = new AtomicInteger();

    @Override
    public Object interceptTest(TestMethodInvocationContext<Object> invocation) throws Throwable {
        String test = invocation.getTestContext().getTestName();
        if (test.contains("cannot begin")) {
            throw new IllegalStateException("The database does not answer");
        }
        Transaction transaction = new Transaction(numbers.incrementAndGet());
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(transaction).propagate()) {
            Object result = invocation.proceed();
            ENDED.add(test + ": returned");
            return result;
        } catch (Throwable e) {
            ENDED.add(test + ": failed");
            throw e;
        } finally {
            transaction.over = true;
        }
    }

    /**
     * @return The number of the transaction of the caller, or 0 where it has none
     */
    public int current() {
        return PropagatedContext.getOrEmpty().find(Transaction.class).map(transaction -> {
            if (transaction.over) {
                throw new IllegalStateException("The transaction " + transaction.number + " is over");
            }
            return transaction.number;
        }).orElse(0);
    }

    private static final class Transaction implements PropagatedContextElement {
        private final int number;
        private volatile boolean over;

        private Transaction(int number) {
            this.number = number;
        }
    }
}
