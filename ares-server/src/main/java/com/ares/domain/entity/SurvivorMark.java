package com.ares.domain.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "survivor_marks", indexes = {
        @Index(name = "idx_survivor_robot_time", columnList = "robot_id, detected_at")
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

}
