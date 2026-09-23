package com.ares.controller;

import com.ares.domain.dto.RobotStatusSnapshotDto;
import com.ares.domain.entity.Zone;
import com.ares.repository.ZoneRepository;
import com.ares.service.RobotNotFoundException;
import com.ares.service.RobotStatusService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/robots/{robotId}/status")
@RequiredArgsConstructor
public class RobotStatusController {

    private final RobotStatusService robotStatusService;
    private final ZoneRepository zoneRepository;

    @GetMapping
    public ResponseEntity<RobotStatusSnapshotDto> getStatus(
            @PathVariable String robotId, Authentication authentication) {
        if (!canObserve(robotId, authentication)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        try {
            return ResponseEntity.ok(robotStatusService.snapshot(robotId));
        } catch (RobotNotFoundException exception) {
            return ResponseEntity.notFound().build();
        }
    }

    private boolean canObserve(String robotId, Authentication authentication) {
        if (authentication == null) return false;
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
        return admin || zoneRepository.existsByRobotIdAndOperatorAndStatus(
                robotId, authentication.getName(), Zone.ZoneStatus.RUNNING);
    }
}
