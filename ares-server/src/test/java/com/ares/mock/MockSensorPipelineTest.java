package com.ares.mock;

import com.ares.config.MockProperties;
import com.ares.domain.dto.SensorBroadcastDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SurvivorMark;
import com.ares.domain.entity.Zone;
import com.ares.repository.*;
import com.ares.service.*;
import com.ares.websocket.WebSocketPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MockSensorPipelineTest {
    @Test
    void firstMockDetectionUsesItsOwnFreshSensorSnapshot() {
        ZoneRepository zones = mock(ZoneRepository.class);
        Mission mission = Mission.builder().id(42L).build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("mock-robot", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(Zone.builder().mission(mission)
                        .robotId("mock-robot").status(Zone.ZoneStatus.RUNNING).build()));
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        when(marks.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        WebSocketPublisher websocket = mock(WebSocketPublisher.class);
        SensorRealtimeStore store = new SensorRealtimeStore();
        SensorService sensors = new SensorService(mock(SensorLogRepository.class), zones, websocket, store);
        SurvivorService survivors = new SurvivorService(marks, zones, websocket,
                new SurvivorMarkWriter(marks), store,
                new EnvironmentPriorityCalculator(25, 50, 0.2, 0, 1023, "adc"));

        scheduler(sensors, survivors, zones).generateSensorData();

        ArgumentCaptor<SensorBroadcastDto> sensor = ArgumentCaptor.forClass(SensorBroadcastDto.class);
        verify(websocket).broadcastSensor(sensor.capture());
        ArgumentCaptor<SurvivorMark> mark = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(mark.capture());
        assertEquals("SCORED", mark.getValue().getPriorityStatus());
        assertNotNull(mark.getValue().getPriorityScore());
        assertEquals("adc", mark.getValue().getEnvironmentGasUnit());
        assertEquals(sensor.getValue().getMeasuredAt(), mark.getValue().getPositionMeasuredAt());
        assertEquals(sensor.getValue().getMeasuredAt(), mark.getValue().getEnvironmentMeasuredAt());
        assertEquals(sensor.getValue().getMeasuredAt(), mark.getValue().getEnvironmentDhtMeasuredAt());
        assertEquals(sensor.getValue().getTemperature(), mark.getValue().getEnvironmentTemperature());
        assertEquals(sensor.getValue().getHumidity(), mark.getValue().getEnvironmentHumidity());
        assertEquals(sensor.getValue().getGas().getLevel(), mark.getValue().getEnvironmentGasLevel());
    }

    @Test
    void rejectedMockSensorDoesNotGenerateDetectionForAnUnstoredPosition() {
        SensorService sensors = mock(SensorService.class);
        when(sensors.process(any())).thenReturn(false);
        SurvivorService survivors = mock(SurvivorService.class);

        scheduler(sensors, survivors, mock(ZoneRepository.class)).generateSensorData();

        verify(sensors).process(any());
        verifyNoInteractions(survivors);
    }

    private MockSensorScheduler scheduler(SensorService sensors, SurvivorService survivors,
                                         ZoneRepository zones) {
        MockProperties properties = new MockProperties();
        properties.setRobotId("mock-robot");
        properties.setDetectionProbability(1.0);
        return new MockSensorScheduler(new MockDataFactory(), properties, sensors, survivors,
                mock(RobotRepository.class), mock(MissionRepository.class), mock(UserRepository.class),
                zones, mock(PasswordEncoder.class));
    }
}
