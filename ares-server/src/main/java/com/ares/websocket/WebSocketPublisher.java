package com.ares.websocket;

import com.ares.domain.dto.AlertDto;
import com.ares.domain.dto.SensorBroadcastDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketPublisher {

    private final SimpMessagingTemplate messaging;

    /**
     * 센서 데이터 브로드캐스트
     * React 구독 경로: /topic/sensors/{robotId}
     */
    public void broadcastSensor(SensorBroadcastDto dto) {
        String destination = "/topic/sensors/" + dto.getRobotId();
        messaging.convertAndSend(destination, dto);
        log.debug(
                "WebSocket 센서 브로드캐스트 | robotId: {} | destination: {}",
                dto.getRobotId(),
                destination
        );
    }

    /**
     * 생존자 감지 알림 브로드캐스트
     * React 구독 경로: /topic/alert/{robotId}
     * 알림음, 팝업 등 즉각 반응 필요한 이벤트
     */
    public void broadcastAlert(AlertDto dto) {
        String destination = "/topic/alert/" + dto.getRobotId();
        messaging.convertAndSend(destination, dto);
        log.info("사람 탐지 알림 브로드캐스트 | robotId: {} | confidence: {}",
                dto.getRobotId(), dto.getDetectionConfidence());
    }

    public void broadcastRobotStatus(String robotId, Map<String, Object> status) {
        messaging.convertAndSend("/topic/status/" + robotId, status);
    }
}
