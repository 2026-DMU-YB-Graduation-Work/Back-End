package com.ares.config;

import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.mqtt.core.DefaultMqttPahoClientFactory;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;
import org.springframework.integration.mqtt.inbound.MqttPahoMessageDrivenChannelAdapter;
import org.springframework.integration.mqtt.outbound.MqttPahoMessageHandler;
import org.springframework.integration.mqtt.support.DefaultPahoMessageConverter;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import lombok.extern.slf4j.Slf4j;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;

@Slf4j
@Configuration
public class MqttConfig {

    @Value("${mqtt.broker-url}")
    private String brokerUrl;

    @Value("${mqtt.client-id}")
    private String clientId;

    @Value("${mqtt.username:}")
    private String username;

    @Value("${mqtt.password:}")
    private String password;

    @Value("${mqtt.require-tls:true}")
    private boolean requireTls;

    @Value("${mqtt.require-auth:true}")
    private boolean requireAuth;

    @Value("${mqtt.clean-session:false}")
    private boolean cleanSession;

    @Value("${mqtt.trust-store:}")
    private String trustStore;

    @Value("${mqtt.trust-store-password:}")
    private String trustStorePassword;

    @Value("${mqtt.trust-store-type:PKCS12}")
    private String trustStoreType;

    @Value("${mqtt.topics.sensor}")
    private String sensorTopic;

    @Value("${mqtt.topics.alert}")
    private String alertTopic;

    @Value("${mqtt.topics.status}")
    private String statusTopic;

    @Value("${mqtt.topics.command-result:hexapod/+/command-result}")
    private String commandResultTopic;

    @Bean
    public MqttPahoClientFactory mqttClientFactory() {
        if (requireTls && !(brokerUrl.startsWith("ssl://") || brokerUrl.startsWith("wss://"))) {
            throw new IllegalStateException("운영 MQTT는 ssl:// 또는 wss:// TLS 주소를 사용해야 합니다.");
        }
        boolean hasUsername = username != null && !username.isBlank();
        boolean hasPassword = password != null && !password.isBlank();
        if (hasUsername != hasPassword) {
            throw new IllegalStateException("MQTT username과 password는 함께 설정해야 합니다.");
        }
        if (requireAuth && !hasUsername) {
            throw new IllegalStateException("MQTT 인증 정보가 필요합니다.");
        }
        DefaultMqttPahoClientFactory factory = new DefaultMqttPahoClientFactory();
        MqttConnectOptions options = new MqttConnectOptions();

        options.setServerURIs(new String[]{brokerUrl});
        options.setCleanSession(cleanSession);
        options.setAutomaticReconnect(true);        // 연결 끊기면 자동 재연결
        options.setConnectionTimeout(10);
        options.setKeepAliveInterval(30);

        if (hasUsername) {
            options.setUserName(username);
            options.setPassword(password.toCharArray());
        }
        if (requireTls) {
            options.setHttpsHostnameVerificationEnabled(true);
            if (trustStore != null && !trustStore.isBlank()) {
                options.setSocketFactory(trustStoreSocketFactory());
            }
        }

        factory.setConnectionOptions(options);
        return factory;
    }

    private javax.net.SocketFactory trustStoreSocketFactory() {
        try {
            KeyStore keyStore = KeyStore.getInstance(
                    trustStoreType == null || trustStoreType.isBlank() ? "PKCS12" : trustStoreType);
            char[] passwordChars = trustStorePassword == null
                    ? new char[0] : trustStorePassword.toCharArray();
            try (InputStream input = Files.newInputStream(Path.of(trustStore))) {
                keyStore.load(input, passwordChars);
            }
            TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(keyStore);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustManagers.getTrustManagers(), null);
            return context.getSocketFactory();
        } catch (Exception exception) {
            throw new IllegalStateException("MQTT trust-store를 로드할 수 없습니다: " + trustStore,
                    exception);
        }
    }


    /**
     * 수신 메시지가 흘러들어오는 채널
     * MqttSubscriber 에서 @ServiceActivator 로 이 채널을 리슨함
     */
    @Bean
    public MessageChannel mqttInboundChannel() {
        return new DirectChannel();
    }

    /**
     * MQTT 브로커의 토픽들을 구독하는 어댑터
     * 메시지 수신 시 mqttInboundChannel 로 전달
     */
    @Bean
    @ConditionalOnProperty(name = "mock.enabled", havingValue = "false", matchIfMissing = true)
    public MqttPahoMessageDrivenChannelAdapter mqttInboundAdapter() {
        log.info(
                "MQTT 구독 설정 | broker: {} | clientId: {}-sub | topics: [{}, {}, {}, {}]",
                brokerUrl,
                clientId,
                sensorTopic,
                alertTopic,
                statusTopic,
                commandResultTopic
        );
        MqttPahoMessageDrivenChannelAdapter adapter =
                new MqttPahoMessageDrivenChannelAdapter(
                        clientId + "-sub",
                        mqttClientFactory(),
                        sensorTopic,   // hexapod/+/sensors
                        alertTopic,    // hexapod/+/alert
                        statusTopic,   // hexapod/+/status
                        commandResultTopic
                );

        adapter.setCompletionTimeout(5000);
        adapter.setConverter(new DefaultPahoMessageConverter());
        adapter.setQos(1);                          // QoS 1: 최소 1회 전달 보장
        // Domain/DB processing explicitly acknowledges only after success. A transient
        // transaction failure therefore remains unacknowledged for broker redelivery.
        adapter.setManualAcks(true);
        adapter.setOutputChannel(mqttInboundChannel());
        return adapter;
    }

    @Bean
    public MessageChannel mqttOutboundChannel() {
        return new DirectChannel();
    }

    @Bean
    @ServiceActivator(inputChannel = "mqttOutboundChannel")
    public MessageHandler mqttOutboundHandler() {
        MqttPahoMessageHandler handler =
                new MqttPahoMessageHandler(clientId + "-pub", mqttClientFactory());
        // HTTP 명령 응답 전에 실제 브로커 전송 결과를 확인한다.
        handler.setAsync(false);
        handler.setDefaultQos(1);
        return handler;
    }
}
