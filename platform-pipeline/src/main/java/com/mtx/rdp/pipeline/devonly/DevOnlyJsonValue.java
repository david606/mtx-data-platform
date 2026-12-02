package com.mtx.rdp.pipeline.devonly;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * DEV_ONLY JSON 值。对象和数组保留结构。
 */
sealed interface DevOnlyJsonValue
        permits DevOnlyJsonValue.ObjectValue,
        DevOnlyJsonValue.ArrayValue,
        DevOnlyJsonValue.Text,
        DevOnlyJsonValue.NumberValue,
        DevOnlyJsonValue.BooleanValue,
        DevOnlyJsonValue.NullValue {

    DevOnlyJsonValue NULL = new NullValue();

    record ObjectValue(Map<String, DevOnlyJsonValue> fields) implements DevOnlyJsonValue {
    }

    record ArrayValue(List<DevOnlyJsonValue> elements) implements DevOnlyJsonValue {
    }

    record Text(String value) implements DevOnlyJsonValue {
    }

    record NumberValue(String literal, BigDecimal number) implements DevOnlyJsonValue {
    }

    record BooleanValue(boolean value) implements DevOnlyJsonValue {
    }

    record NullValue() implements DevOnlyJsonValue {
    }
}
