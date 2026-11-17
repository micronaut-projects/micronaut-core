// tag::class[]
import { Factory } from "java:io.micronaut.context.annotation";
import { AddressResolverGroup, DefaultAddressResolverGroup } from "java:io.netty.resolver";
import { Named, Singleton } from "java:jakarta.inject";

@Factory
export class CustomAddressResolverGroupFactory {

    @Singleton
    @Named("custom") // <1>
    customAddressResolverGroup(): AddressResolverGroup<any> {
        return DefaultAddressResolverGroup.INSTANCE; // <2>
    }
}
// end::class[]
