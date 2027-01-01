import { Named, Singleton } from "java:jakarta.inject";
import { SomeInterfaceReplaceNamed } from "./SomeInterfaceReplaceNamed";

@Named("one")
@Singleton
export class SomeInterfaceReplaceNamedImplOne extends SomeInterfaceReplaceNamed {
    doSomething(): void {
    }
}
