// FS-OPS: 관리자 설정 탭 메인의 운영 현황 (운영자 전용, 백엔드 /api/v1/ops/*)
// 운영 상태(+수동 재수집) → 운영 공지 → 재난 데이터 → 오류 로그
// 이용 통계·알림 발송 현황은 백엔드 API 가 없어 보여 주지 않음 (숫자를 지어내지 않음)
import { router, useIsFocused } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, AppState, Pressable, Text, TextInput, View } from 'react-native';
import { Badge, Chip, Empty, Icon, IconName, confirm, notify, useTheme, type Colors } from '../../components/ui';
import { DEMO_TYPES, DemoRegion, DemoType, demoApi, demoLabel, demoOff, eulReul, regionLabel } from '../../data/demo';
import { FEED_LABEL, fetchMessages, fetchNotices, fetchWildfireRisk } from '../../data/official';
import { errText, opsApi, stamp, useLoad } from '../../data/server';
import { DisasterType, TYPES, TYPE_ICON } from '../../data/types';
import { Group, Row } from './rows';

const STATUSES = [['전체', undefined], ['발생', 'OCCURRED'], ['진행중', 'ONGOING'], ['종료', 'ENDED'], ['해제', 'LIFTED']] as const;

// 수집 실행 상태 → 배지. 모르는 값·기록 없음은 정상으로 표시하지 않음
function apiBadge(C: Colors, status: string) {
  if (status === 'SUCCESS') return <Badge text="정상" icon="checkmark-circle" color={C.success} />;
  if (status === 'FAILED') return <Badge text="실패" icon="close-circle" color={C.danger} />;
  if (status === 'RUNNING' || status === 'QUEUED' || status === 'ACCEPTED') return <Badge text="수집 중" color={C.warning} />;
  return <Badge text="확인 불가" color={C.sub} />;
}

function SmallAction({ title, busy, onPress, label }: { title: string; busy: boolean; onPress: () => void; label: string }) {
  const { C, s } = useTheme();
  if (busy) return <ActivityIndicator color={C.primary} accessibilityLabel={`${label} 진행 중`} />;
  return (
    <Pressable onPress={onPress} accessibilityRole="button" accessibilityLabel={label} hitSlop={6}
      style={({ pressed }) => [{ minHeight: 36, paddingHorizontal: 12, borderRadius: 999, justifyContent: 'center', backgroundColor: C.primarySoft }, pressed && s.pressed]}>
      <Text style={[s.small, { color: C.primary, fontWeight: '700' }]}>{title}</Text>
    </Pressable>
  );
}

// 불러오는 중·실패 한 줄
function LoadRow({ loading, error, reload }: { loading: boolean; error?: string; reload: () => void }) {
  const { C } = useTheme();
  if (loading) return <ActivityIndicator color={C.primary} style={{ paddingVertical: 10 }} />;
  if (error) return <Row icon="cloud-offline-outline" title="불러오지 못했어요" sub={error} danger onPress={reload} right={<Badge text="다시 시도" color={C.primary} />} />;
  return null;
}

// 화면 안 확인 상자: 무엇을 하는지 + 취소 / 실행 (브라우저 대화상자를 쓰지 않음)
function AskBox({ text, ok, onOk, onCancel }: { text: string; ok: string; onOk: () => void; onCancel: () => void }) {
  const { C, s } = useTheme();
  return (
    <View accessibilityRole="alert" style={{ marginVertical: 8, padding: 12, borderRadius: 10, borderWidth: 1.5, borderColor: C.warning, gap: 10 }}>
      <Text style={s.bold}>{text}</Text>
      <View style={[s.row, { gap: 8 }]}>
        <Pressable onPress={onCancel} accessibilityRole="button" accessibilityLabel="취소"
          style={({ pressed }) => [{ flex: 1, minHeight: 44, borderRadius: 10, justifyContent: 'center', alignItems: 'center', borderWidth: 1, borderColor: C.border }, pressed && s.pressed]}>
          <Text style={[s.bold, { color: C.sub }]}>취소</Text>
        </Pressable>
        <Pressable onPress={onOk} accessibilityRole="button" accessibilityLabel={ok}
          style={({ pressed }) => [{ flex: 1, minHeight: 44, borderRadius: 10, justifyContent: 'center', alignItems: 'center', backgroundColor: C.primary }, pressed && s.pressed]}>
          <Text style={{ color: '#FFFFFF', fontWeight: '800' }}>{ok}</Text>
        </Pressable>
      </View>
    </View>
  );
}

const REGION_MAX = 30; // 검색 결과를 한 번에 보여 줄 최대 개수 (전국 시·군·구 약 250개)
const at = (ms: number) => stamp(new Date(ms).toISOString());
// 진행 중 조회. 404 = 이 서버에서 모의 재난 기능이 꺼져 있음(demo 프로필 아님) → 'off'
const activeOrOff = () => demoApi.active().catch(e => { if (demoOff(e)) return 'off' as const; throw e; });

/**
 * 모의 재난 (테스트 환경 전용): 유형 + 시·군·구를 골라 시작, 진행 중이면 종료
 * 시작·종료 뒤에는 항상 서버에서 진행 상태를 다시 받아 화면을 맞춤 (다른 운영자가 바꿨을 수 있음)
 */
function DemoSection() {
  const { C, s } = useTheme();
  const active = useLoad('demo-active', activeOrOff);
  const off = active.data === 'off';
  const live = active.data && active.data !== 'off' ? active.data : null;
  const [picking, setPicking] = useState(false); // 시작 폼을 열면 지역 목록을 받음
  const regions = useLoad(picking && !live && !off ? 'demo-regions' : null, demoApi.regions);
  const [type, setType] = useState<DemoType>('EARTHQUAKE');
  const [query, setQuery] = useState('');
  const [region, setRegion] = useState<DemoRegion | null>(null);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState('');
  const reload = active.reload;

  // 만료 시각이 지나면 다시 받아 '진행 중'을 내림 (서버도 만료되면 null 을 줌)
  useEffect(() => {
    if (!live) return;
    const t = setTimeout(() => { reload(); }, Math.max(0, live.expiresAt - Date.now()) + 1000);
    return () => clearTimeout(t);
  }, [live, reload]);
  // 다른 운영자가 시작·종료했을 수 있음 → 이 탭을 보는 동안 30초마다, 탭으로 돌아올 때, 앱으로 돌아올 때 다시 받음
  // (늦게 온 이전 응답은 useLoad 가 버림)
  const focused = useIsFocused();
  const seen = useRef(false);
  useEffect(() => {
    if (!focused) return;
    if (seen.current) reload();
    seen.current = true;
    const timer = setInterval(() => { if (AppState.currentState === 'active') reload(); }, 30_000);
    const sub = AppState.addEventListener('change', st => { if (st === 'active') reload(); });
    return () => { clearInterval(timer); sub.remove(); };
  }, [focused, reload]);

  const words = query.trim().split(/\s+/).filter(Boolean);
  const found = (regions.data ?? []).filter(r => words.every(w => regionLabel(r).includes(w)));

  // 확인·결과·오류를 브라우저 대화상자(window.confirm/alert) 대신 화면 안에 표시
  // (내장 브라우저·카카오톡 인앱 브라우저 등은 대화상자를 막아 confirm 이 바로 '취소'를 돌려줌 → 시작 요청이 아예 나가지 않았음)
  const [ask, setAsk] = useState<null | { kind: 'start' } | { kind: 'stop'; id: string; title: string }>(null);
  const [err, setErr] = useState('');

  const start = () => {
    if (!region || busy) return;
    setErr(''); setResult(''); setAsk({ kind: 'start' });
  };
  const doStart = async () => {
    if (!region) return;
    const name = regionLabel(region);
    setAsk(null); setBusy(true);
    try {
      const r = await demoApi.start(type, region.code);
      if ('started' in r) {
        setResult(`시작했어요 · ${r.started.title} · ${name} · ${at(r.started.expiresAt)} 만료`);
        setPicking(false); setRegion(null); setQuery('');
      } else {
        setErr(r.conflict ? `이미 진행 중인 모의 재난이 있어요 · ${r.conflict.title} · ${r.conflict.regionName} · ${at(r.conflict.expiresAt)} 만료. 먼저 종료하세요.` : '이미 진행 중인 모의 재난이 있어요. 진행 상태를 다시 확인했어요.');
        setPicking(false);
      }
    } catch (e) {
      setErr(`모의 재난을 시작하지 못했어요 · ${errText(e)}`);
    } finally { setBusy(false); reload(); }
  };

  const stop = (id: string, title: string) => { setErr(''); setResult(''); setAsk({ kind: 'stop', id, title }); };
  const doStop = async (id: string) => {
    setAsk(null); setBusy(true);
    try {
      await demoApi.stop(id);
      setResult('모의 재난을 종료했어요.');
    } catch (e) {
      setErr(`모의 재난을 종료하지 못했어요 · ${errText(e)}`);
    } finally { setBusy(false); reload(); }
  };

  const cancelAsk = () => setAsk(null);

  return (
    <Group title="모의 재난 (테스트)">
      <Text style={[s.small, { paddingVertical: 8 }]}>실제 재난 정보·알림과 섞이지 않아요. 로그인한 사용자 홈에 &apos;테스트 재난 · 실제 상황 아님&apos; 배너로만 보여요.</Text>
      <LoadRow loading={active.loading} error={active.error} reload={reload} />
      {off && <Row icon="flask-outline" title="이 서버에서는 쓸 수 없어요" sub="모의 재난은 demo 프로필로 실행한 테스트 서버에서만 켜져요." />}
      {live && (
        <Row icon="flask" title={`진행 중 · ${live.title}`} sub={`${live.regionName} · 시작 ${at(live.startedAt)} · ${at(live.expiresAt)} 만료`}
          right={<SmallAction title="종료" label={`${live.title} 종료`} busy={busy} onPress={() => stop(live.id, live.title)} />} />
      )}
      {ask?.kind === 'stop' && ask.id === live?.id && <AskBox text={`${eulReul(ask.title)} 종료할까요? 사용자 홈의 테스트 배너가 사라져요.`} ok="종료" onOk={() => doStop(ask.id)} onCancel={cancelAsk} />}
      {!!result && <Row icon="checkmark-circle-outline" title={result} />}
      {!!err && <Row icon="alert-circle-outline" title={err} danger onPress={() => setErr('')} right={<Text style={s.small}>닫기</Text>} />}
      {active.data === null && !picking && <Row icon="play-circle-outline" title="모의 재난 시작" sub="재난 유형과 시·군·구를 골라 시작해요" onPress={() => { setPicking(true); setResult(''); setErr(''); setAsk(null); }} />}
      {active.data === null && picking && (
        <View style={{ paddingVertical: 10, gap: 6 }}>
          <Text style={s.bold}>재난 유형</Text>
          <View style={[s.row, { flexWrap: 'wrap' }]}>{DEMO_TYPES.map(t => <Chip key={t.code} text={t.label} on={type === t.code} onPress={() => setType(t.code)} />)}</View>
          <Text style={[s.bold, { marginTop: 6 }]}>시·군·구</Text>
          <TextInput accessibilityLabel="시·군·구 검색" style={[s.input, { marginVertical: 4 }]} placeholder="예: 서울 강남구" placeholderTextColor={C.sub}
            value={query} onChangeText={setQuery} autoCorrect={false} />
          {regions.loading && <ActivityIndicator color={C.primary} style={{ paddingVertical: 10 }} />}
          {regions.error && <Row icon="cloud-offline-outline" title="지역 목록을 불러오지 못했어요" sub={regions.error} danger onPress={regions.reload} right={<Badge text="다시 시도" color={C.primary} />} />}
          {regions.data?.length === 0 && <Empty icon="map-outline" text="선택할 수 있는 시·군·구가 없어요. 서버의 행정구역 자료를 확인하세요." />}
          {!!regions.data?.length && found.length === 0 && <Text style={s.muted}>검색과 맞는 지역이 없어요.</Text>}
          {/* 지역 = 하나만 고르는 라디오 (스크린리더가 선택 상태를 읽도록 role·checked 지정, 이동 화살표 없음) */}
          <View accessibilityRole="radiogroup" accessibilityLabel="시·군·구 선택">
            {found.slice(0, REGION_MAX).map(r => {
              const on = region?.code === r.code;
              return (
                <Pressable key={r.code} onPress={() => setRegion(r)} accessibilityRole="radio" accessibilityState={{ checked: on }} accessibilityLabel={regionLabel(r)}
                  style={({ pressed }) => [s.row, { minHeight: 44, gap: 10, paddingVertical: 6 }, pressed && s.pressed]}>
                  <Icon name={on ? 'radio-button-on' : 'radio-button-off'} size={20} color={on ? C.primary : C.sub} />
                  <Text style={[s.bold, { flex: 1, fontWeight: on ? '800' : '500' }]}>{regionLabel(r)}</Text>
                </Pressable>
              );
            })}
          </View>
          {found.length > REGION_MAX && <Text style={s.muted}>외 {found.length - REGION_MAX}곳 · 검색어로 좁혀 보세요</Text>}
          {ask?.kind === 'start' && region ? (
            <AskBox ok="시작" onOk={doStart} onCancel={cancelAsk}
              text={`${regionLabel(region)}에 모의 ${eulReul(demoLabel(type))} 시작할까요? 로그인한 사용자 홈에 '테스트 재난 · 실제 상황 아님' 배너가 1시간 동안 보여요.`} />
          ) : (
          <View style={[s.row, { gap: 8, marginTop: 6 }]}>
            <Pressable onPress={start} disabled={!region || busy} accessibilityRole="button" accessibilityState={{ disabled: !region || busy }}
              accessibilityLabel={region ? `${regionLabel(region)} 모의 ${demoLabel(type)} 시작` : '시·군·구를 먼저 고르세요'}
              style={({ pressed }) => [{ flex: 1, minHeight: 44, borderRadius: 10, justifyContent: 'center', alignItems: 'center', backgroundColor: region && !busy ? C.primary : C.border }, pressed && s.pressed]}>
              {busy ? <ActivityIndicator color="#FFFFFF" /> : <Text style={{ color: '#FFFFFF', fontWeight: '800' }}>{region ? `${regionLabel(region)} · ${demoLabel(type)} 시작` : '시·군·구를 고르세요'}</Text>}
            </Pressable>
            <SmallAction title="닫기" label="모의 재난 시작 닫기" busy={false} onPress={() => { setPicking(false); setRegion(null); setQuery(''); }} />
          </View>
          )}
        </View>
      )}
    </Group>
  );
}

const DATA_VIEWS = [
  { key: 'incident', label: '재난 사건' },
  { key: 'warning', label: '기상특보' },
  { key: 'earthquake', label: '지진정보' },
  { key: 'message', label: '재난문자' },
  { key: 'risk', label: '산불 위험예보' },
] as const;

// 관리자 공식 발표 보기 (사용자 화면과 같은 API). 상태가 정상이 아니면 빈 목록을 '발표 없음'으로 단정하지 않음
function AdminOfficial({ view }: { view: 'warning' | 'earthquake' | 'message' }) {
  const { C, s } = useTheme();
  const feed = useLoad(`admin-official-${view}`, () => view === 'message' ? fetchMessages(0) : fetchNotices(view === 'warning' ? 'KMA_WARNING' : 'KMA_EARTHQUAKE', 0));
  const label = DATA_VIEWS.find(v => v.key === view)?.label ?? '';
  if (feed.loading || feed.error || !feed.data) return <LoadRow loading={feed.loading} error={feed.error} reload={feed.reload} />;
  const f = feed.data;
  return (
    <>
      <Row icon="document-text-outline" title={`${label} · 공식 발표 (재난 사건 아님)`} sub={[`조회 상태 ${FEED_LABEL[f.state]}`, f.basis].filter(Boolean).join(' · ')}
        right={<Badge text={FEED_LABEL[f.state]} color={f.state === 'latest' ? C.success : C.warning} />} />
      {f.items.length === 0 && <Empty icon="search-outline" text={f.state === 'latest' ? `최근 ${label} 발표가 없어요.` : `확인할 수 있는 ${label}가 없어요. (${FEED_LABEL[f.state]} — 발표가 없다고 단정할 수 없음)`} />}
      {f.items.slice(0, 20).map(it => (
        <Row key={it.id} icon="megaphone-outline" title={it.title} sub={`${it.at} · ${it.org}${it.region ? ` · 수신 ${it.region}` : ''} · 수집 ${it.collectedAt}`}
          onPress={() => router.push(`/official/${it.id}?kind=${it.kind}`)} />
      ))}
      {f.items.length > 20 && <Text style={s.muted}>외 {f.items.length - 20}건 · 재난 목록 화면에서 더 볼 수 있어요</Text>}
    </>
  );
}

// 관리자 산불 위험예보 보기: 자료 상태(dataStatus)와 수집 실행 상태(collectionStatus)를 따로
function AdminRisk() {
  const { C } = useTheme();
  const r = useLoad('admin-risk', fetchWildfireRisk);
  if (r.loading || r.error || !r.data) return <LoadRow loading={r.loading} error={r.error} reload={r.reload} />;
  const d = r.data;
  return (
    <>
      <Row icon="flame-outline" title="산불 위험예보 · 위험 예측 (산불 발생 아님)" sub={`자료 상태 ${d.data} · 수집 실행 ${d.run}${d.basis ? ` · ${d.basis}` : ''}`}
        right={<Badge text={d.data} color={d.state === 'latest' ? C.success : C.warning} />} />
      {d.forecasts.length === 0 && <Empty icon="search-outline" text="받은 예보가 없어요. 예보가 없다는 것이 위험이 없다는 뜻은 아니에요." />}
      {d.forecasts.map(f => (
        <Row key={f.code} icon="location-outline" title={`${f.region} · ${f.phase}`}
          sub={`분석 ${f.analysisAt} · ${f.validUntil}까지${f.index !== undefined ? ` · 위험지수(평균) ${f.index}` : ''}`} />
      ))}
    </>
  );
}

export function AdminSections() {
  const { C, s } = useTheme();
  const [busy, setBusy] = useState<string | null>(null); // 진행 중인 재수집 (한 번에 하나)
  const [type, setType] = useState<DisasterType | '전체'>('전체');
  const [status, setStatus] = useState<(typeof STATUSES)[number][0]>('전체');
  const [openErr, setOpenErr] = useState<number | null>(null); // 펼쳐 본 오류 로그
  const ops = useLoad('status', opsApi.status);
  const sources = useLoad('sources', opsApi.sources);
  const errors = useLoad('errors', opsApi.errors);
  const code = STATUSES.find(x => x[0] === status)?.[1];
  // 재난 데이터 보기: 재난 사건(운영 API) / 기상특보·지진정보·재난문자(공식 발표) / 산불 위험예보 — 섞지 않음
  const [view, setView] = useState<(typeof DATA_VIEWS)[number]['key']>('incident');
  const data = useLoad(view === 'incident' ? `${type}|${status}` : null, () => opsApi.disasters(type === '전체' ? undefined : type, code));

  // 수동 재수집: 서버가 작업을 접수하면(202) 성공. 실제 수집 결과는 상태를 다시 받아 확인
  const recollect = (name: string, label = name) => confirm('다시 수집', `${label} 수집을 지금 요청할까요?`, '요청', async () => {
    setBusy(name);
    try {
      await opsApi.recollect(name);
      notify('수집을 요청했어요', '잠시 뒤 운영 상태에서 결과를 확인하세요.');
    } catch (e) {
      notify('수집 요청 실패', errText(e));
    } finally { setBusy(null); ops.reload(); sources.reload(); }
  });

  return (
    <>
      <Group title="운영 상태">
        <LoadRow loading={ops.loading} error={ops.error} reload={ops.reload} />
        {ops.data && (
          <Row icon="server-outline" title="데이터 환경"
            right={<Badge text={ops.data.mockApiEnabled ? 'Mock API' : '실제 API'} color={ops.data.mockApiEnabled ? C.warning : C.success} />} />
        )}
        {/* 운영 상태 요약 (재수집 버튼은 아래 '수집 공급처'에서 지원하는 곳만) */}
        {ops.data?.apiStatuses.map(a => (
          <Row key={a.apiName} icon="cloud-download-outline" title={a.apiName}
            sub={`마지막 정상 수집 ${a.lastSuccessfulCollectedAt ? stamp(a.lastSuccessfulCollectedAt) : '기록 없음'}`} right={apiBadge(C, a.status)} />
        ))}
      </Group>

      {/* 공급처별 수집 상태 (/ops/collections/sources). 수동 재수집은 서버에 설정이 있고 수집 작업기가 켜진 공급처만 */}
      <Group title="수집 공급처 · 수동 재수집">
        <LoadRow loading={sources.loading} error={sources.error} reload={sources.reload} />
        {sources.data?.length === 0 && <Empty icon="cloud-outline" text="등록된 수집 공급처가 없어요." />}
        {sources.data?.map(src => {
          const run = src.latestRun;
          const can = src.configured && src.workerEnabled;
          const why = !src.workerEnabled ? '수집 작업기 꺼짐' : !src.configured ? '서버 설정(키) 없음' : '';
          return (
            <Row key={src.source} icon="cloud-download-outline" title={src.name ? `${src.name}` : src.source}
              sub={[src.source,
                // 실행 중(끝난 시각 없음)이면 시작 시각 · 진행 중 (저장 건수는 끝난 뒤에만)
                !run ? '최근 실행 기록 없음'
                  : !run.finishedAt ? `최근 실행 ${run.startedAt ? `${stamp(run.startedAt)} 시작` : ''} · 진행 중`
                  : `최근 실행 ${stamp(run.finishedAt)}${run.recordsSaved != null ? ` · 저장 ${run.recordsSaved}건` : ''}${run.errorCode ? ` · ${run.errorCode}` : ''}`,
                `마지막 성공 ${src.lastSuccessAt ? stamp(src.lastSuccessAt) : '기록 없음'}`,
                can ? '' : `수동 재수집 미지원 · ${why}`].filter(Boolean).join('\n')}
              right={(
                <View style={{ alignItems: 'flex-end', gap: 6 }}>
                  {apiBadge(C, run?.status ?? '')}
                  {can && <SmallAction title="다시 수집" label={`${src.name ?? src.source} 다시 수집`} busy={busy === src.source} onPress={() => !busy && recollect(src.source, src.name ?? src.source)} />}
                </View>
              )} />
          );
        })}
      </Group>

      <Group title="알림">
        <Row icon="megaphone-outline" title="운영 공지 보내기" sub="서버 기능 준비 중" onPress={() => router.push('/notice')} />
      </Group>

      <DemoSection />

      <Group title="재난 데이터">
        <View style={{ paddingVertical: 10, gap: 6 }}>
          <View style={[s.row, { flexWrap: 'wrap' }]}>{DATA_VIEWS.map(v => <Chip key={v.key} text={v.label} on={view === v.key} onPress={() => setView(v.key)} />)}</View>
          {view === 'incident' && <>
            <View style={[s.row, { flexWrap: 'wrap' }]}>{(['전체', ...TYPES] as const).map(t => <Chip key={t} text={t} on={type === t} onPress={() => setType(t)} />)}</View>
            <View style={[s.row, { flexWrap: 'wrap' }]}>{STATUSES.map(([t]) => <Chip key={t} text={t} on={status === t} onPress={() => setStatus(t)} />)}</View>
          </>}
        </View>
        {view === 'incident' ? <>
          <Text style={s.small}>재난 사건 = 서버가 검증한 실제 재난. 기관 공식 발표·위험예보는 위 보기에서 따로 봐요.</Text>
          <LoadRow loading={data.loading} error={data.error} reload={data.reload} />
          {data.data?.length === 0 && <Empty icon="search-outline" text="조건에 맞는 데이터가 없어요." />}
          {data.data?.map(d => (
            <Row key={d.id} icon={`${TYPE_ICON[d.type]}-outline` as IconName} title={`${d.type} · ${d.region}`}
              sub={`${d.level ?? '등급 없음'} · ${d.status} · 발생 ${d.occurredAt} · 갱신 ${d.updatedAt}`} onPress={() => router.push(`/disasters/${d.id}`)} />
          ))}
        </> : view === 'risk' ? <AdminRisk /> : <AdminOfficial view={view} />}
      </Group>

      <Group title="오류 로그">
        <LoadRow loading={errors.loading} error={errors.error} reload={errors.reload} />
        {errors.data?.errorLogs.length === 0 && <Empty icon="checkmark-done-outline" text="기록된 오류가 없어요." />}
        {/* 누르면 원인 전체를 펼쳐 봄 (접힌 상태는 한 줄) */}
        {errors.data?.errorLogs.map((e, i) => {
          const title = e.source ?? '출처 미상', cause = `${e.errorType ?? ''}${e.message ? ` · ${e.message}` : ''}`;
          return openErr === i ? (
            <Row key={i} icon="bug-outline" title={title} sub={`${stamp(e.occurredAt)}\n${cause}`} danger onPress={() => setOpenErr(null)} right={<Text style={s.small}>접기</Text>} />
          ) : (
            <Row key={i} icon="bug-outline" title={title} sub={`${stamp(e.occurredAt)} · ${cause.length > 24 ? `${cause.slice(0, 24)}…` : cause}`} danger onPress={() => setOpenErr(i)} />
          );
        })}
      </Group>
    </>
  );
}
