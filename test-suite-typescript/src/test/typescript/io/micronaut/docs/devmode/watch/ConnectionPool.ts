import type { int } from "micronaut";
import { PoolConfiguration } from "./PoolConfiguration";

/**
 * A stand-in for a connection pool such as Hikari's: its URL is fixed when it is created, its credentials can change.
 */
export class ConnectionPool {

    private readonly url: string | null;
    private username: string | null = null;
    private password: string | null = null;
    private evictions = 0;

    constructor(configuration: PoolConfiguration) {
        this.url = configuration.url;
        this.setCredentials(configuration.username, configuration.password);
    }

    setCredentials(username: string | null, password: string | null): void {
        this.username = username;
        this.password = password;
    }

    /**
     * Closes the idle connections and the busy ones once they are returned, so that new ones use the new credentials.
     */
    softEvictConnections(): void {
        this.evictions++;
    }

    getUrl(): string | null {
        return this.url;
    }

    getUsername(): string | null {
        return this.username;
    }

    getPassword(): string | null {
        return this.password;
    }

    getEvictions(): int {
        return this.evictions;
    }
}
