package com.twinrivers.service;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptOutNormalizationTest {
    boolean opted(String v) {
        return Set.of("y", "yes", "true", "1").contains(v.trim().toLowerCase());
    }

    @Test
    void normalizesOptOutValues() {
        for (String v : new String[]{"Y", "yes", "TRUE", "1"}) assertTrue(opted(v));
        for (String v : new String[]{"N", "no", "0", ""}) assertFalse(opted(v));
    }
}
