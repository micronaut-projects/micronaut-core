import { Replaces } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { SomeInterfaceReplaceNamed } from "./SomeInterfaceReplaceNamed";

@Singleton
@Replaces({ value: SomeInterfaceReplaceNamed, named: "two" })
@Named("two")
export class SomeInterfaceReplaceNamedImplTwoReplacement extends SomeInterfaceReplaceNamed {
    doSomething(): void {
    }
}
