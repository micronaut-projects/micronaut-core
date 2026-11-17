import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { LocalDate } from "java:java.time";

// tag::class[]
@ConfigurationProperties(MyConfigurationProperties.PREFIX)
export class MyConfigurationProperties {

    static readonly PREFIX = "myapp";

    updatedAt: LocalDate | null = null;
}
// end::class[]
