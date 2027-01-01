import { EachBean, Factory } from "java:io.micronaut.context.annotation";
import { UnsupportedOperationException } from "java:java.lang";
import { URI } from "java:java.net";
import { Connection } from "java:java.sql";
import { DataSourceConfiguration } from "./DataSourceConfiguration";

export class DataSource {
    constructor(private readonly uri: URI) {
    }

    connect(): Connection {
        throw new UnsupportedOperationException("Can't really connect. I'm not a real data source");
    }
}

// tag::eachBean[]
@Factory // <1>
export class DataSourceFactory {

    @EachBean(DataSourceConfiguration) // <2>
    dataSource(configuration: DataSourceConfiguration): DataSource { // <3>
        const url = configuration.url;
        return new DataSource(url);
    }
// end::eachBean[]
}
