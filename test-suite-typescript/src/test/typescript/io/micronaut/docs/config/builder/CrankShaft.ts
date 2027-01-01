import { Introspected } from "java:io.micronaut.core.annotation";

export class CrankShaft {
    constructor(readonly rodLength: number | null) {
    }

    static builder(): CrankShaftBuilder {
        return new CrankShaftBuilder();
    }
}

// What the configuration is bound to: Micronaut calls its methods in Java, and what they assign is read back
@Introspected
export class CrankShaftBuilder {
    rodLength: number | null = null;

    withRodLength(rodLength: number | null): CrankShaftBuilder {
        this.rodLength = rodLength;
        return this;
    }

    build(): CrankShaft {
        return new CrankShaft(this.rodLength);
    }
}
