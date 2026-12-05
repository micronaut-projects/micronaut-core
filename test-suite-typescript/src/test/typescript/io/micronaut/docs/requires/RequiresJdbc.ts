import { Requires } from "java:io.micronaut.context.annotation";
import { DataSource } from "java:javax.sql";
import { annotation } from "micronaut";

// tag::annotation[]
export const RequiresJdbc = annotation(
    Requires({ beans: DataSource }),
    Requires({ property: "datasource.url" })
);
// end::annotation[]
