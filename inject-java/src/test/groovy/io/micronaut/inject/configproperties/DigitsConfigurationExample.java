package io.micronaut.inject.configproperties;

import io.micronaut.context.annotation.ConfigurationProperties;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@ConfigurationProperties(value = "configuration-example", cliPrefix = "app-")
class DigitsConfigurationExample {
    int foo123Bar;
    int snakeCase1234Prop;
    int kebabCase1234Prop;
    int oauth2Client1;
    Map<String, String> map1;
    Optional<Map<String, String>> optionalMap1 = Optional.empty();
    private List<String> values1;

    public List<String> getValues1() {
        return values1;
    }

    public void setValues1(List<String> values1) {
        this.values1 = values1;
    }
}
