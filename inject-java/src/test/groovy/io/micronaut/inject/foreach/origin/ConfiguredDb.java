package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.EachProperty;

@EachProperty(value = "dbs", primary = "default")
public class ConfiguredDb implements Db {

    private String url;

    public void setUrl(String url) {
        this.url = url;
    }

    @Override
    public String name() {
        return url;
    }
}
