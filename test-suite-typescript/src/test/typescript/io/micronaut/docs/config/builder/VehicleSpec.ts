import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { HashMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@MicronautTest
export class VehicleSpec {
    @Test
    testStartVehicle(): void {
        // tag::start[]
        const properties = new HashMap<string, any>();
        properties.put("spec.name", "VehicleBuilderSpec");
        properties.put("my.engine.cylinders"             , "4");
        properties.put("my.engine.manufacturer"          , "Subaru");
        properties.put("my.engine.crank-shaft.rod-length", 4);
        properties.put("my.engine.spark-plug.name"       , "6619 LFR6AIX");
        properties.put("my.engine.spark-plug.type"       , "Iridium");
        properties.put("my.engine.spark-plug.companyName", "NGK");
        const applicationContext = ApplicationContext.run(properties, "test");

        const vehicle = applicationContext.getBean(Vehicle);
        console.log(vehicle.start());
        // end::start[]

        Assertions.assertEquals("Subaru Engine Starting V4 [rodLength=4.0, sparkPlug=Iridium(NGK 6619 LFR6AIX)]", vehicle.start());

        applicationContext.close();
    }
}
