import { Singleton } from "java:jakarta.inject";
import { Engine } from "./Engine";
import { V8 } from "./V8";

// tag::class[]
@Singleton
export class V8Engine extends Engine<V8> { // <1>
    getCylinderProvider(): V8 {
        return new V8();
    }
}
// end::class[]
