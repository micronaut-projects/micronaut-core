import { EachBean, Factory } from "java:io.micronaut.context.annotation";
import { DisabledBeanException } from "java:io.micronaut.context.exceptions";
import type { int } from "micronaut";
import { Engine } from "./Engine";
import { EngineConfiguration } from "./EngineConfiguration";

// A function is no object of an interface of TypeScript, so the engine is a class where Java returns a lambda
export class ConfiguredEngine implements Engine {
    constructor(private readonly cylinders: int | null) {
    }

    getCylinders(): int | null {
        return this.cylinders;
    }
}

// tag::class[]
@Factory
export class EngineFactory {

    @EachBean(EngineConfiguration)
    buildEngine(engineConfiguration: EngineConfiguration): Engine {
        if (engineConfiguration.isEnabled()) {
            return new ConfiguredEngine(engineConfiguration.cylinders);
        } else {
            throw new DisabledBeanException("Engine configuration disabled");
        }
    }
}
// end::class[]
