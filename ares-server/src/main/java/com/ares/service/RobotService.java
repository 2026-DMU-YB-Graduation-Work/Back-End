package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.domain.dto.RobotRequestDto;
import com.ares.domain.dto.RobotResponseDto;
import com.ares.repository.RobotRepository;
import com.ares.repository.ZoneRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Arrays;
import java.util.Set;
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
        if (requestDto == null || requestDto.getRobotKey() == null
                || requestDto.getRobotKey().isBlank()) {
            throw new IllegalArgumentException("로봇 Key를 입력해주세요.");
        }
        String robotKey = requestDto.getRobotKey().trim();
        if (!ROBOT_KEY_PATTERN.matcher(robotKey).matches()) {
            throw new IllegalArgumentException("로봇 Key는 영문, 숫자, _, -만 사용해 1~64자로 입력해주세요.");
        }
        String videoUrl = validateVideoUrl(requestDto.getVideoUrl());
        if (robotRepository.existsByRobotKey(robotKey)) {
            throw new IllegalArgumentException("이미 등록된 로봇 Key입니다.");
        }

        Robot robot = Robot.builder()
                .robotKey(robotKey)
                .videoUrl(videoUrl)
                .status(Robot.RobotStatus.OFFLINE) // 최초 등록 시 오프라인이 기본값인 경우가 많음 (선택 변경 가능)
                .usageStatus(Robot.UsageStatus.AVAILABLE)
                .createdAt(LocalDateTime.now())
                .lastSeenAt(null)
                .build();

        Robot savedRobot = robotRepository.save(robot);
        return new RobotResponseDto(savedRobot);
    }

    private String validateVideoUrl(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("로봇 영상 URL을 입력해주세요.");
        }
        if (value.trim().length() > 1000) {
            throw new IllegalArgumentException("영상 URL은 1000자 이하로 입력해주세요.");
        }
        try {
            URI uri = new URI(value.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || !"/video_feed".equals(uri.getPath()) || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("영상 URL은 사용자 정보가 없는 http 또는 https 주소여야 합니다.");
            }
            Set<String> hosts = Arrays.stream(allowedVideoHosts.split(","))
                    .map(String::trim)
                    .filter(host -> !host.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
            if (!hosts.contains(uri.getHost())) {
                throw new IllegalArgumentException("허용 목록에 등록된 로봇 영상 호스트만 사용할 수 있습니다.");
            }
            return uri.toString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("올바른 영상 URL을 입력해주세요.");
        }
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
