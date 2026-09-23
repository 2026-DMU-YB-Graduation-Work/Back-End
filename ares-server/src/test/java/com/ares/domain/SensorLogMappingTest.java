package com.ares.domain;

import com.ares.domain.entity.SensorLog;
import jakarta.persistence.Column;
import jakarta.persistence.Table;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SensorLogMappingTest {

    @Test
    void mapsDeadReckoningCoordinatesToExistingSnakeCaseColumns() throws Exception {
        Column posX = SensorLog.class.getDeclaredField("posX").getAnnotation(Column.class);
        Column posY = SensorLog.class.getDeclaredField("posY").getAnnotation(Column.class);

        assertEquals("pos_x", posX.name());
        assertEquals("pos_y", posY.name());
    }

    @Test
    void persistsRobotSourceAndDurableIdempotencyKey() throws Exception {
        Column robotId = SensorLog.class.getDeclaredField("robotId").getAnnotation(Column.class);
        Table table = SensorLog.class.getAnnotation(Table.class);

        assertEquals("robot_id", robotId.name());
        assertEquals(false, robotId.nullable());
        assertEquals("uk_sensor_robot_time", table.uniqueConstraints()[0].name());
    }
}
