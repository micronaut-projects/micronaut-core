import { Requires } from "java:io.micronaut.context.annotation";
import { MdcPropagationContext } from "java:io.micronaut.context.propagation.slf4j";
import { PropagatedContext } from "java:io.micronaut.core.propagation";
import { Singleton } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { UUID } from "java:java.util";
import { MDC } from "java:org.slf4j";

@Requires({ property: "mdc.example.service.enabled" })
@Singleton
export class MdcService {

    // tag::createUser[]
    createUser(name: string): string {
        try {
            const newUserId = UUID.randomUUID();
            MDC.put("userId", newUserId.toString());
            return PropagatedContext.getOrEmpty()
                .plus(new MdcPropagationContext())
                .propagateCall<string>(() => this.createUserInternal(newUserId, name));
        } finally {
            MDC.remove("userId");
        }
    }
    // end::createUser[]

    private createUserInternal(id: UUID, name: string): string {
        if (MDC.get("userId") == null) {
            throw new IllegalStateException("Missing userId");
        }
        return "New user id: " + id + " name: " + name;
    }

}
