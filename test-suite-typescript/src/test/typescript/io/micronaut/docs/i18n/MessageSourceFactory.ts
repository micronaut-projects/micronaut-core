//tag::imports[]
import { MessageSource } from "java:io.micronaut.context";
import { Factory, Requires } from "java:io.micronaut.context.annotation";
import { ResourceBundleMessageSource } from "java:io.micronaut.context.i18n";
import { Ordered } from "java:io.micronaut.core.order";
import { Singleton } from "java:jakarta.inject";
//end::imports[]

@Requires({ property: "spec.name", value: "I18nSpec" })
//tag::clazz[]
@Factory
export class MessageSourceFactory {
    @Singleton
    createMessageSource(): MessageSource {
        return new ResourceBundleMessageSource("io.micronaut.docs.i18n.messages", Ordered.HIGHEST_PRECEDENCE);
    }
}
//end::clazz[]
