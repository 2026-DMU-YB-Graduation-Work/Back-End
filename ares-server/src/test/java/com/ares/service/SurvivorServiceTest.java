package com.ares.service;

import com.ares.domain.dto.AlertDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SurvivorMark;
import com.ares.domain.entity.Zone;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SurvivorServiceTest {

    @Test
    void assignsPersonAlertToRunningRobotMission() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = new SurvivorService(marks, zones, webSocket);

        Mission mission = Mission.builder().id(42L).build();
        Zone zone = Zone.builder()
                .id(7L)
                .mission(mission)
                .robotId("robot-01")
                .status(Zone.ZoneStatus.RUNNING)
                .build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc(
                "robot-01", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(zone));

        AlertDto alert = new AlertDto();
        alert.setRobotId("robot-01");
        alert.setTimestamp(System.currentTimeMillis());
        alert.setDetectionConfidence(0.91);

        service.mark(alert);

        ArgumentCaptor<SurvivorMark> captor = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).save(captor.capture());
        verify(webSocket).broadcastAlert(alert);
        assertEquals(42L, alert.getMissionId());
        assertEquals(42L, captor.getValue().getMission().getId());
        assertEquals(0.91, captor.getValue().getDetectionConfidence());
    }

    @Test
    void rejectsStalePersonAlert() {
        SurvivorService service = new SurvivorService(
                mock(SurvivorMarkRepository.class), mock(ZoneRepository.class), mock(WebSocketPublisher.class));
        AlertDto alert = new AlertDto();
        alert.setRobotId("robot-01");
        alert.setTimestamp(System.currentTimeMillis() - 301_000L);
        alert.setDetectionConfidence(0.9);

        assertThrows(IllegalArgumentException.class, () -> service.mark(alert));
    }
}
