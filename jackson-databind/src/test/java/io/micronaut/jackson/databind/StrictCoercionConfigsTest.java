package io.micronaut.jackson.databind;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionConfigs;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class StrictCoercionConfigsTest {

    @Test
    void aSnapshotKeepsTheStrictRules() {
        CoercionConfigs original = new CoercionConfigs();
        original.findOrCreateCoercion(Integer.class).setCoercion(CoercionInputShape.String, CoercionAction.TryConvert);
        CoercionConfigs snapshot = assertInstanceOf(StrictCoercionConfigs.class, new StrictCoercionConfigs(original).snapshot());
        var config = JsonMapper.builder().build().deserializationConfig();
        assertEquals(CoercionAction.Fail, snapshot.findCoercion(config, LogicalType.Integer, Integer.class, CoercionInputShape.String));
        // the snapshot is a copy: later changes to the original do not reach it
        original.findOrCreateCoercion(Double.class).setCoercion(CoercionInputShape.Integer, CoercionAction.Fail);
        assertEquals(CoercionAction.TryConvert,
            snapshot.findCoercion(config, LogicalType.Float, Double.class, CoercionInputShape.Integer));
    }
}
