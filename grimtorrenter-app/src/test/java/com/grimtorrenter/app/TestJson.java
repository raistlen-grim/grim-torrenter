package com.grimtorrenter.app;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The mapper for tests that build a store by hand instead of letting CDI inject one. Carries the
 * one setting the app changes from Jackson 3's defaults and depends on: a primitive missing from
 * settings.json reads as its zero value, which is how a file written by an older version still
 * loads (application.properties, design_docs/0113). java.time support is built into Jackson 3,
 * so no module is registered.
 */
final class TestJson {

    private TestJson() {
    }

    static ObjectMapper mapper() {
        return JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .build();
    }
}
