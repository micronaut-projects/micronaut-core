// tag::class[]
import { PreDestroy } from "java:jakarta.annotation"; // <1>
import { Singleton } from "java:jakarta.inject";
import { AutoCloseable } from "java:java.lang";

@Singleton
export class PreDestroyBean implements AutoCloseable {

    stopped = false;

    @PreDestroy // <2>
    close(): void {
        this.stopped = true;
    }
}
// end::class[]
