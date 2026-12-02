// 공식 발표 (실제 재난 사건과 구분): 기상청 지진정보·기상특보, 행정안전부 긴급재난문자, 산림청 산불 위험예보
// 백엔드: GET /api/v1/dashboard 의 officialFeeds(전국 요약) + /api/v1/disasters/official-notices · disaster-messages · wildfire-risk
// 원칙: 출처별 조회 상태(최신·오래됨·범위 미확인·실패)를 정상 빈 결과와 구분. 수신 지역 배정은 참고용 (영향권·푸시 수신자를 확정하지 않음)
import { ApiError, call, errText, readDisasterData, stamp } from './server';

// 출처별 상태. 목록이 비어 있고 상태가 latest 일 때만 '발표 없음'
export type FeedState = 'latest' | 'stale' | 'unverified' | 'failed' | 'inactive' | 'unsupported' | 'notStarted' | 'loading' | 'partial';
export const FEED_LABEL: Record<FeedState, string> = {
  latest: '최신', stale: '최신 아님', unverified: '수집 범위 미확인', failed: '조회 실패', inactive: '수집 꺼짐', unsupported: '서버 미지원',
  notStarted: '수집 시작 전', loading: '수집 중', partial: '일부만 수집',
};
// 공지(지진·특보) dataStatus · 재난문자 collectionStatus → 상태. 모르는 값은 '범위 미확인' (정상으로 보이지 않게)
const STATE: Record<string, FeedState> = {
  LATEST: 'latest', RECENT_SUCCESS: 'latest', STALE: 'stale', COVERAGE_UNVERIFIED: 'unverified', NOT_STARTED: 'notStarted', RUNNING: 'loading',
  PARTIAL: 'partial', PARTIAL_COVERAGE: 'partial',
  FAILED: 'failed', UNAVAILABLE: 'failed', INACTIVE: 'inactive',
};
const stateOf = (v?: string | null): FeedState => (v && STATE[v]) || 'unverified';

export type OfficialKind = 'earthquake' | 'warning' | 'message';
export type OfficialItem = {
  id: string; kind: OfficialKind; org: string; title: string; body?: string;
  at: string;              // 발표·발송 시각 (기관이 준 시각, 한국 시간)
  collectedAt: string;     // 서버 수집 시각
  region?: string;         // 재난문자 수신 지역 이름 (원문 그대로, 영향권 확정 아님)
  impact?: string;         // 지진: 국내 영향 (원문 문구 기준)
  details?: string[];      // 기상특보: 구역·종류·등급·조치
  detailNote?: string;     // 기상특보 원문(통보문)이 비어 있는 이유
  sourceUrl?: string;
};
export type Feed = { state: FeedState; items: OfficialItem[]; basis?: string; more?: boolean };
export const retainPreviousFeed = (next: Feed, previous: Feed): Feed =>
  ['failed','stale','unverified'].includes(next.state) && !next.items.length && previous.items.length
    ? { ...next, state: 'stale', items: previous.items, basis: previous.basis, more: false } : next;

// 기상청 시각 202612011000 → '12-01 10:00'
const kma = (v: unknown) => {
  const t = String(v ?? '');
  return /^\d{12}/.test(t) ? `${t.slice(4, 6)}-${t.slice(6, 8)} ${t.slice(8, 10)}:${t.slice(10, 12)}` : '-';
};
// 재난문자 시각 '2026/12/01 09:02:04' → '12-01 09:02'
const ymd = (v: unknown) => {
  const m = /^\d{4}[/-](\d{2})[/-](\d{2}) (\d{2}):(\d{2})/.exec(String(v ?? ''));
  return m ? `${m[1]}-${m[2]} ${m[3]}:${m[4]}` : '-';
};
// 기상청 특보 코드표 (백엔드 NoticeSummaryFacts 와 같은 값). 모르는 코드는 '기타'·'미확인'
const WARN_VAR: Record<string, string> = { 1: '강풍', 2: '호우', 3: '한파', 4: '건조', 5: '폭풍해일', 6: '풍랑', 7: '태풍', 8: '대설', 9: '황사', 12: '폭염' };
const GRADE: Record<string, string> = { 0: '주의보', 1: '경보' };
const ACTION: Record<string, string> = { 1: '발표', 2: '해제', 3: '연장', 6: '정정', 7: '변경 발표', 8: '변경 해제' };
// 특보 상세(통보문) 수집 상태: 원문이 비어 있을 때 '없음'과 '아직 못 받음'을 구분
const DETAIL: Record<string, string> = {
  PENDING: '상세 통보문을 아직 받지 못했어요.', NO_EXACT_MATCH: '이 발표와 정확히 맞는 상세 통보문을 찾지 못했어요.',
};
const text = (v: unknown) => (typeof v === 'string' && v.trim() ? v.trim() : typeof v === 'number' ? String(v) : '');
const IMPACT: Record<string, string> = { EXPLICITLY_NONE: '국내 영향 없음 (기상청 발표)', EXPLICITLY_REPORTED: '국내 영향 있음 (기상청 발표)' };

type Raw = Record<string, any>;
function toItem(r: Raw): OfficialItem | null {
  const p: Raw = r.officialPayload ?? {};
  const base = { org: r.organization ?? '출처 미상', collectedAt: stamp(r.collectedAt), sourceUrl: r.sourceUrl ?? undefined };
  if (r.messageId) return {
    ...base, id: r.messageId, kind: 'message', at: ymd(p.CRT_DT),
    title: [p.EMRG_STEP_NM, p.DST_SE_NM].filter(Boolean).join(' · ') || '긴급재난문자', body: p.MSG_CN ?? undefined,
    region: typeof p.RCPTN_RGN_NM === 'string' && p.RCPTN_RGN_NM.trim() ? p.RCPTN_RGN_NM.trim() : undefined,
  };
  if (!r.noticeId) return null;
  if (r.source === 'KMA_EARTHQUAKE') return {
    ...base, id: r.noticeId, kind: 'earthquake', at: kma(p.tmFc),
    title: `${typeof p.mt === 'number' ? `규모 ${p.mt}` : '규모 미상'} · ${p.loc ?? '위치 미상'}${r.earthquakeScope === 'FOREIGN' ? ' (국외)' : ''}`,
    body: typeof p.rem === 'string' ? p.rem : undefined, impact: IMPACT[r.domesticImpact] ?? '국내 영향 미확인',
  };
  // 기상특보: 특보 코드별 한 줄(구역·종류·강도·발표 상태) + 통보문(해당구역·발효시각·내용·참고사항)을 원문으로
  const b: Raw = r.bulletin ?? {};
  const body = [['해당구역', b.t2], ['발효시각', b.t3], ['내용', b.t4], ['참고사항', b.other]]
    .filter(([, v]) => text(v)).map(([k, v]) => `${k}: ${text(v)}`).join('\n');
  return {
    ...base, id: r.noticeId, kind: 'warning', at: kma(p.tmFc),
    title: typeof p.title === 'string' ? p.title.replace(/^\[특보\]\s*/, '') : '기상특보',
    details: (r.warningDetails ?? []).map((d: Raw) => {
      const c: Raw = d.officialCode ?? {};
      return [text(c.areaName), `${WARN_VAR[text(c.warnVar)] ?? '기타'}${GRADE[text(c.warnStress)] ?? '(등급 미확인)'}`, ACTION[text(c.command)] ?? '(조치 미확인)',
        text(c.cancel) === '1' ? '취소됨' : ''].filter(Boolean).join(' · ');
    }),
    body: body || undefined, detailNote: body ? undefined : DETAIL[r.detailStatus] ?? undefined,
  };
}
const items = (rows: unknown) => (Array.isArray(rows) ? rows : []).map(toItem).filter((x): x is OfficialItem => !!x);
const span = (r: Raw) => (r.fromDay && r.toDay ? `${String(r.fromDay).slice(5)} ~ ${String(r.toDay).slice(5)} 발표분` : undefined);

/** 공지 묶음(지진·특보) 응답 → Feed. 서버가 dataStatus 만 준 경우(출처 오류)도 처리 */
const noticeFeed = (r: Raw | undefined): Feed => (!r ? { state: 'failed', items: [] } : {
  state: stateOf(r.dataStatus), items: items(r.notices),
  basis: [r.organization, span(r), r.lastCollectedAt && `마지막 수집 ${stamp(r.lastCollectedAt)}`].filter(Boolean).join(' · ') || undefined,
});
// 재난문자: 수집이 최근 성공이어도 서버가 수집 범위(coverage)를 확인하지 못했다고 하면 '범위 미확인' (빈 목록을 '발표 없음'으로 단정하지 않게)
const messageState = (r: Raw): FeedState => {
  const s = stateOf(r.collectionStatus ?? r.dataStatus);
  return s === 'latest' && r.coverage !== undefined && r.coverage !== 'VERIFIED' ? 'unverified' : s;
};
const messageFeed = (r: Raw | undefined): Feed => (!r ? { state: 'failed', items: [] } : {
  state: messageState(r), items: items(r.messages), more: !!r.hasNext,
  basis: r.lastRunFinishedAt ? `마지막 수집 ${stamp(r.lastRunFinishedAt)}` : span(r),
});
// 산불 위험예보 (위험 예측. 실제 산불 발생 아님)
// collectionStatus = 공급처 최근 수집 실행 상태, dataStatus = 자료 상태 — 둘을 따로 보여 줌
// NOT_COLLECTED(그 지역은 수집하지 않음)·NO_VALID_FORECAST(유효한 예보 없음)를 '위험 없음'으로 보이지 않게 함
const RISK_DATA: Record<string, { label: string; state: FeedState }> = {
  AVAILABLE: { label: '유효한 예보 있음', state: 'latest' },
  EXPIRED: { label: '예보 기간 지남', state: 'stale' },
  NO_VALID_FORECAST: { label: '유효한 예보 없음', state: 'unverified' },
  NOT_COLLECTED: { label: '수집하지 않은 지역', state: 'unverified' },
  FAILED: { label: '수집 실패', state: 'failed' },
  RUNNING: { label: '수집 중', state: 'unverified' },
  NOT_STARTED: { label: '수집 시작 전', state: 'unverified' },
  INACTIVE: { label: '수집 꺼짐', state: 'inactive' },
};
const RUN: Record<string, string> = { SUCCESS: '최근 성공', FAILED: '최근 실패', RUNNING: '실행 중', NOT_STARTED: '시작 전', INACTIVE: '공급처 꺼짐' };
// 지금 수집 중인 지역 (백엔드 안내: 의정부·강릉·안동). 그 밖의 지역은 '미수집'
export const RISK_REGIONS: Record<string, string> = { 41150: '경기 의정부시', 42150: '강원 강릉시', 51150: '강원 강릉시', 47170: '경북 안동시' };
const PHASE: Record<string, string> = { CURRENT: '현재 유효', UPCOMING: '예정', EXPIRED: '지남' };
export type RiskForecast = { code: string; region: string; phase: string; current: boolean; analysisAt: string; validUntil: string; index?: number };
export type WildfireRisk = { state: FeedState; data: string; run: string; forecasts: RiskForecast[]; basis?: string };
const riskFeed = (r: Raw | undefined): WildfireRisk => {
  if (!r) return { state: 'failed', data: '조회 실패', run: '확인 불가', forecasts: [] };
  const d = RISK_DATA[r.dataStatus] ?? { label: '상태 미확인', state: 'unverified' as const };
  const forecasts = (Array.isArray(r.forecasts) ? r.forecasts : []).map((f: Raw): RiskForecast => {
    const code = String(f.regionCode ?? f.officialPayload?.sigucode ?? '');
    const idx = Number(f.officialPayload?.meanavg);
    return { code, region: RISK_REGIONS[code] ?? `지역 코드 ${code || '미상'}`, phase: PHASE[f.phase] ?? '확인 불가', current: f.phase === 'CURRENT' && !f.stale,
      analysisAt: stamp(f.analysisAt), validUntil: stamp(f.validUntil), index: Number.isFinite(idx) ? idx : undefined };
  });
  return { state: d.state, data: d.label, run: RUN[r.collectionStatus] ?? '확인 불가', forecasts,
    basis: r.lastRunFinishedAt ? `마지막 수집 ${stamp(r.lastRunFinishedAt)}` : undefined };
};

// 대시보드 majorDisastersDataStatus = 재난 '사건' 수집 근거 (공식 발표와 별개). 전체 범위가 검증되지 않으면 빈 목록이어도 VERIFIED_EMPTY 가 아님
export const MAJOR_STATUS: Record<string, { label: string; state: FeedState }> = {
  LATEST: { label: '최신', state: 'latest' },
  VERIFIED_EMPTY: { label: '확인된 사건 없음', state: 'latest' },
  NOT_STARTED: { label: '수집 시작 전', state: 'unverified' },
  FAILED: { label: '수집 실패', state: 'failed' },
  PARTIAL: { label: '일부만 수집', state: 'unverified' },
  STALE: { label: '최신 아님', state: 'stale' },
  COVERAGE_UNVERIFIED: { label: '수집 범위 미확인', state: 'unverified' },
  PARTIAL_COVERAGE: { label: '일부 범위만 확인', state: 'unverified' },
  STALE_OR_UNVERIFIED: { label: '최신 아님·범위 미확인', state: 'stale' },
  UNAVAILABLE: { label: '조회 불가', state: 'failed' },
};
export type OfficialFeeds = { earthquakes: Feed; warnings: Feed; messages: Feed; wildfire: WildfireRisk; major?: { label: string; state: FeedState } };
export function retainPreviousOfficialFeeds(next: OfficialFeeds | 'unsupported', previous: OfficialFeeds | 'unsupported') {
  if (next === 'unsupported' || previous === 'unsupported') return next;
  return { ...next, earthquakes: retainPreviousFeed(next.earthquakes, previous.earthquakes),
    warnings: retainPreviousFeed(next.warnings, previous.warnings), messages: retainPreviousFeed(next.messages, previous.messages),
    wildfire: next.wildfire.state === 'failed' && previous.wildfire.forecasts.length
      ? { ...previous.wildfire, state: 'stale' as const, data: '이전 예보', run: next.wildfire.run } : next.wildfire };
}
/**
 * 홈 '공식 발표' 카드: 대시보드의 전국 공식 발표 묶음. 좌표 없이 부름 (officialFeeds 는 위치와 무관한 전국 자료)
 * 각 영역은 따로 판정 (재난 사건 API 가 503 이어도 공식 발표는 그대로 보여 줌)
 * 서버가 officialFeeds 를 주지 않으면(아직 배포 안 된 서버) unsupported
 */
export async function fetchOfficialFeeds(force = false): Promise<OfficialFeeds | 'unsupported'> {
  const r = await readDisasterData<{ officialFeeds?: Raw; majorDisastersDataStatus?: string | null }>('/api/v1/dashboard', force);
  const f = r.officialFeeds;
  if (!f) return 'unsupported';
  const m = r.majorDisastersDataStatus;
  return { earthquakes: noticeFeed(f.earthquakes), warnings: noticeFeed(f.weatherWarnings), messages: messageFeed(f.disasterMessages), wildfire: riskFeed(f.wildfireRisk),
    major: m ? MAJOR_STATUS[m] ?? { label: '상태 미확인', state: 'unverified' } : undefined };
}

// 목록 화면: 서버가 503(OFFICIAL_NOTICE_<상태>)으로 '자료 없음 + 정상 아님'을 알리면 상태로 바꿔 보여 줌. 404 = 이 서버에 없는 기능
const NOTICE_ERR = 'OFFICIAL_NOTICE_';
async function asFeed(load: () => Promise<Feed>): Promise<Feed> {
  try { return await load(); } catch (e) {
    if (e instanceof ApiError && e.code?.startsWith(NOTICE_ERR)) return { state: stateOf(e.code.slice(NOTICE_ERR.length)), items: [] };
    if (e instanceof ApiError && e.status === 404) return { state: 'unsupported', items: [] };
    throw e;
  }
}
export const fetchNotices = (source: 'KMA_EARTHQUAKE' | 'KMA_WARNING', page = 0, force = false) =>
  asFeed(async () => noticeFeed(await readDisasterData(`/api/v1/disasters/official-notices?source=${source}&page=${page}&size=20`, force)));
export const fetchMessages = (page = 0, force = false) =>
  asFeed(async () => messageFeed(await readDisasterData(`/api/v1/disasters/disaster-messages?page=${page}&size=20`, force)));
export const fetchWildfireRisk = async (force = false): Promise<WildfireRisk> => {
  try { return riskFeed(await readDisasterData('/api/v1/disasters/wildfire-risk', force)); } catch (e) {
    if (e instanceof ApiError && e.status === 404) return { state: 'unsupported', data: '서버 미지원', run: '확인 불가', forecasts: [] };
    throw e;
  }
};

// 상세: 공지(지진·특보) 또는 재난문자 한 건 + (공지면) AI 요약. 요약이 실패해도 원문은 보여 줌
export type NoticeSummary = { status: '완료' | '대기' | '실패' | '갱신 대기'; text?: string; at?: string; note?: string };
// RUNNING(생성 중)·RETRY(재시도 대기)도 아직 결과가 없을 뿐 실패가 아님 → '대기'
const SUMMARY: Record<string, NoticeSummary['status']> = { COMPLETED: '완료', PENDING: '대기', RUNNING: '대기', RETRY: '대기', FAILED: '실패', STALE: '갱신 대기' };
export type OfficialDetail = { item: OfficialItem; summary?: NoticeSummary; mapping?: string };
const MAPPING: Record<string, string> = {
  NATIONWIDE_LABEL: '수신 지역이 "전국"으로 표시된 문자예요.',
  CURRENT_HIERARCHY_MATCH: '수신 지역 이름을 현재 행정구역과 맞춰 본 참고 정보예요.',
  UNVERIFIED: '수신 지역을 행정구역과 맞춰 보지 못했어요.',
};
export async function fetchOfficial(kind: OfficialKind, id: string): Promise<OfficialDetail | null> {
  const enc = encodeURIComponent(id);
  const path = kind === 'message' ? `/api/v1/disasters/disaster-messages/${enc}` : `/api/v1/disasters/official-notices/${enc}`;
  const [detail, summary] = await Promise.allSettled([
    call<Raw>(path),
    kind === 'message' ? Promise.resolve(null) : call<Raw>(`/api/v1/disasters/official-notices/${enc}/summary`),
  ]);
  if (detail.status === 'rejected') {
    if (detail.reason instanceof ApiError && (detail.reason.status === 404 || detail.reason.status === 400)) return null;
    throw detail.reason;
  }
  const item = toItem(detail.value);
  if (!item) return null;
  const s = summary.status === 'fulfilled' ? summary.value : null;
  const m = detail.value.recipientMapping;
  // 요약은 원문과 같은 리비전일 때만 보여 줌 (원문이 고쳐졌는데 예전 요약이 남으면 내용이 다를 수 있음)
  const sameRevision = !!s && s.revision != null && detail.value.revision != null && String(s.revision) === String(detail.value.revision);
  return {
    item,
    summary: kind === 'message' ? undefined : s
      ? sameRevision
        ? { status: SUMMARY[s.status] ?? '실패', text: s.summary ?? undefined, at: s.generatedAt ? stamp(s.generatedAt) : undefined }
        : { status: '갱신 대기', note: '원문이 바뀌어 지금 원문에 맞는 요약이 아직 없어요. 아래 공식 원문을 확인하세요.' }
      : { status: '실패', note: summary.status === 'rejected' ? errText(summary.reason) : undefined },
    mapping: m ? `${MAPPING[m.status] ?? MAPPING.UNVERIFIED} 실제 영향 지역이나 알림 수신자를 확정하는 정보는 아니에요.` : undefined,
  };
}
