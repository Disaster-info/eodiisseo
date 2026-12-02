// 모의 재난 (테스트·시연 전용). 실제 재난 목록(/api/v1/disasters)과 섞지 않음
// 백엔드: demo 프로필에서만 켜짐 (그 밖의 서버는 404) — feat/demo-disaster 의 DemoDisasterController
//   GET    /api/v1/ops/demo-disasters/regions  (OPS) 활성 시·군·구 목록
//   POST   /api/v1/ops/demo-disasters          (OPS) { type, regionCode } → 201 시작 결과 / 409 이미 진행 중
//   DELETE /api/v1/ops/demo-disasters/{demoId} (OPS) → 204
//   GET    /api/v1/demo-disasters/active       (로그인) { active: 진행 중 모의 재난 | null }
import { ApiError, call } from './server';

export type DemoType = 'EARTHQUAKE' | 'HEAVY_RAIN' | 'WILDFIRE';
export const DEMO_TYPES: { code: DemoType; label: string; icon: 'pulse' | 'rainy' | 'flame' }[] = [
  { code: 'EARTHQUAKE', label: '지진', icon: 'pulse' },
  { code: 'HEAVY_RAIN', label: '호우', icon: 'rainy' },
  { code: 'WILDFIRE', label: '산불', icon: 'flame' },
];
export const demoLabel = (t: string) => DEMO_TYPES.find(x => x.code === t)?.label ?? '모의 재난';
/** 목적격 조사: 마지막 글자에 받침이 있으면 '을', 없으면 '를' (한글이 아니면 '을(를)') */
export const eulReul = (w: string) => {
  const c = w.trim().charCodeAt(w.trim().length - 1);
  if (!(c >= 0xac00 && c <= 0xd7a3)) return `${w}을(를)`;
  return `${w}${(c - 0xac00) % 28 ? '을' : '를'}`;
};

export type DemoRegion = { code: string; name: string; parent?: string };
/** 화면 표시용 지역 이름: '상위 지역 시·군·구' (상위 이름이 없으면 시·군·구만) */
export const regionLabel = (r: DemoRegion) => (r.parent ? `${r.parent} ${r.name}` : r.name);

export type DemoDisaster = { id: string; type: DemoType | string; regionCode: string; regionName: string; title: string; startedAt: number; expiresAt: number };

type RawDemo = { demoId: string; type: string; regionCode: string; regionName: string; title?: string | null; startedAt: string; expiresAt: string; test?: boolean };
// 응답 검증: 필수 값이 없거나 시각을 읽을 수 없으면 버림 (시작·만료를 모르는 배너는 띄우지 않음)
function toDemo(r: RawDemo | null | undefined): DemoDisaster | null {
  if (!r || typeof r.demoId !== 'string' || typeof r.regionName !== 'string') return null;
  const startedAt = Date.parse(r.startedAt), expiresAt = Date.parse(r.expiresAt);
  if (!Number.isFinite(startedAt) || !Number.isFinite(expiresAt)) return null;
  return { id: r.demoId, type: r.type, regionCode: r.regionCode, regionName: r.regionName, title: r.title || `[테스트] 모의 ${demoLabel(r.type)}`, startedAt, expiresAt };
}
/** 아직 끝나지 않았는지 (서버 만료 시각 기준) */
export const isLive = (d: DemoDisaster | null | undefined, now = Date.now()): d is DemoDisaster => !!d && d.expiresAt > now;

/** 404 = 이 서버에서 모의 재난 기능이 꺼져 있음 (demo 프로필 아님) */
export const demoOff = (e: unknown) => e instanceof ApiError && e.status === 404;

export const demoApi = {
  regions: () => call<{ regions: { regionCode: string; regionName: string; parentRegionName?: string | null }[] }>('/api/v1/ops/demo-disasters/regions')
    .then(r => (r.regions ?? []).filter(x => x?.regionCode && x?.regionName)
      .map((x): DemoRegion => ({ code: x.regionCode, name: x.regionName, parent: x.parentRegionName ?? undefined }))),
  /** 진행 중인 모의 재난. 없거나 만료됐으면 null */
  active: () => call<{ active: RawDemo | null }>('/api/v1/demo-disasters/active').then(r => {
    const d = toDemo(r?.active);
    return isLive(d) ? d : null;
  }),
  /** 시작: 성공(201)이면 결과, 이미 진행 중(409)이면 지금 진행 중인 것을 다시 받아 conflict 로 돌려줌 */
  start: async (type: DemoType, regionCode: string): Promise<{ started: DemoDisaster } | { conflict: DemoDisaster | null }> => {
    try {
      const d = toDemo(await call<RawDemo>('/api/v1/ops/demo-disasters', { method: 'POST', body: JSON.stringify({ type, regionCode }) }));
      if (!d) throw new Error('서버 응답에서 모의 재난 정보를 읽지 못했어요. 상태를 다시 확인하세요.');
      return { started: d };
    } catch (e) {
      if (e instanceof ApiError && e.status === 409) return { conflict: await demoApi.active() };
      throw e;
    }
  },
  stop: (id: string) => call<null>(`/api/v1/ops/demo-disasters/${encodeURIComponent(id)}`, { method: 'DELETE' }),
};
