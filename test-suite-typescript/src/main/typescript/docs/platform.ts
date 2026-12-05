// tag::node[]
import { Singleton } from "java:jakarta.inject";
import { EventEmitter } from "node:events"; // <1>
import * as path from "node:path";
import { Buffer } from "node:buffer";

@Singleton
export class Uploads {
    private readonly events = new EventEmitter();
    private readonly directory = process.env.UPLOADS_DIRECTORY ?? "/var/uploads"; // <2>

    onStored(listener: (file: string, digest: string) => void): void {
        this.events.on("stored", listener);
    }

    async store(name: string, content: string): Promise<string> {
        const file = path.join(this.directory, path.basename(name)); // <3>
        const bytes = Buffer.from(content, "utf8");
        const digest = Buffer.from(await crypto.subtle.digest("SHA-256", bytes)).toString("hex"); // <4>
        this.events.emit("stored", file, digest);
        return `${file} ${bytes.toString("base64")} ${digest}`;
    }
}
// end::node[]
