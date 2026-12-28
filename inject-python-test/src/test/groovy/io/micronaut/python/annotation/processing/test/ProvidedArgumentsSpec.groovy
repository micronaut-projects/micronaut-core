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
package io.micronaut.python.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.core.beans.BeanIntrospection
import spock.lang.AutoCleanup
import spock.lang.PendingFeature
import spock.lang.Shared

import static io.micronaut.core.beans.BeanIntrospection.FORCE_NULL

/**
 * {@link BeanIntrospection#FORCE_NULL} with the defaults of Python dataclasses: a {@code null} argument takes the
 * default, {@code FORCE_NULL} passes {@code None}.
 */
class ProvidedArgumentsSpec extends AbstractPythonTypeElementSpec {

    @Shared
    @AutoCleanup
    ApplicationContext context

    def setupSpec() {
        context = buildContext('''
from dataclasses import dataclass, field
from typing import List, Optional
from micronaut.core.annotation import Introspected

@Introspected
@dataclass
class Person:
    name: str
    nickname: str = "nick"
    port: int = 8080

@Introspected
@dataclass
class Last:
    name: str
    nickname: str = "nick"

@Introspected
@dataclass
class Opt:
    nickname: Optional[str] = "nick"

@Introspected
@dataclass
class Tags:
    names: List[str] = field(default_factory=list)
    label: str = "none"
''')
    }

    void "omitted arguments take the Python literal defaults and a provided None stays None"() {
        given:
        BeanIntrospection introspection = getBeanIntrospection(context, "python.Person")

        when:
        def omitted = introspection.instantiate(true, ['Fred', null, null] as Object[])
        def explicitNone = introspection.instantiate(true, ['Fred', FORCE_NULL, null] as Object[])
        def given = introspection.instantiate(true, ['Fred', 'Freddy', 9090] as Object[])
        def legacy = introspection.instantiate(true, ['Fred', null, 9090] as Object[])

        then:
        omitted.nickname == 'nick'
        omitted.port == 8080
        explicitNone.nickname == null
        explicitNone.port == 8080
        given.nickname == 'Freddy'
        given.port == 9090
        legacy.nickname == 'nick'
    }

    void "a provided None for the last parameter stays None"() {
        given:
        BeanIntrospection introspection = getBeanIntrospection(context, "python.Last")

        expect:
        introspection.instantiate(true, ['Fred', null] as Object[]).nickname == 'nick'
        introspection.instantiate(true, ['Fred', FORCE_NULL] as Object[]).nickname == null
    }

    void "a builder passes an argument set to FORCE_NULL as None"() {
        given:
        BeanIntrospection introspection = getBeanIntrospection(context, "python.Person")

        when:
        def unset = introspection.builder().with('name', 'Fred').with('nickname', null).build()
        def explicitNone = introspection.builder().with('name', 'Fred').with('nickname', FORCE_NULL).build()

        then:
        unset.nickname == 'nick'
        unset.port == 8080
        explicitNone.nickname == null
        explicitNone.port == 8080
    }

    void "an omitted argument with a default factory takes the default"() {
        given:
        BeanIntrospection introspection = getBeanIntrospection(context, "python.Tags")

        when:
        def omitted = introspection.instantiate(true, [null, null] as Object[])
        def noneLabel = introspection.instantiate(true, [null, FORCE_NULL] as Object[])

        then:
        omitted.names == []
        omitted.label == 'none'
        noneLabel.names == []
        noneLabel.label == null
    }

    @PendingFeature(reason = "the stub constructor passes a null argument for a default only Python applies as omitted")
    void "a provided None for a parameter with a default factory stays None"() {
        given:
        BeanIntrospection introspection = getBeanIntrospection(context, "python.Tags")

        expect:
        introspection.instantiate(true, [FORCE_NULL, null] as Object[]).names == null
    }

    @PendingFeature(reason = "the stub constructor passes a null or empty Optional argument with a default as omitted")
    void "a provided None for an Optional parameter with a default stays None"() {
        given:
        BeanIntrospection introspection = getBeanIntrospection(context, "python.Opt")

        expect:
        !introspection.instantiate(true, [FORCE_NULL] as Object[]).nickname.isPresent()
    }
}
