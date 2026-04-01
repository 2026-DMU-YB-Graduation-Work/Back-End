import { useRef, useState, useCallback } from 'react';

/**
 * Dead Reckoning (추측 항법)
 * gyroZ(deg/s) × dt(s) → heading 변화
 * heading + speed × dt → (x, y) 위치
 */
export default function useDeadReckoning() {
  const [position, setPosition] = useState({ x: 0, y: 0 });
  const [heading, setHeading] = useState(0);
  const [trail, setTrail] = useState([{ x: 0, y: 0 }]);

  const stateRef = useRef({ x: 0, y: 0, heading: 0, lastTime: null });

  const update = useCallback((sensorData) => {
    if (!sensorData?.gyroZ) return;

    const now = Date.now();
    const dt = stateRef.current.lastTime
      ? Math.min((now - stateRef.current.lastTime) / 1000, 0.5) // 최대 0.5초
      : 0.1;
    stateRef.current.lastTime = now;

    const gyroZ = sensorData.gyroZ;   // deg/s
    const speed = sensorData.speed ?? 0.15;  // m/s

    // 1. 헤딩 갱신 (적분)
    stateRef.current.heading += gyroZ * dt;

    // 2. 위치 갱신 (dead reckoning)
    const rad = (stateRef.current.heading * Math.PI) / 180;
    stateRef.current.x += speed * Math.cos(rad) * dt;
    stateRef.current.y += speed * Math.sin(rad) * dt;

    const newPos = {
      x: stateRef.current.x,
      y: stateRef.current.y,
    };

    setPosition(newPos);
    setHeading(stateRef.current.heading);
    setTrail(prev => [...prev.slice(-300), newPos]);
  }, []);

  // 캘리브레이션: 현재 위치를 (0,0)으로 리셋
  const calibrate = useCallback(() => {
    stateRef.current = { x: 0, y: 0, heading: 0, lastTime: null };
    setPosition({ x: 0, y: 0 });
    setHeading(0);
    setTrail([{ x: 0, y: 0 }]);
  }, []);

  return { position, heading, trail, update, calibrate };
}