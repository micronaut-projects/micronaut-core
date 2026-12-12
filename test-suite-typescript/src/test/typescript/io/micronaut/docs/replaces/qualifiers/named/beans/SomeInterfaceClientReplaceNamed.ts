import { Named, Singleton } from "java:jakarta.inject";
import { SomeInterfaceReplaceNamed } from "./SomeInterfaceReplaceNamed";

@Singleton
export class SomeInterfaceClientReplaceNamed {
    private readonly someInterfaceOne: SomeInterfaceReplaceNamed;
    private readonly someInterfaceTwo: SomeInterfaceReplaceNamed;

    constructor(@Named("one") someInterfaceOne: SomeInterfaceReplaceNamed,
                @Named("two") someInterfaceTwo: SomeInterfaceReplaceNamed) {
        this.someInterfaceOne = someInterfaceOne;
        this.someInterfaceTwo = someInterfaceTwo;
    }

    getSomeInterfaceOne(): SomeInterfaceReplaceNamed {
        return this.someInterfaceOne;
    }

    getSomeInterfaceTwo(): SomeInterfaceReplaceNamed {
        return this.someInterfaceTwo;
    }
}
