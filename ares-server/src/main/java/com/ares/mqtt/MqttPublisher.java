package com.ares.mqtt;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.messaging.MessageChannel;
import org.springframework.stereotype.Component;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
public class MqttPublisher {

    private static final Pattern ROBOT_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final MessageChannel mqttOutboundChannel;
    private final ObjectMapper objectMapper;


    public boolean publish(String robotId, Object payload) {
        if (robotId == null || !ROBOT_ID_PATTERN.matcher(robotId).matches()) {
            log.error("잘못된 robotId로 MQTT 발행 거부: {}", robotId);
            return false;
        }
        try {
            String topic = "hexapod/" + robotId + "/command";
            String json = objectMapper.writeValueAsString(payload);

            boolean sent = mqttOutboundChannel.send(
                    MessageBuilder.withPayload(json)
                            .setHeader(MqttHeaders.TOPIC, topic)
                            .setHeader(MqttHeaders.QOS, 1)
                            .setHeader(MqttHeaders.RETAINED, false)
                            .build()
            );

            if (!sent) {
                log.error("MQTT 채널이 메시지를 수락하지 않음 | topic: {}", topic);
                return false;
            }
            log.debug("MQTT 발행 | topic: {} | payload: {}", topic, json);
            return true;
        } catch (Exception e) {
            log.error("MQTT 발행 실패 | robotId: {} | error: {}", robotId, e.getMessage(), e);
            return false;
        }
    }
}
