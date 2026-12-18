import { Singleton } from "java:jakarta.inject";
import { One } from "../One";
import { Two } from "../Two";
import { SomeInterfaceReplaceQualifiers } from "./SomeInterfaceReplaceQualifiers";

@Singleton
export class SomeInterfaceClientReplaceQualifiers {
    private readonly someInterfaceOne: SomeInterfaceReplaceQualifiers;
    private readonly someInterfaceTwo: SomeInterfaceReplaceQualifiers;

    constructor(@One someInterfaceOne: SomeInterfaceReplaceQualifiers,
                @Two someInterfaceTwo: SomeInterfaceReplaceQualifiers) {
        this.someInterfaceOne = someInterfaceOne;
        this.someInterfaceTwo = someInterfaceTwo;
    }

    getSomeInterfaceOne(): SomeInterfaceReplaceQualifiers {
        return this.someInterfaceOne;
    }

    getSomeInterfaceTwo(): SomeInterfaceReplaceQualifiers {
        return this.someInterfaceTwo;
    }
}
