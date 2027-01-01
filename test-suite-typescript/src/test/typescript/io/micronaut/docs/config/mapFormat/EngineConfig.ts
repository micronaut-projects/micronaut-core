// tag::imports[]
import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { Min } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "VehicleMapFormatSpec" })
// tag::class[]
@ConfigurationProperties("my.engine")
export class EngineConfig {

    @Min(1)
    cylinders: int = 0;

    @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) //<1>
    sensors: Map<int, string> = new Map();
}
// end::class[]
