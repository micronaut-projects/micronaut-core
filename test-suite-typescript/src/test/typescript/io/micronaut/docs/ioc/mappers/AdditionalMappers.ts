import { Mapper } from "java:io.micronaut.context.annotation";
import { Introspected, ReflectiveAccess } from "java:io.micronaut.core.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { provided } from "micronaut";
import { ChristmasPresent, Present, PresentPackaging } from "./ChristmasTypes";

// tag::mapper[]
export abstract class AdditionalMappers {

    @Mapper // <1>
    merge(packaging: PresentPackaging, present: Present, christmasCard: Card): ChristmasPresent {
        return provided();
    }

    @Mapper.Mapping({
        from: "#{updateFields.get('christmasCard') + '!!'}", to: "greetingCard"
    }) // <2>
    update(present: ChristmasPresent, updateFields: Map<string, any>): ChristmasPresent {
        return provided();
    }

    @Mapper({ mergeStrategy: "add-numbers" })
    @Mapper.Mapping({ from: "packaging.color", to: "packagingColor" }) // <3>
    mergeWithMergeStrategy(packaging: PresentPackaging, present: Present): ChristmasPresent {
        return provided();
    }

}

@Singleton
@Named("add-numbers")
export class MyMergeStrategy implements Mapper.MergeStrategy {
    merge(currentValue: any, value: any, valueOwner: any, propertyName: string, mappedPropertyName: string): any {
        if (typeof currentValue === "number" && typeof value === "number") {
            return currentValue + value;
        }
        return value;
    }
}

@ReflectiveAccess
@Introspected
export class Card {
    constructor(readonly greetingCard: string) {
    }
}
// end::mapper[]
