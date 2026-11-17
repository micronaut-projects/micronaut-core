import { Singleton } from "java:jakarta.inject";
import { Engine } from "./Engine";
import { V6 } from "./V6";

// tag::class[]
@Singleton
export class V6Engine extends Engine<V6> { // <1>
    getCylinderProvider(): V6 {
        return new V6();
    }
}
// end::class[]
