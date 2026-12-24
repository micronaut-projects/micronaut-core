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
package io.micronaut.aop

import io.micronaut.aop.chain.MethodInterceptorChain
import io.micronaut.inject.ExecutableMethod
import spock.lang.Specification

class MethodInterceptorChainForkSpec extends Specification {

    void "a fork of an invocation without arguments proceeds, given #description"() {
        given:
        ExecutableMethod<Object, Object> method = Stub(ExecutableMethod) {
            invoke(_, _) >> "called"
        }

        expect:
        new MethodInterceptorChain<Object, Object>(new Interceptor[0], new Object(), method, (Object[]) arguments).fork().proceed() == "called"

        where:
        description    | arguments
        "no array"     | null
        "an empty one" | [] as Object[]
    }

    void "a fork keeps the arguments as they were"() {
        given:
        Object[] arguments = ["one"]
        MethodInterceptorChain<Object, Object> chain = new MethodInterceptorChain<>(new Interceptor[0], new Object(), Stub(ExecutableMethod), arguments)
        MethodInterceptorChain<Object, Object> fork = chain.fork()

        when:
        chain.parameterValues[0] = "two"

        then:
        fork.parameterValues == ["one"] as Object[]
        chain.parameterValues == ["two"] as Object[]
    }
}
