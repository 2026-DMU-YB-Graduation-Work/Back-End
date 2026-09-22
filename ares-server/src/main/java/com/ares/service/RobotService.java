package com.ares.service;

import com.ares.time.StorageTime;

import com.ares.domain.entity.Robot;
import com.ares.domain.dto.RobotRequestDto;
import com.ares.domain.dto.RobotResponseDto;
import com.ares.repository.RobotRepository;
import com.ares.repository.ZoneRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RobotService {

    private static final Pattern ROBOT_KEY_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final RobotRepository robotRepository;
    private final ZoneRepository zoneRepository;

    @Value("${ares.video.allowed-hosts}")
    private String allowedVideoHosts;

    // 로봇 전체 조회
    public List<RobotResponseDto> findAllRobots() {
        return robotRepository.findAll().stream()
                .map(RobotResponseDto::new)
                .collect(Collectors.toList());
    }

    public RobotResponseDto findRobotByKey(String robotKey) {
        Robot robot = robotRepository.findByRobotKey(robotKey)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 로봇 Key입니다."));

        return new RobotResponseDto(robot); // 엔티티를 DTO로 변환해서 반환
    }

    // 로봇 등록
    @Transactional
    public RobotResponseDto registerRobot(RobotRequestDto requestDto) {
        if (requestDto == null) {
            throw new IllegalArgumentException("로봇 Key를 입력해주세요.");
        }
        String robotKey = validateRobotKey(requestDto.getRobotKey());
        String videoUrl = validateVideoUrl(requestDto.getVideoUrl());
        if (robotRepository.existsByRobotKey(robotKey)) {
            throw new IllegalArgumentException("이미 등록된 로봇 Key입니다.");
        }

        Robot robot = Robot.builder()
                .robotKey(robotKey)
                .videoUrl(videoUrl)
                .status(Robot.RobotStatus.OFFLINE) // 최초 등록 시 오프라인이 기본값인 경우가 많음 (선택 변경 가능)
                .hardwareReady(false)
                .statusReason("NOT_CONNECTED")
                .statusReportedAt(null)
                .usageStatus(Robot.UsageStatus.AVAILABLE)
                .createdAt(StorageTime.now())
                .lastSeenAt(null)
                .build();

        Robot savedRobot = robotRepository.save(robot);
        return new RobotResponseDto(savedRobot);
    }

    @Transactional
    public RobotResponseDto updateRobotVideoUrl(String robotKeyValue, String videoUrlValue) {
        String robotKey = validateRobotKey(robotKeyValue);
        String videoUrl = validateVideoUrl(videoUrlValue);
        Robot robot = robotRepository.findByRobotKey(robotKey)
                .orElseThrow(() -> new RobotNotFoundException("존재하지 않는 로봇 Key입니다."));

        robot.setVideoUrl(videoUrl);
        return new RobotResponseDto(robotRepository.save(robot));
    }

    private String validateRobotKey(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("로봇 Key를 입력해주세요.");
        }
        String robotKey = value.trim();
        if (!ROBOT_KEY_PATTERN.matcher(robotKey).matches()) {
            throw new IllegalArgumentException("로봇 Key는 영문, 숫자, _, -만 사용해 1~64자로 입력해주세요.");
        }
        return robotKey;
    }

    private String validateVideoUrl(String value) {
        return VideoUrlValidator.validate(value, allowedVideoHosts).toString();
    }

    // 로봇 삭제
    @Transactional
    public void deleteRobot(Long id) {
        Robot robot = robotRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 로봇입니다."));
        if (robot.getUsageStatus() == Robot.UsageStatus.IN_USE
                || zoneRepository.existsByRobotId(robot.getRobotKey())) {
            throw new IllegalArgumentException("구역에 배정된 로봇은 삭제할 수 없습니다. 먼저 배정을 해제해주세요.");
        }
        robotRepository.delete(robot);
    }

}
