package com.ares.controller;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/robots")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class RobotController {

    private final RobotRepository robotRepository;

    /** 전체 로봇 목록 */
    @GetMapping
    public List<Robot> getAllRobots() {
        return robotRepository.findAll();
    }

    /** 특정 로봇 상태 조회 */
    @GetMapping("/{robotKey}")
    public ResponseEntity<Robot> getRobot(@PathVariable String robotKey) {
        return robotRepository.findByRobotKey(robotKey)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }
}