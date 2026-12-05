import { Replaces } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { SomeInterfaceReplaceNamed } from "./SomeInterfaceReplaceNamed";

@Singleton
@Replaces({ value: SomeInterfaceReplaceNamed, named: "one" })
@Named("one")
export class SomeInterfaceReplaceNamedImplOneReplacement extends SomeInterfaceReplaceNamed {
    doSomething(): void {
    }
}
