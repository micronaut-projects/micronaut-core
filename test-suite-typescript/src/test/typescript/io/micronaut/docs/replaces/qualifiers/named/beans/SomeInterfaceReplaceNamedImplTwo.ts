import { Named, Singleton } from "java:jakarta.inject";
import { SomeInterfaceReplaceNamed } from "./SomeInterfaceReplaceNamed";

@Named("two")
@Singleton
export class SomeInterfaceReplaceNamedImplTwo extends SomeInterfaceReplaceNamed {
    doSomething(): void {
    }
}
