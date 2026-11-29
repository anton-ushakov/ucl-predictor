package com.example.predictor.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Набор значков разложен по разделам, но остаётся тем же набором: старое приложение
 * читает плоский список, новое — разделы, и расходиться они не должны.
 */
class BadgeGroupsTest {

    @Test
    void flatListIsExactlyTheGroupsInOrder() {
        List<String> fromGroups = new ArrayList<>();
        for (Badges.Group g : Badges.GROUPS) {
            fromGroups.addAll(g.badges());
        }
        assertEquals(fromGroups, Badges.ALL);
    }

    @Test
    void everyBadgeIsAllowed() {
        for (String badge : Badges.ALL) {
            assertTrue(Badges.isAllowed(badge), badge);
        }
    }

    @Test
    void noBadgeIsRepeated() {
        Set<String> seen = new HashSet<>(Badges.ALL);
        assertEquals(Badges.ALL.size(), seen.size());
    }

    @Test
    void everyGroupHasATitle() {
        for (Badges.Group g : Badges.GROUPS) {
            assertTrue(g.title() != null && !g.title().isBlank());
            assertTrue(!g.badges().isEmpty());
        }
    }
}
