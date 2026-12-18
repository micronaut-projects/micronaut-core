import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { WatchableBeanContext } from "java:io.micronaut.context";
import { OneObject } from "java:io.micronaut.context.typescript";
import { BeanDefinitionChange, BeanDefinitionWatcher } from "java:io.micronaut.context.watch";
import { BeanDefinition } from "java:io.micronaut.inject";
import { RouteBuilder } from "java:io.micronaut.web.router";
import { Singleton } from "java:jakarta.inject";
import type { JavaCollection } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
// tag::class[]
@Singleton
@OneObject
export class RouteTable implements BeanDefinitionWatcher<RouteBuilder> {

    private builders: BeanDefinition<RouteBuilder>[] = [];

    constructor(context: WatchableBeanContext) {
        context.definitions(RouteBuilder).watch(this); // <1>
    }

    onChange(change: BeanDefinitionChange<RouteBuilder>): void {
        this.rebuild(change.current()); // <2>
    }

    private rebuild(current: JavaCollection<BeanDefinition<RouteBuilder>>): void {
        this.builders = [...current];
    }

    getBuilders(): BeanDefinition<RouteBuilder>[] {
        return this.builders;
    }
}
// end::class[]
