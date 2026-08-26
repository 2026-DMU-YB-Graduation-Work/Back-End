package com.ares.mqtt;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;

import java.util.Map;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MqttIntegrationTest {

    @Test
    void rejectsRobotIdThatCanInjectMqttTopic() {
        MqttPublisher publisher = new MqttPublisher(mock(MessageChannel.class), new ObjectMapper());
        assertFalse(publisher.publish("robot/+/command", Map.of("action", "forward")));
    }

    @Test
    void publishesCommandAsJsonToRobotTopic() {
        MessageChannel channel = mock(MessageChannel.class);
        when(channel.send(any(Message.class))).thenReturn(true);
        MqttPublisher publisher = new MqttPublisher(channel, new ObjectMapper());

        assertTrue(publisher.publish("ARES-TEST", Map.of("action", "forward")));

        verify(channel).send(argThat(message -> isExpectedCommand(message)));
    }

    private boolean isExpectedCommand(Message<?> message) {
        return "hexapod/ARES-TEST/command".equals(message.getHeaders().get(MqttHeaders.TOPIC))
                && Integer.valueOf(1).equals(message.getHeaders().get(MqttHeaders.QOS))
                && "{\"action\":\"forward\"}".equals(message.getPayload());
    }
}
