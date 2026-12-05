import { Singleton } from "java:jakarta.inject";
import { Two } from "../Two";
import { SomeInterfaceReplaceQualifiers } from "./SomeInterfaceReplaceQualifiers";

@Two
@Singleton
export class SomeInterfaceReplaceQualifiersImplTwo extends SomeInterfaceReplaceQualifiers {
    doSomething(): void {
    }
}
