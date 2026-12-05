//tag::imports[]
import { Mapper } from "java:io.micronaut.context.annotation";
//end::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { provided } from "micronaut";
import { ContactEntity } from "./ContactEntity";
import { ContactForm } from "./ContactForm";

@Requires({ property: "spec.name", value: "SimpleMapperSpec" })
//tag::class[]
export abstract class ContactMappers {
    @Mapper
    toEntity(contactForm: ContactForm): ContactEntity {
        return provided();
    }
}
//end::class[]
