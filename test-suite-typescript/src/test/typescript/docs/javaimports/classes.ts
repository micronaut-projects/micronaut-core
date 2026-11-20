import { Executable, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { BeanDefinition } from "java:io.micronaut.inject";
import { Singleton } from "java:jakarta.inject";
import type { long } from "micronaut";
// indented as the body of the function below, so that the page shows both at the same depth
    // tag::classes[]
    import { Long, String as JavaString } from "java:java.lang";

    // end::classes[]

@Requires({ property: "spec.name", value: "JavaImportsTest" })
@Singleton
export class Payments {
    @Executable
    pay(amount: long): void {
    }
}

export function describe(request: HttpRequest<any>, definition: BeanDefinition<Payments>): string {
    // tag::classes[]
    const name = request.getAttribute("name", JavaString).orElse("none"); // <1>
    const method = definition.getRequiredMethod("pay", Long.TYPE);
    // end::classes[]
    return typeof name + " " + name + " " + method.getMethodName();
}
