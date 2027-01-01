import { Singleton } from "java:jakarta.inject";
import { One } from "../One";
import { SomeInterfaceReplaceQualifiers } from "./SomeInterfaceReplaceQualifiers";

@One
@Singleton
export class SomeInterfaceReplaceQualifiersImplOne extends SomeInterfaceReplaceQualifiers {
    doSomething(): void {
    }
}
