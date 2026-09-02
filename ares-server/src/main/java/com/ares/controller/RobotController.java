package com.ares.controller;

import com.ares.domain.dto.RobotRequestDto;
import com.ares.domain.dto.RobotResponseDto;
import com.ares.domain.dto.RobotVideoUpdateDto;
import com.ares.service.RobotService;
import com.ares.service.RobotNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/robots")
@RequiredArgsConstructor
public class RobotController {

    private final RobotService robotService;

    /** 1. 전체 로봇 목록 조회 */
    @GetMapping
    public ResponseEntity<List<RobotResponseDto>> getAllRobots(Authentication authentication) {
        List<RobotResponseDto> robots = robotService.findAllRobots();
        if (!isAdmin(authentication)) {
            robots = robots.stream().map(RobotResponseDto::withoutVideoUrl).toList();
        }
        return ResponseEntity.ok(robots);
    }

    /** 2. 특정 로봇 조회 (로봇 키 기준) */
    @GetMapping("/{robotKey}")
    public ResponseEntity<?> getRobot(
            @PathVariable String robotKey, Authentication authentication) {
        try {
            RobotResponseDto response = robotService.findRobotByKey(robotKey);
            if (!isAdmin(authentication)) response = response.withoutVideoUrl();
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** 3. 새로운 로봇 등록 */
    @PostMapping
    public ResponseEntity<?> registerRobot(@RequestBody RobotRequestDto requestDto) {
        try {
            RobotResponseDto response = robotService.registerRobot(requestDto);
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    /** 4. 등록된 로봇 영상 주소 변경 */
    @PatchMapping("/{robotKey}/video")
    public ResponseEntity<?> updateRobotVideo(
            @PathVariable String robotKey,
            @RequestBody RobotVideoUpdateDto requestDto) {
        try {
            RobotResponseDto response = robotService.updateRobotVideoUrl(
                    robotKey,
                    requestDto == null ? null : requestDto.videoUrl()
            );
            return ResponseEntity.ok(response);
        } catch (RobotNotFoundException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    /** 5. 등록된 로봇 삭제 */
    @DeleteMapping("/{id}")
    public ResponseEntity<?> deleteRobot(@PathVariable Long id) {
        try {
            robotService.deleteRobot(id);
            return ResponseEntity.ok().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    private boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }
}
