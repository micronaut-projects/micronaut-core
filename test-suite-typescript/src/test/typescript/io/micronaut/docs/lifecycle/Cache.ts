// tag::class[]
import { Bean } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Bean({ preDestroy: "flush" }) // <1>
export class Cache {

    flushed = false;

    flush(): void { // <2>
        this.flushed = true;
    }
}
// end::class[]
