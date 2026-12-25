import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int, long } from "micronaut";

// Data classes the build writes a serializer of a list of

@Serdeable
export class Rating {
    constructor(readonly score: long, readonly by: string | null, readonly words: (string | null)[] | null) {
    }

    get label(): string {
        return `${this.score} by ${this.by}`;
    }

    describe(): string {
        return this.label;
    }
}

@Serdeable
export class Listed {
    constructor(readonly id: long, readonly name: string | null, readonly size: int, readonly price: number, readonly active: boolean,
                readonly tags: (string | null)[] | null, readonly rating: Rating | null, readonly stock: long | null, readonly weight: number | null,
                readonly sold: boolean | null, readonly rank: int | null) {
    }
}

@Serdeable
export class Relisted extends Listed {
    constructor(id: long, readonly times: int) {
        super(id, "again", 1, 2, true, [], null, null, null, null, null);
    }
}

@Serdeable
export class ListedPage {
    constructor(readonly items: Listed[] | null, readonly count: int) {
    }
}

@Singleton
export class ListedItems {
    all(): Listed[] {
        return [
            new Listed(1, "one \"quoted\" \u00e9\u4e16\ud83d\ude00", 2, 0.25, true, ["a", null, "b"], new Rating(9, "x", ["w"]), 4, 1.5, true, 6),
            new Listed(0, "", 0, 0, false, [], new Rating(0, "", []), 0, 0, false, 0),
            new Listed(-1, null, -2, 1e300, true, null, null, null, null, null, null),
            null as unknown as Listed,
            new Relisted(5, 3),
            new Listed(Number.MAX_SAFE_INTEGER, "many", 1, 3, false, ["1", "2", "3", "4", "5", "6"], new Rating(1, null, null), 1, 2, true, 3)
        ];
    }

    page(): ListedPage {
        return new ListedPage(this.all(), 6);
    }
}
