// tag::class[]
import { Creator, Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Business {

    private constructor(readonly name: string) {
    }

    @Creator // <1>
    static forName(name: string): Business {
        return new Business(name);
    }
}
// end::class[]
