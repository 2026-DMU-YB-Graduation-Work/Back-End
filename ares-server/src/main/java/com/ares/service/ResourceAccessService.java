package com.ares.service;

import com.ares.domain.entity.Zone;
import com.ares.repository.ZoneRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ResourceAccessService {

    private final ZoneRepository zoneRepository;

    public void requireRobotAccess(Authentication authentication, String robotId) {
        if (isAdmin(authentication)) return;
        String username = requireUsername(authentication);
        if (!zoneRepository.existsByRobotIdAndOperatorAndStatus(
                robotId, username, Zone.ZoneStatus.RUNNING)) {
            throw new AccessDeniedException("현재 배정된 로봇만 조회할 수 있습니다.");
        }
    }

    public void requireMissionAccess(Authentication authentication, Long missionId) {
        if (isAdmin(authentication)) return;
        String username = requireUsername(authentication);
        if (!zoneRepository.existsByMissionIdAndOperatorAndStatus(
                missionId, username, Zone.ZoneStatus.RUNNING)) {
            throw new AccessDeniedException("현재 배정된 미션만 조회할 수 있습니다.");
        }
    }

    public void requireAdmin(Authentication authentication) {
        if (!isAdmin(authentication)) throw new AccessDeniedException("관리자 권한이 필요합니다.");
    }

    public boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }

    private String requireUsername(Authentication authentication) {
        if (authentication == null || authentication.getName() == null) {
            throw new AccessDeniedException("인증이 필요합니다.");
        }
        return authentication.getName();
    }
}
