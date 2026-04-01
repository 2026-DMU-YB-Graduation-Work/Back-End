import useSensorSocket from './hooks/useSensorSocket.jsx';
import SensorCard from './components/SensorCard.jsx';
import RobotMap from './components/RobotMap.jsx';

export default function App() {
  const { sensorData, alerts, connected } = useSensorSocket();

  const survival = sensorData?.survivalRate
    ? (sensorData.survivalRate * 100).toFixed(1)
    : null;

  return (
    <div style={{ fontFamily: 'sans-serif', background: '#f0f2f5', minHeight: '100vh', padding: 24 }}>

      {/* 헤더 */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 12, marginBottom: 24 }}>
        <h1 style={{ margin: 0, fontSize: 22 }}>🤖 헥사팟 재난 정찰 대시보드</h1>
        <span style={{
          padding: '4px 12px',
          borderRadius: 20,
          fontSize: 13,
          background: connected ? '#d1e7dd' : '#f8d7da',
          color: connected ? '#0a3622' : '#842029',
        }}>
          {connected ? '● 연결됨' : '○ 연결 끊김'}
        </span>
      </div>

      {/* 센서 카드 */}
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', marginBottom: 24 }}>
        <SensorCard
          label="열화상 온도"
          value={sensorData?.thermalMaxTemp?.toFixed(1)}
          unit="℃"
          warn={sensorData?.thermalMaxTemp > 35}
        />
        <SensorCard
          label="가스 농도"
          value={sensorData?.gasLevel?.toFixed(1)}
          unit="ppm"
          warn={sensorData?.gasLevel > 50}
        />
        <SensorCard
          label="소리"
          value={sensorData?.soundLevel?.toFixed(1)}
          unit="dB"
          warn={sensorData?.soundLevel > 60}
        />
        <SensorCard
          label="전방 거리"
          value={sensorData?.frontDistance}
          unit="cm"
          warn={sensorData?.obstacleWarning}
        />
        <SensorCard
          label="AI 생존율"
          value={survival}
          unit="%"
          warn={survival > 70}
        />
      </div>

      {/* 지도 + 알림 */}
      <div style={{ display: 'grid', gridTemplateColumns: '2fr 1fr', gap: 16 }}>

        {/* 지도 */}
        <div style={{ background: '#fff', borderRadius: 12, padding: 16 }}>
          <h3 style={{ margin: '0 0 12px' }}>📍 로봇 위치</h3>
          <RobotMap sensorData={sensorData} />
          <div style={{ marginTop: 10, fontSize: 13, color: '#6c757d' }}>
            위도: {sensorData?.latitude?.toFixed(6) ?? '--'} &nbsp;|&nbsp;
            경도: {sensorData?.longitude?.toFixed(6) ?? '--'} &nbsp;|&nbsp;
            방향: {sensorData?.heading?.toFixed(1) ?? '--'}°
          </div>
        </div>

        {/* 생존자 알림 */}
        <div style={{ background: '#fff', borderRadius: 12, padding: 16 }}>
          <h3 style={{ margin: '0 0 12px' }}>🚨 생존자 감지 알림</h3>
          {alerts.length === 0 ? (
            <p style={{ color: '#adb5bd', fontSize: 14 }}>감지된 생존자 없음</p>
          ) : (
            alerts.map((a, i) => (
              <div key={i} style={{
                background: '#fff3cd',
                border: '1px solid #ffc107',
                borderRadius: 8,
                padding: '10px 14px',
                marginBottom: 8,
                fontSize: 13,
              }}>
                <strong>생존율 {(a.survivalRate * 100).toFixed(1)}%</strong><br />
                위도: {a.lat?.toFixed(6)}<br />
                경도: {a.lng?.toFixed(6)}<br />
                <span style={{ color: '#6c757d' }}>
                  {new Date(a.timestamp).toLocaleTimeString()}
                </span>
              </div>
            ))
          )}
        </div>
      </div>
    </div>
  );
}