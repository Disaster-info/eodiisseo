// 장소 REST 는 백엔드, 지도 SDK 키만 앱에서 사용
import { api } from './api';

// 지도 SDK 전용 키. 이전 변수 이름(EXPO_PUBLIC_TMAP_APP_KEY)만 넣어 둔 환경도 지도가 사라지지 않게 대체로 읽음
// (Expo 는 process.env.EXPO_PUBLIC_* 를 이 모양 그대로 써야 빌드 때 값을 넣어 줌)
const KEY = process.env.EXPO_PUBLIC_TMAP_MAP_KEY || process.env.EXPO_PUBLIC_TMAP_APP_KEY || '';

// 장소 API 실패 → 사용자 문구 (상태 코드만 그대로 보이지 않게). 장소 API 는 회원당 분당 30회 제한(429)
const placeError = (status: number) => new Error(status === 429 ? '장소 조회 요청이 너무 많아요. 1분 뒤 다시 시도해 주세요.'
  : status === 401 ? '로그인이 만료됐어요. 다시 로그인해 주세요.' : `장소 정보를 확인하지 못했어요. 잠시 후 다시 시도해 주세요. (${status})`);

// 장소(POI) 통합 검색
export type Poi = { id: string; name: string; addr: string; region: string; lat: number; lon: number };

type RawPoi = { id: string; name: string; upperAddrName: string; middleAddrName: string; lowerAddrName: string; latitude: number; longitude: number };

export async function searchPois(keyword: string): Promise<Poi[]> {
  const res = await api(`/api/v1/places/search?${new URLSearchParams({ keyword })}`);
  if (!res.ok) throw placeError(res.status);
  if (res.status === 204) return [];
  const json = await res.json();
  return ((json ?? []) as RawPoi[]).map(p => ({
    id: p.id, name: p.name,
    addr: [p.upperAddrName, p.middleAddrName, p.lowerAddrName].filter(Boolean).join(' '),
    // 앱의 기준 위치 형식(시·도 + 시·군·구)에 맞춤: '수원시 팔달구' → '경기 수원시'
    region: `${p.upperAddrName} ${p.middleAddrName.split(' ')[0]}`,
    lat: Number(p.latitude), lon: Number(p.longitude),
  })).filter(p => validLatLon(p)); // 좌표가 비었거나 숫자가 아닌 장소는 빼고 (0,0 으로 가지 않게)
}
const validLatLon = (c: { lat: number; lon: number }) => Number.isFinite(c.lat) && Number.isFinite(c.lon) && Math.abs(c.lat) <= 90 && Math.abs(c.lon) <= 180 && !(c.lat === 0 && c.lon === 0);

// TMAP 보행자 경로안내 — 도보 기본 경로 그대로 사용 (FS-ROUTE-001)
export type LatLon = { lat: number; lon: number };
export type Place = LatLon & { name: string }; // 장소 검색으로 고른 출발점
export type Route = { meters: number; seconds: number; path: LatLon[] };

/** 두 좌표 사이 직선거리(km) — 하버사인 공식 */
export function distanceKm(a: LatLon, b: LatLon) {
  const rad = (d: number) => (d * Math.PI) / 180;
  const h = Math.sin(rad(b.lat - a.lat) / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(rad(b.lon - a.lon) / 2) ** 2;
  return 2 * 6371 * Math.asin(Math.sqrt(h));
}

// TMAP 주소 지오코딩: '서울 강남구' 같은 지역 이름 → 대표 좌표 (구청·시청 부근). 지역만 고른 지정 위치의 경로 출발점
export async function coordsOf(addr: string): Promise<LatLon> {
  const res = await api(`/api/v1/places/geocode?${new URLSearchParams({ address: addr })}`);
  if (!res.ok) throw placeError(res.status);
  const c = await res.json() as { latitude?: number; longitude?: number } | undefined;
  const out = { lat: Number(c?.latitude), lon: Number(c?.longitude) };
  if (!validLatLon(out)) throw new Error('지역 좌표를 찾지 못했어요');
  return out;
}

// TMAP 리버스 지오코딩: 좌표 → 앱의 기준 위치 형식 '서울 강남구'. 시·도는 전체 이름('서울특별시')으로 와서 줄임
const SIDO: Record<string, string> = {
  서울특별시: '서울', 부산광역시: '부산', 대구광역시: '대구', 인천광역시: '인천', 광주광역시: '광주', 대전광역시: '대전', 울산광역시: '울산',
  세종특별자치시: '세종', 경기도: '경기', 강원특별자치도: '강원', 강원도: '강원', 충청북도: '충북', 충청남도: '충남',
  전북특별자치도: '전북', 전라북도: '전북', 전라남도: '전남', 경상북도: '경북', 경상남도: '경남', 제주특별자치도: '제주',
};
// code = 시·군·구 코드 5자리 (법정동 코드 앞 5자리 = 백엔드 admin_area.area_code 의 VWorld SIG_CD 형식, 예: 강남구 11680)
export async function regionInfoOf({ lat, lon }: LatLon): Promise<{ region: string; code: string }> {
  const q = new URLSearchParams({ latitude: String(lat), longitude: String(lon) });
  const res = await api(`/api/v1/places/reverse-geocode?${q}`);
  if (!res.ok) throw placeError(res.status);
  const info = await res.json() as { cityDo?: string; guGun?: string; legalDongCode?: string } | undefined;
  if (!info?.cityDo) throw new Error('이 위치의 지역을 확인하지 못했어요.');
  const gu = (info.guGun ?? '').split(' ')[0]; // '수원시 팔달구' → '수원시' (POI 검색과 같은 규칙). 세종시는 구가 없음
  return { region: `${SIDO[info.cityDo] ?? info.cityDo}${gu ? ` ${gu}` : ''}`, code: info.legalDongCode ? info.legalDongCode.slice(0, 5) : '' };
}
export const regionOf = async (c: LatLon) => (await regionInfoOf(c)).region;

// TMAP 지도(JavaScript SDK v2)를 띄우는 HTML. 앱은 WebView, 웹은 iframe 으로 같은 HTML 을 그림
// SDK 로더가 document.write 로 본체를 불러오므로 <script> 태그로 문서 안에 직접 넣어야 함
// me = 내 위치 (점 아이콘으로 구분). label = 핀 위 번호 (대피소 목록의 순번과 같게, 1번만 노랑)
export type MapMarker = { lat: number; lon: number; title: string; me?: boolean; label?: string };
export function tmapHtml(markers: MapMarker[], path: LatLon[] = [], lineColor = '#000', zoom = 16) {
  const data = JSON.stringify(markers).replace(/</g, '\\u003c'); // 이름에 </script> 가 있어도 안전하게
  return `<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<style>html,body,#map{margin:0;width:100%;height:100%}</style>
<script src="https://apis.openapi.sk.com/tmap/jsv2?version=1&appKey=${KEY}"></script>
</head><body><div id="map"></div><script>
var markers = ${data};
// 지도 SDK 를 못 불러왔거나(네트워크·앱 키 문제) 표시할 위치가 없으면 안내 문구만 (지도 그리기는 else 안에서만)
if (typeof Tmapv2 === 'undefined' || !markers.length) {
  document.getElementById('map').innerHTML = '<div style="height:100%;display:flex;align-items:center;justify-content:center;text-align:center;padding:16px;box-sizing:border-box;font:15px/1.5 -apple-system,Roboto,sans-serif;color:#4E5B6A;background:#E7EAF0">지도를 불러오지 못했어요.<br>네트워크 상태를 확인해 주세요.</div>';
} else {
var path = ${JSON.stringify(path)};
var map = new Tmapv2.Map('map', { center: new Tmapv2.LatLng(markers[0].lat, markers[0].lon), width: '100%', height: '100%', zoom: ${zoom} });
var ME_ICON = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="22" height="22"><circle cx="11" cy="11" r="8" fill="${lineColor}" stroke="white" stroke-width="3"/></svg>');
// 번호 핀: 노선도의 출구 번호처럼 네모 판 + 아래 꼭지 (1번 = 노랑, 나머지 = 흰색). 아래 꼭지 끝이 실제 위치
function numIcon(n) {
  var svg = '<svg xmlns="http://www.w3.org/2000/svg" width="32" height="40"><path d="M16 39 L9 29 H23 Z" fill="#16191D"/>'
    + '<rect x="1.5" y="1.5" width="29" height="29" rx="6" fill="' + (n === '1' ? '#FFC629' : '#FFFFFF') + '" stroke="#16191D" stroke-width="2.5"/>'
    + '<text x="16" y="22.5" font-size="17" font-weight="900" font-family="-apple-system,Roboto,sans-serif" text-anchor="middle" fill="#111">' + n + '</text></svg>';
  return 'data:image/svg+xml,' + encodeURIComponent(svg);
}
var bounds = new Tmapv2.LatLngBounds();
markers.forEach(function (m) {
  var p = new Tmapv2.LatLng(m.lat, m.lon);
  new Tmapv2.Marker(m.me ? { position: p, map: map, title: m.title, icon: ME_ICON, iconSize: new Tmapv2.Size(22, 22) }
    : m.label ? { position: p, map: map, title: m.title, icon: numIcon(m.label), iconSize: new Tmapv2.Size(32, 40) }
    : { position: p, map: map, title: m.title });
  bounds.extend(p);
});
if (path.length) {
  var line = path.map(function (p) { return new Tmapv2.LatLng(p.lat, p.lon); });
  new Tmapv2.Polyline({ path: line, strokeColor: '${lineColor}', strokeWeight: 6, map: map });
  line.forEach(function (p) { bounds.extend(p); });
}
if (markers.length > 1 || path.length) map.fitBounds(bounds); // 마커·경로가 모두 보이게
}
</script></body></html>`;
}
