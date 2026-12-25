import { Introspected } from "java:io.micronaut.core.annotation";

export class SparkPlug {
    constructor(readonly name: string, readonly type: string, readonly companyName: string) {
    }

    static builder(): SparkPlugBuilder {
        return new SparkPlugBuilder();
    }

    toString(): string {
        return `${this.type}(${this.companyName} ${this.name})`;
    }
}

@Introspected
export class SparkPlugBuilder {
    name: string = "4504 PK20TT";
    type: string = "Platinum TT";
    companyName: string = "Denso";

    withName(name: string): SparkPlugBuilder {
        this.name = name;
        return this;
    }

    withType(type: string): SparkPlugBuilder {
        this.type = type;
        return this;
    }

    withCompanyName(companyName: string): SparkPlugBuilder {
        this.companyName = companyName;
        return this;
    }

    build(): SparkPlug {
        return new SparkPlug(this.name, this.type, this.companyName);
    }
}
