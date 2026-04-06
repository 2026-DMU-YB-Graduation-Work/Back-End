import { useEffect, useRef } from 'react';

const SCALE = 200;  // 1m = 200px
const CENTER = 300; // 캔버스 중심

export default function DeadReckoningMap({ position, heading, trail }) {
  const canvasRef = useRef(null);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    ctx.clearRect(0, 0, 600, 600);

    // 배경 격자
    ctx.strokeStyle = '#e9ecef';
    ctx.lineWidth = 1;
    for (let i = 0; i <= 600; i += 50) {
      ctx.beginPath(); ctx.moveTo(i, 0); ctx.lineTo(i, 600); ctx.stroke();
      ctx.beginPath(); ctx.moveTo(0, i); ctx.lineTo(600, i); ctx.stroke();
    }

    // 축
    ctx.strokeStyle = '#adb5bd';
    ctx.lineWidth = 1.5;
    ctx.beginPath(); ctx.moveTo(CENTER, 0); ctx.lineTo(CENTER, 600); ctx.stroke();
    ctx.beginPath(); ctx.moveTo(0, CENTER); ctx.lineTo(600, CENTER); ctx.stroke();

    // 눈금 라벨 (m 단위)
    ctx.fillStyle = '#6c757d';
    ctx.font = '10px sans-serif';
    for (let m = -2; m <= 2; m++) {
      if (m === 0) continue;
      const px = CENTER + m * SCALE;
      ctx.fillText(`${m}m`, px - 8, CENTER + 14);
      ctx.fillText(`${-m}m`, CENTER + 4, px + 4);
    }

    if (trail.length < 2) return;

    // 이동 궤적
    ctx.beginPath();
    ctx.strokeStyle = '#0d6efd';
    ctx.lineWidth = 2;
    ctx.moveTo(
      CENTER + trail[0].x * SCALE,
      CENTER - trail[0].y * SCALE
    );
    trail.forEach(p => {
      ctx.lineTo(CENTER + p.x * SCALE, CENTER - p.y * SCALE);
    });
    ctx.stroke();

    // 시작점
    ctx.beginPath();
    ctx.arc(CENTER + trail[0].x * SCALE, CENTER - trail[0].y * SCALE, 5, 0, Math.PI * 2);
    ctx.fillStyle = '#198754';
    ctx.fill();

    // 로봇 현재 위치
    const rx = CENTER + position.x * SCALE;
    const ry = CENTER - position.y * SCALE;
    const rad = (heading * Math.PI) / 180;

    // 방향 화살표
    ctx.beginPath();
    ctx.moveTo(rx, ry);
    ctx.lineTo(rx + Math.cos(rad) * 20, ry - Math.sin(rad) * 20);
    ctx.strokeStyle = '#dc3545';
    ctx.lineWidth = 2.5;
    ctx.stroke();

    // 로봇 원
    ctx.beginPath();
    ctx.arc(rx, ry, 10, 0, Math.PI * 2);
    ctx.fillStyle = '#dc3545';
    ctx.fill();
    ctx.strokeStyle = '#fff';
    ctx.lineWidth = 2;
    ctx.stroke();

  }, [position, heading, trail]);

  return (
    <canvas
      ref={canvasRef}
      width={600}
      height={600}
      style={{ border: '1px solid #dee2e6', borderRadius: 12, width: '100%' }}
    />
  );
}