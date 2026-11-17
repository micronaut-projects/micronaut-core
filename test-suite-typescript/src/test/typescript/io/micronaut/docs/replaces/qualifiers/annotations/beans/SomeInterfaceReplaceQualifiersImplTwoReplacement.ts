import { Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Two } from "../Two";
import { SomeInterfaceReplaceQualifiers } from "./SomeInterfaceReplaceQualifiers";

@Singleton
@Replaces({ value: SomeInterfaceReplaceQualifiers, qualifier: Two })
@Two
export class SomeInterfaceReplaceQualifiersImplTwoReplacement extends SomeInterfaceReplaceQualifiers {
    doSomething(): void {
    }
}
