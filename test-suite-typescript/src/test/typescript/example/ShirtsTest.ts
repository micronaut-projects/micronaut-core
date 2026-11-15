import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";
import { Fit, Grade, Shirt } from "./shirts";

@Client("/shirts")
export class ShirtClient {
    @Get("/{fit}/{grade}")
    text(fit: string, grade: string): Promise<string> {
        return provided();
    }

    @Get("/{fit}/{grade}")
    typed(fit: Fit, grade: Grade): Promise<Shirt> {
        return provided();
    }
}

@MicronautTest
export class ShirtsTest {
    constructor(private readonly client: ShirtClient) {
    }

    // A client the framework implements is handed the members and gives back members: a string and a number
    @Test
    async membersGoThroughAClientAndComeBack(): Promise<void> {
        const shirt = await this.client.typed(Fit.LOOSE, Grade.SECOND);
        Assertions.assertEquals("loose-fit 2 true true", `${shirt.fit} ${shirt.grade} ${shirt.fit === Fit.LOOSE} ${shirt.grade === Grade.SECOND}`);
    }

    // Between the two a member is the Java constant, which a URL and JSON write as the value of the member
    @Test
    async aMemberTravelsAsItsValue(): Promise<void> {
        Assertions.assertEquals('{"fit":"loose-fit","grade":2}', await this.client.text("loose-fit", "2"));
    }

    // A URL may also name the constant
    @Test
    async aUrlMayNameTheConstant(): Promise<void> {
        Assertions.assertEquals('{"fit":"slim","grade":1}', await this.client.text("SLIM", "FIRST"));
    }
}
