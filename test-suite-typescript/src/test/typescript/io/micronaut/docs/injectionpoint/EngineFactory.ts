import { Factory, Prototype } from "java:io.micronaut.context.annotation";
import { InjectionPoint } from "java:io.micronaut.inject";
import { IllegalArgumentException } from "java:java.lang";
import { CrankShaft } from "./CrankShaft";
import { Engine } from "./Engine";
import { V6Engine } from "./V6Engine";
import { V8Engine } from "./V8Engine";

// tag::class[]
@Factory
export class EngineFactory {

    @Prototype
    v8Engine(injectionPoint: InjectionPoint<unknown>, crankShaft: CrankShaft): Engine { // <1>
        const cylinders = injectionPoint
            .getAnnotationMetadata()
            .intValue("io.micronaut.docs.injectionpoint.Cylinders", "value").orElse(8); // <2>
        switch (cylinders) { // <3>
            case 6:
                return new V6Engine(crankShaft);
            case 8:
                return new V8Engine(crankShaft);
            default:
                throw new IllegalArgumentException("Unsupported number of cylinders specified: " + cylinders);
        }
    }
}
// end::class[]
