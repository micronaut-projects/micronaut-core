import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { WatchableBeanContext } from "java:io.micronaut.context";
import { EachBean, Factory } from "java:io.micronaut.context.annotation";
import { ReloadingConfigurationWatcher } from "java:io.micronaut.context.watch";
import { ConnectionPool } from "./ConnectionPool";
import { PoolConfiguration } from "./PoolConfiguration";
// end::imports[]

@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
// tag::class[]
@Factory
export class ConnectionPoolFactory {

    @EachBean(PoolConfiguration)
    connectionPool(configuration: PoolConfiguration, context: WatchableBeanContext): ConnectionPool {
        const pool = new ConnectionPool(configuration);
        const prefix = "pools." + configuration.name;
        context.configuration(prefix).watchReloading(change => { // <1>
            if (change.touches(prefix + ".url")) {
                return ReloadingConfigurationWatcher.Outcome.RECREATE; // <2>
            }
            if (change.touchesAny(prefix + ".username", prefix + ".password")) {
                pool.setCredentials(configuration.username, configuration.password);
                pool.softEvictConnections();
                return ReloadingConfigurationWatcher.Outcome.APPLIED; // <3>
            }
            return ReloadingConfigurationWatcher.Outcome.IGNORED; // <4>
        });
        return pool;
    }
}
// end::class[]
