// tag::imports[]
import { Prototype } from "java:io.micronaut.context.annotation";
import { ConversionContext, ConversionService, TypeConverter } from "java:io.micronaut.core.convert";
import { Argument } from "java:io.micronaut.core.type";
import { DateTimeException, LocalDate } from "java:java.time";
import { Optional } from "java:java.util";
import type { JavaClassOf, JavaOptional } from "micronaut";
// end::imports[]

// tag::class[]
@Prototype
export class MapToLocalDateConverter implements TypeConverter.Required<Map<string, any>, LocalDate> { // <1>

    constructor(private readonly conversionService: ConversionService) { // <2>
    }

    convert(propertyMap: Map<string, any>, targetType: JavaClassOf<LocalDate>, context: ConversionContext): JavaOptional<LocalDate> {
        const day = this.conversionService.convert(propertyMap.get("day"), Argument.INT);
        const month = this.conversionService.convert(propertyMap.get("month"), Argument.INT);
        const year = this.conversionService.convert(propertyMap.get("year"), Argument.INT);
        if (day.isPresent() && month.isPresent() && year.isPresent()) {
            try {
                return Optional.of(LocalDate.of(year.get(), month.get(), day.get())); // <3>
            } catch (e) {
                if (e instanceof DateTimeException) {
                    context.reject(propertyMap, e); // <4>
                    return Optional.empty();
                }
                throw e;
            }
        }

        return Optional.empty();
    }
}
// end::class[]
