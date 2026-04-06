package com.ares.mqtt;

import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.stereotype.Component;

@Component
public class MqttSubscriber {

    @ServiceActivator(inputChannel = "mqttInputChannel")
    public void handleMessage(String payload) {
        System.out.println("\n[수신 성공!] ========================");
        System.out.println("내용: " + payload);
        System.out.println("====================================\n");
    }
}