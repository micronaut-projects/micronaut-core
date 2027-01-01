import { Singleton } from "java:jakarta.inject";

@Singleton
export class Greeter {
    greet(name: string): string {
        return `Hello ${name}`;
    }

    async greetLater(name: string): Promise<string> {
        await Promise.resolve();
        return this.greet(name);
    }
}
