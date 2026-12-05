import { Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { One } from "../One";
import { SomeInterfaceReplaceQualifiers } from "./SomeInterfaceReplaceQualifiers";

@Singleton
@Replaces({ value: SomeInterfaceReplaceQualifiers, qualifier: One })
@One
export class SomeInterfaceReplaceQualifiersImplOneReplacement extends SomeInterfaceReplaceQualifiers {
    doSomething(): void {
    }
}
