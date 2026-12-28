package io.micronaut.inject.configproperties;

import io.micronaut.context.annotation.ConfigurationProperties;

@ConfigurationProperties("configuration-interface")
interface DigitsConfigurationInterface {
    int getFoo123Bar();
}
