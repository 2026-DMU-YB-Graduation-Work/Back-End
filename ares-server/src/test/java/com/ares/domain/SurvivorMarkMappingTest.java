package com.ares.domain;

import com.ares.domain.entity.SurvivorMark;
import jakarta.persistence.Column;
import jakarta.persistence.Table;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SurvivorMarkMappingTest {

    @Test
    void mapsJetsonProvenanceAndEventIdUniqueness() throws Exception {
        Column eventId = SurvivorMark.class.getDeclaredField("eventId").getAnnotation(Column.class);
        Column locationSource = SurvivorMark.class.getDeclaredField("locationSource").getAnnotation(Column.class);
        Column bboxX = SurvivorMark.class.getDeclaredField("bboxX").getAnnotation(Column.class);
        Column bboxWidth = SurvivorMark.class.getDeclaredField("bboxWidth").getAnnotation(Column.class);
        Table table = SurvivorMark.class.getAnnotation(Table.class);

        assertEquals("event_id", eventId.name());
        assertEquals(128, eventId.length());
        assertEquals("location_source", locationSource.name());
        assertEquals("bbox_x", bboxX.name());
        assertEquals("bbox_width", bboxWidth.name());
        assertEquals("uk_survivor_event_id", table.uniqueConstraints()[0].name());
    }
}
