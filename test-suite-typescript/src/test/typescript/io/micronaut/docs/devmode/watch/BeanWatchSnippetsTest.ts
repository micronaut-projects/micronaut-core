import { ApplicationContext, RuntimeBeanDefinition } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { DevelopmentMode } from "java:io.micronaut.context.env";
import { ClassChange, ClassChangeEvent, ReloadStrategy } from "java:io.micronaut.context.reload";
import { ConfigurationChange, ReloadingConfigurationWatcher } from "java:io.micronaut.context.watch";
import { Argument } from "java:io.micronaut.core.type";
import { BeanDefinition } from "java:io.micronaut.inject";
import { Qualifiers } from "java:io.micronaut.inject.qualifiers";
import { ConfigurationRefresher } from "java:io.micronaut.runtime.context.scope.refresh";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { RouteBuilder } from "java:io.micronaut.web.router";
import { Inject } from "java:jakarta.inject";
import { UnsupportedOperationException } from "java:java.lang";
import { List, Set as JavaSet } from "java:java.util";
import { Function as JavaFunction } from "java:java.util.function";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { JavaIterable } from "micronaut";
import { Codec } from "./Codec";
import { CodecRegistry } from "./CodecRegistry";
import { ConnectionPool } from "./ConnectionPool";
import { JsonCodec } from "./JsonCodec";
import { RouteTable } from "./RouteTable";
import { SerializerLookup } from "./SerializerLookup";
import { SerializerRegistry } from "./SerializerRegistry";
import { StringSerializer } from "./StringSerializer";
import { TypeDescriptionCache } from "./TypeDescriptionCache";
import { Writer } from "./Writer";

const Outcome = ReloadingConfigurationWatcher.Outcome;

// Java hands RuntimeBeanDefinition.builder a lambda, a Supplier. A function of TypeScript is a Supplier and a Function to
// Java, which has builder methods for both, so the factory of the definition is an object of a class
export interface NeverCreated extends JavaFunction<RuntimeBeanDefinition.CreationContext, any> {}
export class NeverCreated {
    apply(context: RuntimeBeanDefinition.CreationContext): any {
        throw new UnsupportedOperationException("never created: the watch reads definitions only");
    }
}

// Java starts a context for each test. The tests share the one Micronaut Test starts here, and each asserts what its
// own steps change
@MicronautTest
@Property({ name: "spec.name", value: "BeanWatchSnippetsTest" })
@Property({ name: "pools.default.url", value: "jdbc:h2:mem:one" })
@Property({ name: "pools.default.username", value: "sa" })
@Property({ name: "pools.default.password", value: "one" })
@Property({ name: DevelopmentMode.PROPERTY, value: "true" })
export class BeanWatchSnippetsTest {

    @Inject
    private context!: ApplicationContext;

    @Inject
    private refresher!: ConfigurationRefresher;

    private retiringThisLoader(): ClassChangeEvent {
        // every class of the test's loader is a class of the retired generation
        const loader = this.context.getClassLoader();
        return new ClassChangeEvent(this.context, JavaSet.of(loader), loader,
            List.of(new ClassChange(this.typeName(StringSerializer), ClassChange.Kind.MODIFIED)), ReloadStrategy.RESTART);
    }

    private typeName(type: { readonly prototype: object }): string {
        return this.context.getBeanDefinition(type).getBeanType().getName();
    }

    private typeNames(definitions: JavaIterable<BeanDefinition<any>> | Iterable<BeanDefinition<any>>): string[] {
        return [...definitions].map(definition => definition.getBeanType().getName());
    }

    private outcomes(key: string): string[] {
        return [...this.refresher.refresh(ConfigurationChange.ofKeys(JavaSet.of(key))).outcomes()].map(outcome => outcome.name());
    }

    @Test
    theRouteTableFollowsTheRouteBuildersRegistered(): void {
        const table = this.context.getBean(RouteTable);
        const before = table.getBuilders().length;

        this.context.registerBeanDefinition(RuntimeBeanDefinition.builder(RouteBuilder, new NeverCreated()).singleton(true).build());

        Assertions.assertEquals(before + 1, table.getBuilders().length);
    }

    @Test
    theCodecHandlersSeeEachAddition(): void {
        const registry = this.context.getBean(CodecRegistry);
        Assertions.assertEquals([this.typeName(JsonCodec)].join(), this.typeNames(registry.getCodecs()).join());

        this.context.registerBeanDefinition(RuntimeBeanDefinition.builder(Codec, new NeverCreated()).named("text").singleton(true).build());

        Assertions.assertEquals(2, [...registry.getCodecs()].length);
    }

    @Test
    thePoolAppliesNewCredentialsAndIsRecreatedForANewUrl(): void {
        const pool = this.context.getBean(ConnectionPool, Qualifiers.byName("default"));

        Assertions.assertEquals([Outcome.APPLIED.name()].join(), this.outcomes("pools.default.password").join());
        Assertions.assertEquals(1, pool.getEvictions());
        Assertions.assertSame(pool, this.context.getBean(ConnectionPool, Qualifiers.byName("default")));

        Assertions.assertEquals([Outcome.IGNORED.name()].join(), this.outcomes("pools.default.maximum-pool-size").join());

        Assertions.assertEquals([Outcome.RECREATE.name()].join(), this.outcomes("pools.default.url").join());
        Assertions.assertNotSame(pool, this.context.getBean(ConnectionPool, Qualifiers.byName("default")));
    }

    @Test
    theSerializerRegistryBuildsItsStateFromTheFirstBatch(): void {
        const registry = this.context.getBean(SerializerRegistry);
        Assertions.assertEquals([this.typeName(StringSerializer)].join(), this.typeNames(registry.getSerializers()).join());
    }

    @Test
    theCacheForgetsTheClassesAReloadRetires(): void {
        const cache = this.context.getBean(TypeDescriptionCache);
        cache.describe(this.context.getBeanDefinition(StringSerializer).getBeanType());
        cache.describe(Argument.STRING.getType());

        this.context.publishEvent(this.retiringThisLoader());

        // String comes from the JDK, not from the retired generation
        Assertions.assertEquals(1, cache.size());
    }

    @Test
    theLookupAndItsDependentsAreRecreatedWhenASerializerClassIsRetired(): void {
        const writer = this.context.getBean(Writer);
        const lookup = writer.getLookup();
        Assertions.assertEquals("\"a\"", writer.write("a"));

        this.context.publishEvent(this.retiringThisLoader());

        const recreated = this.context.getBean(Writer);
        Assertions.assertNotSame(writer, recreated);
        Assertions.assertNotSame(lookup, recreated.getLookup());
        Assertions.assertSame(recreated.getLookup(), this.context.getBean(SerializerLookup));
        Assertions.assertFalse(recreated.write("b").length === 0);
        Assertions.assertNotSame(lookup, this.context.getBean(SerializerLookup));
    }
}
