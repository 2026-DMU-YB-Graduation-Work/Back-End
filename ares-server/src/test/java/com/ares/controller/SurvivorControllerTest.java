package com.ares.controller;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SurvivorMark;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.service.ResourceAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SurvivorControllerTest {
    @Test
    void bothEndpointsOrderByScoreThenNewestThenIdAndPutUnknownLast() {
        SurvivorMarkRepository repository = mock(SurvivorMarkRepository.class);
        ResourceAccessService access = mock(ResourceAccessService.class);
        Authentication auth = mock(Authentication.class);
        SurvivorController controller = new SurvivorController(repository, access);
        SurvivorMark unknown = mark(1, null, 5);
        SurvivorMark zero = mark(2, 0.0, 4);
        SurvivorMark highOlder = mark(3, 80.0, 2);
        SurvivorMark highNewer = mark(4, 80.0, 3);
        SurvivorMark tied = mark(5, 80.0, 3);
        List<SurvivorMark> input = List.of(unknown, zero, highOlder, highNewer, tied);
        when(repository.findAll()).thenReturn(input);
        when(repository.findByMissionIdOrderByDetectedAtDesc(42L)).thenReturn(input);
        assertEquals(List.of(4L, 5L, 3L, 2L, 1L), controller.getAllSurvivors(auth).stream().map(SurvivorController.SurvivorResponse::id).toList());
        var response = controller.getSurvivorsByMission(42L, auth);
        assertEquals(List.of(4L, 5L, 3L, 2L, 1L), response.stream().map(SurvivorController.SurvivorResponse::id).toList());
        assertEquals("UNASSESSED", response.get(4).priorityStatus());
        assertEquals("LEGACY_NO_SNAPSHOT", response.get(4).priorityReason());
        assertNull(response.get(4).priorityScore());
        assertEquals("SCORED", response.get(3).priorityStatus());
        verify(access).requireAdmin(auth);
        verify(access).requireMissionAccess(auth, 42L);
    }

    @Test
    void responsePreservesStoredEnvironmentAndModel() {
        SurvivorMark mark = mark(7, 61.0, 1);
        mark.setPriorityModel("ENVIRONMENT_HEURISTIC_V1:config");
        mark.setEnvironmentTemperature(30.0);
        mark.setEnvironmentHumidity(50.0);
        mark.setEnvironmentGasLevel(511.5);
        mark.setEnvironmentGasUnit("adc");
        mark.setEnvironmentMeasuredAt(1000L);
        var response = SurvivorController.SurvivorResponse.from(mark);
        assertEquals(61.0, response.priorityScore());
        assertEquals("ENVIRONMENT_HEURISTIC_V1:config", response.priorityModel());
        assertEquals(30.0, response.environment().temperature());
        assertEquals(50.0, response.environment().humidity());
        assertEquals(511.5, response.environment().gasLevel());
        assertEquals("adc", response.environment().gasUnit());
        assertEquals(1000L, response.environment().measuredAt());
        assertNull(response.environment().dhtMeasuredAt()); // Historical V1 stays unknown.
        assertEquals(42L, response.missionId());
    }

    @Test
    void responseSeparatesFrameTimeFromDhtTimeForV2Snapshots() {
        SurvivorMark mark = mark(8, 61.0, 1);
        mark.setPriorityModel("ENVIRONMENT_HEURISTIC_V2:config");
        mark.setEnvironmentMeasuredAt(3000L);
        mark.setEnvironmentDhtMeasuredAt(1000L);
        var response = SurvivorController.SurvivorResponse.from(mark);
        assertEquals(3000L, response.environment().measuredAt());
        assertEquals(1000L, response.environment().dhtMeasuredAt());
    }

    private SurvivorMark mark(long id, Double score, int minute) {
        return SurvivorMark.builder().id(id).mission(Mission.builder().id(42L).build())
                .detectedAt(LocalDateTime.of(2026,9,17,12,minute)).priorityScore(score).build();
    }
}
