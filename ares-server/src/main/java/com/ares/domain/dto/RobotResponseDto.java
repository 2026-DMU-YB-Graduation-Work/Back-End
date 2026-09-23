package com.ares.domain.dto;

import com.ares.domain.entity.Robot;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;

import java.time.format.DateTimeFormatter;

@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class RobotResponseDto {
    private Long id;

    @JsonProperty("robot_key")
    private String robotKey;

    @JsonProperty("video_url")
    private String videoUrl;

    private String status;

    @JsonProperty("hardware_ready")
    private boolean hardwareReady;

    @JsonProperty("status_reason")
    private String statusReason;

    @JsonProperty("status_reported_at")
    private Long statusReportedAt;

    @JsonProperty("last_seen_at")
    private String lastSeenAt;

    public RobotResponseDto(Robot robot) {
        this.id = robot.getId();
        this.robotKey = robot.getRobotKey();
        this.videoUrl = robot.getVideoUrl();
        this.status = robot.getStatus() == null ? "오프라인" : switch (robot.getStatus()) {
            case ONLINE -> "온라인";
            case ERROR -> "오류";
            case OFFLINE -> "오프라인";
        };
        this.hardwareReady = robot.isHardwareReady();
        this.statusReason = robot.getStatusReason();
        this.statusReportedAt = robot.getStatusReportedAt();

        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        this.lastSeenAt = robot.getLastSeenAt() != null ? robot.getLastSeenAt().format(formatter) : "-";
    }

    private RobotResponseDto(RobotResponseDto source, boolean includeVideoUrl) {
        this.id = source.id;
        this.robotKey = source.robotKey;
        this.videoUrl = includeVideoUrl ? source.videoUrl : null;
        this.status = source.status;
        this.hardwareReady = source.hardwareReady;
        // The detailed hardware reason is exposed to operators only through the
        // assignment-protected status snapshot endpoint.
        this.statusReason = includeVideoUrl ? source.statusReason : null;
        this.statusReportedAt = source.statusReportedAt;
        this.lastSeenAt = source.lastSeenAt;
    }

    public RobotResponseDto withoutVideoUrl() {
        return new RobotResponseDto(this, false);
    }
}
