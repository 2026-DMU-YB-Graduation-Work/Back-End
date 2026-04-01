import { useEffect, useState, useRef } from 'react';
import { Client } from '@stomp/stompjs';
import SockJS from 'sockjs-client';

const ROBOT_ID = 'robot-01';
const WS_URL = 'http://localhost:8080/ws';

export default function useSensorSocket() {
  const [sensorData, setSensorData] = useState(null);
  const [alerts, setAlerts] = useState([]);
  const [connected, setConnected] = useState(false);
  const clientRef = useRef(null);

  useEffect(() => {
    const client = new Client({
      webSocketFactory: () => new SockJS(WS_URL),
      reconnectDelay: 3000,

      onConnect: () => {
        setConnected(true);

        // 센서 데이터 구독
        client.subscribe(`/topic/sensors/${ROBOT_ID}`, (msg) => {
          setSensorData(JSON.parse(msg.body));
        });

        // 생존자 감지 구독
        client.subscribe(`/topic/alert/${ROBOT_ID}`, (msg) => {
          const alert = JSON.parse(msg.body);
          setAlerts(prev => [alert, ...prev].slice(0, 10));
        });
      },

      onDisconnect: () => setConnected(false),
    });

    client.activate();
    clientRef.current = client;

    return () => client.deactivate();
  }, []);

  return { sensorData, alerts, connected };
}