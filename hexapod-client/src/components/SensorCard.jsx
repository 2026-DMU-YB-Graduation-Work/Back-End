export default function SensorCard({ label, value, unit, warn }) {
  return (
    <div style={{
      background: warn ? '#fff3cd' : '#f8f9fa',
      border: `2px solid ${warn ? '#ffc107' : '#dee2e6'}`,
      borderRadius: 12,
      padding: '16px 20px',
      textAlign: 'center',
      minWidth: 130,
    }}>
      <div style={{ fontSize: 13, color: '#6c757d', marginBottom: 6 }}>{label}</div>
      <div style={{ fontSize: 28, fontWeight: 700, color: warn ? '#856404' : '#212529' }}>
        {value ?? '--'}
      </div>
      <div style={{ fontSize: 12, color: '#adb5bd' }}>{unit}</div>
    </div>
  );
}