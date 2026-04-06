// RobotMap.jsx 전체 교체
import { MapContainer, TileLayer, Marker, Popup, Polyline } from 'react-leaflet';
import 'leaflet/dist/leaflet.css';
import L from 'leaflet';
import { useEffect, useState } from 'react';

import markerIcon2x from 'leaflet/dist/images/marker-icon-2x.png';
import markerIcon from 'leaflet/dist/images/marker-icon.png';
import markerShadow from 'leaflet/dist/images/marker-shadow.png';

// Leaflet 기본 아이콘 버그 수정
delete L.Icon.Default.prototype._getIconUrl;
L.Icon.Default.mergeOptions({
  iconRetinaUrl: markerIcon2x,
  iconUrl: markerIcon,
  shadowUrl: markerShadow,
});

const robotIcon = new L.Icon({
  iconUrl: 'https://cdn-icons-png.flaticon.com/512/2593/2593543.png',
  iconSize: [36, 36],
  iconAnchor: [18, 18],
});

export default function RobotMap({ sensorData }) {
  const [trail, setTrail] = useState([]);

  const lat = sensorData?.latitude ?? 37.501;
  const lng = sensorData?.longitude ?? 127.001;

  useEffect(() => {
    if (sensorData?.latitude) {
      setTrail(prev => [...prev.slice(-100), [sensorData.latitude, sensorData.longitude]]);
    }
  }, [sensorData]);

  return (
    <MapContainer
      center={[lat, lng]}
      zoom={18}
      style={{ height: 400, borderRadius: 12 }}
    >
      <TileLayer
        url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
        attribution="© OpenStreetMap"
      />
      {trail.length > 1 && (
        <Polyline positions={trail} color="#0d6efd" weight={3} opacity={0.6} />
      )}
      <Marker position={[lat, lng]} icon={robotIcon}>
        <Popup>
          🤖 {sensorData?.robotId ?? 'robot-01'}<br />
          생존율: {sensorData?.survivalRate
            ? (sensorData.survivalRate * 100).toFixed(1) + '%'
            : '--'}
        </Popup>
      </Marker>
    </MapContainer>
  );
}