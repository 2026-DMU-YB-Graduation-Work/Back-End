package com.ares.websocket;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WebSocketPublisherTest {

    @Test
    void publishesRobotStatusAndCommandResultsToRobotSpecificDestination() {
        SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
        WebSocketPublisher publisher = new WebSocketPublisher(messaging);
        Map<String, Object> payload = Map.of(
                "type", "COMMAND_RESULT",
                "robotId", "robot-01",
                "commandId", "cmd-1",
                "status", "APPLIED");

        publisher.broadcastRobotStatus("robot-01", payload);

        verify(messaging).convertAndSend("/topic/status/robot-01", payload);
    }
}
