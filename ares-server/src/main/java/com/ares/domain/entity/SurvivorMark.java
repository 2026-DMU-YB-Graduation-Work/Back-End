package com.ares.domain.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "survivor_marks", indexes = {
        @Index(name = "idx_survivor_robot_time", columnList = "robot_id, detected_at")
}, uniqueConstraints = {
        @UniqueConstraint(name = "uk_survivor_event_id", columnNames = "event_id")
})
@Getter @Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SurvivorMark {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_id")
    private Mission mission;

    private Double detectionConfidence; // 사람 탐지 모델 신뢰도
    private String robotId;
    private LocalDateTime detectedAt;

    private Double heading;
    @Column(name = "pos_x")
    private Double posX;
    @Column(name = "pos_y")
    private Double posY;

    @Column(name = "event_id", length = 128)
    private String eventId;
    @Column(name = "object_type", length = 32)
    private String objectType;
    private Boolean estimated;
    @Column(name = "location_source", length = 32)
    private String locationSource;
    @Column(name = "position_source", length = 64)
    private String positionSource;
    @Column(name = "position_measured_at")
    private Long positionMeasuredAt;
    @Column(name = "frame_width")
    private Integer frameWidth;
    @Column(name = "frame_height")
    private Integer frameHeight;
    @Column(name = "bbox_x")
    private Double bboxX;
    @Column(name = "bbox_y")
    private Double bboxY;
    @Column(name = "bbox_width")
    private Double bboxWidth;
    @Column(name = "bbox_height")
    private Double bboxHeight;

    // Immutable environment observed at detection time; older rows remain unassessed.
    private Double priorityScore;
    @Column(length = 16)
    private String priorityStatus;
    @Column(length = 64)
    private String priorityReason;
    @Column(length = 64)
    private String priorityModel;
    private Double environmentTemperature;
    private Double environmentHumidity;
    private Double environmentGasLevel;
    @Column(length = 16)
    private String environmentGasUnit;
    private Long environmentMeasuredAt;
    @Column(name = "environment_dht_measured_at")
    private Long environmentDhtMeasuredAt;

}
