package com.ares.domain.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "robots", indexes = {
        @Index(name = "idx_robots_status_last_seen", columnList = "status, last_seen_at")
})
@Getter @Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Robot {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String robotKey;        // "robot-01" 같은 식별 문자열 (MQTT topic의 robotId)

    @Column(name = "video_url", nullable = false, length = 1000)
    private String videoUrl;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RobotStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "usage_status", nullable = false)
    private UsageStatus usageStatus;

    private LocalDateTime lastSeenAt;

    @Column(name = "status_reported_at")
    private Long statusReportedAt;

    @Column(name = "hardware_ready", nullable = false)
    private boolean hardwareReady;

    @Column(name = "status_reason", length = 200)
    private String statusReason;

    @Column(name = "movement_inhibited", nullable = false)
    private boolean movementInhibited;

    //로봇 생성 시간 추가
    @Column(nullable = false)
    private LocalDateTime createdAt;

    public enum RobotStatus {
        ONLINE, OFFLINE, ERROR
    }

    public enum UsageStatus {
        AVAILABLE, IN_USE
    }
}
