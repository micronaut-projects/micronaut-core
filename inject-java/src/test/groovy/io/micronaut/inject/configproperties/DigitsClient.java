package io.micronaut.inject.configproperties;

import io.micronaut.context.annotation.EachProperty;

@EachProperty("digit-clients")
class DigitsClient {
    int port;
    private int port1;

    public int getPort1() {
        return port1;
    }

    public void setPort1(int port1) {
        this.port1 = port1;
    }
}
