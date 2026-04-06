import { useEffect } from 'react';
import useSensorSocket from './hooks/useSensorSocket.jsx';
import useDeadReckoning from './hooks/useDeadReckoning.jsx';
import SensorCard from './components/SensorCard.jsx';
import DeadReckoningMap from './components/DeadReckoningMap.jsx';

export default function App() {
  const { sensorData, alerts, connected } = useSensorSocket();
  const { position, heading, trail, update, calibrate } = useDeadReckoning();

  // 센서 데이터 수신 시 dead reckoning 갱신
  useEffect(() => {
    if (sensorData) update(sensorData);
  }, [sensorData]);

  const survival = sensorData?.survivalRate
    ? (sensorData.survivalRate * 100).toFixed(1)
    : null;

  return (
    <div style={{ fontFamily: 'sans-serif', background: '#f0f2f5', minHeight: '100vh', padding: 24 }}>

      {/* 헤더 */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 12, marginBottom: 24 }}>
        <h1 style={{ margin: 0, fontSize: 22 }}>🤖 헥사팟 재난 정찰 대시보드</h1>
        <span style={{
          padding: '4px 12px', borderRadius: 20, fontSize: 13,
          background: connected ? '#d1e7dd' : '#f8d7da',
          color: connected ? '#0a3622' : '#842029',
        }}>
          {connected ? '● 연결됨' : '○ 연결 끊김'}
        </span>
      </div>

      {/* 센서 카드 */}
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', marginBottom: 24 }}>
        <SensorCard label="열화상 온도" value={sensorData?.thermalMaxTemp?.toFixed(1)} unit="℃" warn={sensorData?.thermalMaxTemp > 35} />
        <SensorCard label="가스 농도"   value={sensorData?.gasLevel?.toFixed(1)}      unit="ppm" warn={sensorData?.gasLevel > 50} />
        <SensorCard label="소리"        value={sensorData?.soundLevel?.toFixed(1)}     unit="dB"  warn={sensorData?.soundLevel > 60} />
        <SensorCard label="전방 거리"   value={sensorData?.frontDistance}              unit="cm"  warn={sensorData?.obstacleWarning} />
        <SensorCard label="AI 생존율"   value={survival}                               unit="%"   warn={survival > 70} />
        <SensorCard label="각속도(Z)"   value={sensorData?.gyroZ?.toFixed(2)}          unit="°/s" warn={Math.abs(sensorData?.gyroZ) > 25} />
        <SensorCard label="속력"        value={sensorData?.speed?.toFixed(2)}          unit="m/s" />
      </div>

      {/* 지도 + 알림 */}
      <div style={{ display: 'grid', gridTemplateColumns: '2fr 1fr', gap: 16 }}>

        {/* Dead Reckoning 지도 */}
        <div style={{ background: '#fff', borderRadius: 12, padding: 16 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
            <h3 style={{ margin: 0 }}>📍 추정 위치 (Dead Reckoning)</h3>
            <button
              onClick={calibrate}
              style={{
                padding: '6px 16px', borderRadius: 8, border: 'none',
                background: '#0d6efd', color: '#fff', cursor: 'pointer', fontSize: 13,
              }}
            >
              🎯 캘리브레이션 (원점 리셋)
            </button>
          </div>
          <DeadReckoningMap position={position} heading={heading} trail={trail} />
          <div style={{ marginTop: 10, fontSize: 13, color: '#6c757d' }}>
            추정 X: <strong>{position.x.toFixed(3)}m</strong> &nbsp;|&nbsp;
            추정 Y: <strong>{position.y.toFixed(3)}m</strong> &nbsp;|&nbsp;
            방향각: <strong>{(heading % 360).toFixed(1)}°</strong> &nbsp;|&nbsp;
            경로 점: <strong>{trail.length}</strong>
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
                background: '#fff3cd', border: '1px solid #ffc107',
                borderRadius: 8, padding: '10px 14px', marginBottom: 8, fontSize: 13,
              }}>
                <strong>생존율 {(a.survivalRate * 100).toFixed(1)}%</strong><br />
                감지 시각: {new Date(a.timestamp).toLocaleTimeString()}
              </div>
            ))
          )}
        </div>
      </div>
    </div>
  );
}