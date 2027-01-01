import { provided } from "micronaut";
import { ChristmasPresent, Present, PresentPackaging } from "./ChristmasTypes";

//tag::imports[]
import { Mapper } from "java:io.micronaut.context.annotation";
//end::imports[]

//tag::mapper[]
export abstract class ChristmasMappers {

    @Mapper.Mapping({ from: "packaging.color", to: "packagingColor" })
    @Mapper.Mapping({ from: "#{packaging.weight + present.weight}", to: "weight" })
    @Mapper.Mapping({ from: "#{'Merry christmas'}", to: "greetingCard" })
    merge(packaging: PresentPackaging, present: Present): ChristmasPresent {
        return provided();
    }

}
//end::mapper[]
