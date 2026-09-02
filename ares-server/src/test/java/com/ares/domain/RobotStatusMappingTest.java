package com.ares.domain;

import com.ares.domain.entity.Robot;
import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class RobotStatusMappingTest {

    @Test
    void mapsDurableStatusSnapshotToExplicitLegacyColumns() throws Exception {
        Column reportedAt = Robot.class.getDeclaredField("statusReportedAt").getAnnotation(Column.class);
        Column hardwareReady = Robot.class.getDeclaredField("hardwareReady").getAnnotation(Column.class);
        Column reason = Robot.class.getDeclaredField("statusReason").getAnnotation(Column.class);

        assertEquals("status_reported_at", reportedAt.name());
        assertEquals("hardware_ready", hardwareReady.name());
        assertFalse(hardwareReady.nullable());
        assertEquals("status_reason", reason.name());
        assertEquals(200, reason.length());
    }
}
