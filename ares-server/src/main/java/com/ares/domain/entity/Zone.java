package com.ares.domain.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "zones", indexes = {
        @Index(name = "idx_zones_operator_status_id", columnList = "operator, status, id"),
        @Index(name = "idx_zones_robot_status_id", columnList = "robot_id, status, id")
})
@Getter @Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Zone {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_id", nullable = false)
    @JsonIgnore
    private Mission mission;

    @Column(nullable = false)
    private String zoneName;

    @Column(nullable = true)
    private String operator;

    @Column(nullable = true)
    private String robotId;

    // Null on legacy assignments: their actual start time is unknown.
    @Column(name = "assigned_at")
    private LocalDateTime assignedAt;

    private String lastOperator;

    private String lastRobotId;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ZoneStatus status = ZoneStatus.READY;

    public enum ZoneStatus {
        READY,
        RUNNING,
        COMPLETED,
        ABORTED
    }
}
