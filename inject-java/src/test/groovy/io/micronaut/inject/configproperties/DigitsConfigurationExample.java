package io.micronaut.inject.configproperties;

import io.micronaut.context.annotation.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties("configuration-example")
class DigitsConfigurationExample {
    int foo123Bar;
    int snakeCase1234Prop;
    int kebabCase1234Prop;
    private List<String> values1;

    public List<String> getValues1() {
        return values1;
    }

    public void setValues1(List<String> values1) {
        this.values1 = values1;
    }
}
