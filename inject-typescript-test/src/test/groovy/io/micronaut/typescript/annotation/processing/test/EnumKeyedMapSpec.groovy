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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.DependencyInjectionException

/**
 * Maps of beans by the members of an enum.
 */
class EnumKeyedMapSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String COUNTRIES = '''
import { ConfigurationProperties, EachBean, EachProperty, Factory } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { StringConvention } from "java:io.micronaut.core.naming.conventions";
import { PropertyCatalog } from "java:io.micronaut.core.value";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export enum Country {
    FRANCE = "France",
    UAE = "UAE"
}

'''

    private static Map<Object, Object> byName(Map<?, ?> map) {
        return map.collectEntries { key, value -> [key.name(), value] }
    }

    void "a map of beans by the members of an enum is injected, beside a map of values"() {
        given:
        ApplicationContext context = buildContext(COUNTRIES + '''
@EachProperty({ value: "service.countries", catalog: PropertyCatalog.RAW })
export class CountryConfig {
    constructor(readonly population: int, readonly area: int) {
    }
}

@ConfigurationProperties("service")
export class AppConfig {
    constructor(readonly countries: Map<Country, CountryConfig>, @MapFormat({ keyFormat: StringConvention.RAW }) readonly populations: Map<Country, int>) {
    }
}

@EachBean(CountryConfig)
export class CountryClient {
    constructor(private readonly config: CountryConfig) {
    }

    area(): int {
        return this.config.area;
    }
}

@Singleton
export class Reader {
    constructor(private readonly config: AppConfig, private readonly clients: Map<Country, CountryClient>) {
    }

    read(): string {
        return `${this.config.countries.get(Country.FRANCE)?.area} ${this.config.populations.get(Country.UAE)} ${this.clients.get(Country.FRANCE)?.area()} ${this.clients.size}`;
    }
}
''', ["service.countries.France.population": 69081996, "service.countries.France.area": 551695, "service.countries.UAE.population": 11027129, "service.countries.UAE.area": 83600,
      "service.populations.France": 69081996, "service.populations.UAE": 11027129])
        def config = getBean(context, "app.AppConfig")

        expect:
        byName(config.countries).collectEntries { key, value -> [key, [value.population, value.area]] } == [FRANCE: [69081996, 551695], UAE: [11027129, 83600]]
        byName(config.populations) == [FRANCE: 69081996, UAE: 11027129]
        getBean(context, "app.Reader").read() == "551695 11027129 551695 2"

        cleanup:
        context.close()
    }

    void "the map a factory makes comes before one that is collected"() {
        given:
        ApplicationContext context = buildContext(COUNTRIES + '''
@EachProperty({ value: "service.countries", catalog: PropertyCatalog.RAW })
export class CountryConfig {
    constructor(readonly population: int) {
    }
}

export enum Status {
    OPEN = "OPEN",
    CLOSED = "CLOSED"
}

export class Handler {
    constructor(private readonly called: string) {
    }

    handle(): string {
        return this.called;
    }
}

@Factory
export class MapFactory {
    @Singleton
    countries(): Map<Country, CountryConfig> {
        return new Map([[Country.FRANCE, new CountryConfig(99)]]);
    }

    @Singleton
    handlers(): Map<Status, Handler> {
        return new Map([[Status.OPEN, new Handler("open")], [Status.CLOSED, new Handler("closed")]]);
    }
}

@Singleton
export class Reader {
    constructor(private readonly countries: Map<Country, CountryConfig>, private readonly handlers: Map<Status, Handler>) {
    }

    read(): string {
        return `${this.countries.get(Country.FRANCE)?.population} ${this.handlers.get(Status.OPEN)?.handle()} ${this.handlers.size}`;
    }
}
''', ["service.countries.France.population": 1])

        expect:
        getBean(context, "app.Reader").read() == "99 open 2"

        cleanup:
        context.close()
    }

    void "a name that no member of the enum has, and two names of one member, fail the injection"() {
        given:
        ApplicationContext context = buildContext(COUNTRIES + '''
export enum Shard {
    ALPHA = "alpha"OTHER
}

@EachProperty({ value: "shards", catalog: PropertyCatalog.RAW })
export class ShardConfig {
    constructor(readonly size: int) {
    }
}

@Singleton
export class Registry {
    constructor(private readonly shards: Map<Shard, ShardConfig>) {
    }
}
'''.replace("OTHER", other), properties)

        when:
        getBean(context, "app.Registry")

        then:
        def e = thrown(DependencyInjectionException)
        e.message.contains(message)

        cleanup:
        context.close()

        where:
        other              | properties                                            | message
        ', BETA = "beta"'  | ["shards.alpha.size": 10, "shards.typo.size": 20]     | "Cannot convert the name of bean [typo]"
        ""                 | ["shards.alpha.size": 10, "shards.ALPHA.size": 20]    | "More than one bean is named for the key [alpha]"
    }

    void "a map by an enum is not collected of beans a factory method makes for each, where one by name is"() {
        given:
        String source = COUNTRIES + '''
@EachProperty({ value: "shards", catalog: PropertyCatalog.RAW })
export class ShardConfig {
    constructor(readonly size: int) {
    }
}

export class ShardClient {
    constructor(private readonly bytes: int) {
    }

    size(): int {
        return this.bytes;
    }
}

@Factory
export class ShardClientFactory {
    @EachBean(ShardConfig)
    client(config: ShardConfig): ShardClient {
        return new ShardClient(config.size);
    }
}

@Singleton
export class Registry {
    constructor(private readonly clients: Map<KEY, ShardClient>) {
    }

    sizes(): string {
        return [...this.clients].map(([key, client]) => `${key} ${client.size()}`).sort().join(" ");
    }
}
'''
        Map<String, Object> properties = ["shards.France.size": 10, "shards.UAE.size": 20]
        ApplicationContext byName = buildContext(source.replace("KEY", "string"), properties)
        ApplicationContext byEnum = buildContext(source.replace("KEY", "Country"), properties)

        expect:
        getBean(byName, "app.Registry").sizes() == "France 10 UAE 20"

        when:
        getBean(byEnum, "app.Registry")

        then:
        def e = thrown(DependencyInjectionException)
        e.message.contains("java.util.Map<app.Country,app.ShardClient>")

        cleanup:
        byName.close()
        byEnum.close()
    }
}
