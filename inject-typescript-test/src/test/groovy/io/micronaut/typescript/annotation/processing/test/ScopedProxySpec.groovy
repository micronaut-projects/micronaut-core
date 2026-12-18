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
import io.micronaut.runtime.context.scope.refresh.RefreshEvent

/**
 * A bean that a proxy stands in front of, as Micronaut gives a refreshable one. The proxy is a Java object of its
 * own, and the bean behind it is created again when it is refreshed: what a TypeScript class is handed for such a
 * bean follows the bean.
 */
class ScopedProxySpec extends AbstractTypeScriptTypeElementSpec {

    void "a class that is given a refreshable bean is given the bean and not its proxy"() {
        given:
        ApplicationContext context = buildContext('''\
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import type { int } from "micronaut";

let created: int = 0;

@Refreshable
export class Weather {
    private forecast: string = "none";

    @PostConstruct
    init(): void {
        this.forecast = "forecast " + (++created);
    }

    latest(): string {
        return this.forecast;
    }
}

@Singleton
export class Station {
    constructor(private readonly weather: Weather) {
    }

    report(): string {
        return this.weather.latest() + (this.weather instanceof Weather ? " of a Weather" : " of something else");
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        def station = getBean(context, "app.Station")

        expect: "the method that runs after injection has run on the object the station is given"
        station.report() == "forecast 1 of a Weather"
        station.report() == "forecast 1 of a Weather"

        when: "the bean is refreshed"
        context.publishEvent(new RefreshEvent())

        then: "the station, which was given the bean once, reads the new one"
        station.report() == "forecast 2 of a Weather"

        cleanup:
        context.close()
    }
}
