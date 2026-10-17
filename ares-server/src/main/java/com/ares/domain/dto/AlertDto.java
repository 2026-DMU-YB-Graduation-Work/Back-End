package com.ares.domain.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.*;

/**
 * 라즈베리파이가 생존자 감지 시 즉시 발행하는 이벤트
 *
 * 토픽: hexapod/{robotId}/alert
 *
 * {
 *   "robotId": "robot-01",
 *   "missionId": 1,
 *   "timestamp": 1710000000000,
 *   "posX": 1.25,
 *   "posY": -0.40,
 *   "heading": 90.0,
 *   "detectionConfidence": 0.91
 * }
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AlertDto {

    private String robotId;
    private Long missionId;
    private Long timestamp;

    private Double posX;
    private Double posY;
    private Double heading;
    private Double detectionConfidence;
    /** Optional detector metadata. Legacy producers may omit all of these fields. */
    private String eventId;
    private String detectedAt;
    private String objectType;
    private Boolean estimated;
    private Boolean positionEstimated;
    private String locationSource;
    private String positionSource;
    private Long positionMeasuredAt;
    private Integer frameWidth;
    private Integer frameHeight;
    private BoundingBox boundingBox;

    @Getter
    @Setter
    @NoArgsConstructor
    public static class BoundingBox {
        private Double x;
        private Double y;
        private Double width;
        private Double height;
    }

}
