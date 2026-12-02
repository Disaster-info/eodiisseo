// FS-DASH-002: 재난 목록 — 유형·상태 필터, 종료·해제 재난 별도 조회
// C안: 유형·상태 선택은 남색 띠 위 칩 두 줄, 재난은 승차권 한 장씩
// FlatList: 보이는 카드만 그림 + 아래로 내리면 다음 묶음(20건)을 이어서 받음 (재난이 많아도 한 번에 전부 받지 않음)
// 보기: 재난 사건(서버가 검증한 실제 재난) / 기상특보 · 지진정보 · 재난문자(기관 공식 발표) / 산불 위험예보 — 서로 섞어 보여 주지 않음
import { router, useLocalSearchParams } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, FlatList, Platform, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { DisasterCard } from '../../components/disaster';
import { BandTabs, Coupon } from '../../components/ticket';
import { Badge, Btn, Empty, Header, Icon, Page, useLayout, useTheme } from '../../components/ui';
import { FEED_LABEL, Feed, OfficialItem, RISK_REGIONS, WildfireRisk, fetchMessages, fetchNotices, fetchWildfireRisk, retainPreviousFeed } from '../../data/official';
import { DisasterProblem, errText, fetchDisasterPage, sameRegion, useLoad } from '../../data/server';
import { Disaster, DisasterType, TYPES } from '../../data/types';
import { sessionAccount } from '../../data/api';
import { useApp } from '../../store/AppContext';

const TABS = ['전체', ...TYPES];
const STATES = ['발생·진행', '종료·해제'] as const;
const BAND = 172; // 보기 + 유형 + 상태 칩 세 줄
const VIEWS = [
  { value: 'incident', label: '재난 사건' }, { value: 'warning', label: '기상특보' }, { value: 'earthquake', label: '지진정보' },
  { value: 'message', label: '재난문자' }, { value: 'risk', label: '산불 위험예보' },
] as const;
type ViewKey = (typeof VIEWS)[number]['value'];

// key = 이 결과를 받은 필터. run = 조회 세대 번호 (필터를 A→B→A 로 바꾸면 key 는 같아도 run 이 달라 이전 A 의 늦은 응답을 버림)
// page = 다음에 받을 묶음 번호. check = 받은 자료가 최신·전체 범위 확인이 아님
type Loaded = { key: string; run: number; list: Disaster[]; more: boolean; page: number; error?: string; check?: DisasterProblem | null; refreshFailed?: boolean };
const INCIDENT_STATUS: Record<DisasterProblem, string> = {
  unverified: '사건 수집 범위를 확인하지 못했어요.',
  partial: '일부 사건만 수집했어요.',
  notStarted: '사건 수집이 아직 시작되지 않았어요.',
  failed: '일부 사건 정보를 받지 못했어요.',
  stale: '마지막으로 확인한 자료예요. 지금 상황과 다를 수 있어요.',
};
// 묶음 사이에 상태가 바뀌면(발생→진행중) 같은 재난이 두 번 올 수 있어 id 로 하나만 남김
const merge = (list: Disaster[], add: Disaster[]) => {
  const seen = new Set(list.map(d => d.id));
  return [...list, ...add.filter(d => !seen.has(d.id) && !!seen.add(d.id))];
};

export default function DisasterListScreen() {
  const { C, s } = useTheme();
  const { areas, member } = useApp();
  const { gutter, column } = useLayout();
  const { bottom } = useSafeAreaInsets();
  const [type, setType] = useState('전체');
  const [state, setState] = useState<(typeof STATES)[number]>('발생·진행');
  const [retry, setRetry] = useState(0);
  const [res, setRes] = useState<Loaded | null>(null);
  const [moreLoading, setMoreLoading] = useState(false);
  const asked = useLocalSearchParams<{ view?: string }>().view;
  const [selection, setSelection] = useState<{ route: typeof asked; view: ViewKey }>();
  const view = selection && selection.route === asked
    ? selection.view : VIEWS.find(v => v.value === asked)?.value ?? 'incident';
  const ended = state === '종료·해제';
  const account = sessionAccount();
  const key = `${account}|${member?.id}|${type}|${state}`;
  const pageOf = (page: number, force = false) => fetchDisasterPage({ type: type === '전체' ? undefined : type as DisasterType, ended }, page, undefined, force);

  // 필터가 바뀌면 첫 묶음부터. 늦게 온 이전 필터의 응답은 버림. 공식 발표 보기에서는 재난 사건을 받지 않음
  const runs = useRef(0);
  const manual = useRef(0);
  const [refreshing, setRefreshing] = useState(false);
  useEffect(() => {
    if (view !== 'incident' || !member) return;
    let alive = true;
    const run = ++runs.current;
    const force = manual.current !== retry;
    manual.current = retry;
    const current = () => alive && account === sessionAccount();
    pageOf(0, force).then(r => current() && setRes({ key, run, list: merge([], r.items), more: r.more, page: 1, check: r.check }),
      e => current() && setRes(prev => ({ key, run, list: prev?.key === key ? prev.list : [],
        more: false, page: 0, error: errText(e), refreshFailed: true })))
      .finally(() => { if (current()) setRefreshing(false); });
    return () => { alive = false; runs.current = run + 1; };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- key includes account, member and filters.
  }, [key, view, retry]);

  const cur = res?.key === key ? res : null; // null = 첫 묶음을 받는 중
  // 다음 묶음 (실패했으면 그 묶음부터 다시). onEndReached 가 다시 그리기 전에 연달아 와도 한 번만 (ref 로 즉시 막음)
  const fetchingMore = useRef(false);
  const loadMore = (again = false) => {
    if (!cur || refreshing || fetchingMore.current || (!again && (!cur.more || cur.error))) return;
    fetchingMore.current = true; setMoreLoading(true);
    const mine = (p: Loaded | null): p is Loaded => account === sessionAccount() && runs.current === cur.run && p?.run === cur.run && p.page === cur.page;
    pageOf(cur.page, again).then(r => setRes(p => (mine(p) ? { ...p, list: merge(p.list, r.items), more: r.more, page: p.page + 1, error: undefined, check: p.check ?? r.check } : p)),
      e => setRes(p => (mine(p) ? { ...p, error: errText(e) } : p)))
      .finally(() => { fetchingMore.current = false; setMoreLoading(false); });
  };

  const views = <BandTabs label="보기" items={VIEWS.map(v => ({ value: v.value, label: v.label }))} value={view}
    onChange={v => setSelection({ route: asked, view: v as ViewKey })} />;
  if (view !== 'incident') return (
    <View style={s.fill}>
      <Header title="재난 목록" />
      <Page band={64}>
        {views}
        {view === 'risk' ? <RiskView key={key} /> : <FeedView key={`${account}|${member?.id}|${view}`} kind={view} />}
      </Page>
    </View>
  );

  return (
    <View style={s.fill}>
      <Header title="재난 목록" />
      <FlatList
        data={cur?.list ?? []}
        keyExtractor={d => d.id}
        renderItem={({ item: d }) => <DisasterCard d={d} starred={areas.some(a => sameRegion(d.region, a.region))} onPress={() => router.push(`/disasters/${d.id}`)} />}
        onEndReached={() => loadMore()}
        onEndReachedThreshold={0.5}
        refreshing={refreshing}
        onRefresh={() => { setRefreshing(true); setRetry(n => n + 1); }}
        keyboardShouldPersistTaps="handled"
        contentInsetAdjustmentBehavior="automatic"
        // Page 와 같은 모양: 위 끝에서 당겨지지 않게, 가운데 폭 칸 + 카드 사이 간격
        bounces={false} overScrollMode="never" style={Platform.OS === 'web' ? ({ overscrollBehaviorY: 'none' } as object) : undefined}
        contentContainerStyle={[column, { paddingTop: 16, paddingHorizontal: gutter, gap: 12, paddingBottom: 32 + (Platform.OS === 'ios' ? 0 : bottom) }]}
        ListHeaderComponent={
          <View style={{ gap: 12 }}>
            {/* 헤더와 이어지는 남색 띠 (칩 두 줄까지만, 재난 승차권은 띠 아래) */}
            {/* 이 View 는 목록 위 여백(16) 아래에서 시작 → 띠 끝을 Page 와 같은 위치(목록 맨 위 + BAND)에 맞추려고 16 을 뺌 */}
            <View style={{ position: 'absolute', left: -1000, right: -1000, top: -1016, height: 1000 + BAND, backgroundColor: C.head }} />
            {views}
            <BandTabs label="재난 유형" items={TABS.map(t => ({ value: t, label: t }))} value={type} onChange={setType} />
            <BandTabs label="재난 상태" items={STATES.map(t => ({ value: t, label: t }))} value={state} onChange={setState} />
            <Text style={s.small}>재난 사건은 서버가 확인한 실제 재난이에요. 기관 발표 원문은 위 &apos;기상특보·지진정보·재난문자&apos;에서 따로 볼 수 있어요.</Text>
            {ended && <Text style={s.muted}>종료·해제된 재난은 종료 시점부터 90일간 보관돼요.</Text>}
            {cur?.check && (
              <View style={s.row}><Icon name="time-outline" size={16} color={C.warning} />
                <Text style={[s.small, { flex: 1, color: C.warning, fontWeight: '700' }]}>{INCIDENT_STATUS[cur.check]}</Text></View>
            )}
            {!cur && <ActivityIndicator color={C.tabOn} accessibilityLabel="재난 정보를 불러오는 중" />}
            {cur?.list.length === 0 && !cur.error && <Coupon><Empty icon="search-outline" text={cur.check ? '받은 자료에는 조건에 맞는 재난이 없어요.\n하지만 최신·전체 범위로 확인된 자료가 아니라 재난이 없다고 단정할 수 없어요.' : '조건에 맞는 재난 정보가 없어요.'} /></Coupon>}
          </View>
        }
        ListFooterComponent={
          <View style={{ gap: 12 }}>
            {moreLoading && <ActivityIndicator color={C.tabOn} accessibilityLabel="재난 정보를 더 불러오는 중" />}
            {/* 불러오지 못한 것을 '재난 없음'으로 보이지 않게 */}
            {!!cur?.error && <Coupon><Empty icon="cloud-offline-outline" text={`재난 정보를 불러오지 못했어요.\n${cur.error}`} />
              {cur.refreshFailed && cur.list.length > 0 && <Text style={s.small}>위 목록은 마지막 조회 자료예요.</Text>}
              <Btn title="다시 시도" icon="refresh" outline color={C.tabOn} onPress={() => (cur.refreshFailed ? setRetry(n => n + 1) : loadMore(true))} /></Coupon>}
          </View>
        }
      />
    </View>
  );
}

// ── 공식 발표 보기 (기상특보·지진정보·재난문자) ──
// 출처 상태가 최신이 아니면 위에 상태를 먼저 보여 주고, 최신인데 비었을 때만 '발표 없음'
function FeedState({ feed, what }: { feed: Feed; what: string }) {
  const { C, s } = useTheme();
  if (feed.state === 'latest') return feed.basis ? <Text style={s.small}>{feed.basis} · 최신 수집</Text> : null;
  const why = ({
    stale: '최근에 수집되지 않아 지금 발표와 다를 수 있어요.', unverified: '수집 범위를 확인하지 못해 빠진 발표가 있을 수 있어요.',
    failed: '서버가 이 출처를 조회하지 못했어요.', inactive: '서버에서 이 출처의 수집이 꺼져 있어요.', unsupported: '연결된 서버에 아직 없는 기능이에요.',
    notStarted: '아직 수집을 시작하지 않았어요.', loading: '자료를 수집 중이에요.', partial: '일부 범위만 확인했어요.',
  } as Record<Exclude<Feed["state"], "latest">, string>)[feed.state];
  return (
    <View style={[s.row, { alignItems: 'flex-start' }]}>
      <Icon name="alert-circle-outline" size={16} color={C.warning} />
      <Text style={[s.small, { flex: 1, color: C.warning, fontWeight: '700' }]}>{what} · {FEED_LABEL[feed.state]} — {why}{feed.basis ? ` (${feed.basis})` : ''}</Text>
    </View>
  );
}
function OfficialRow({ it }: { it: OfficialItem }) {
  const { C, s } = useTheme();
  return (
    <Coupon onPress={() => router.push({ pathname: "/official/[id]", params: { id: it.id, kind: it.kind } })} head={it.kind === 'message' ? `재난문자 · ${it.org}` : it.org}
      headIcon={it.kind === 'earthquake' ? 'pulse' : it.kind === 'warning' ? 'megaphone-outline' : 'chatbox-ellipses-outline'}
      accessibilityLabel={`공식 발표 ${it.title}, ${it.at}. 자세히 보기`} right={<Icon name="chevron-forward" size={18} color="#FFFFFF" />}>
      <Text style={[s.bold, { fontWeight: '900' }]} lineBreakStrategyIOS="hangul-word">{it.title}</Text>
      {!!it.impact && <Text style={s.small}>{it.impact}</Text>}
      {!!it.body && it.kind === 'message' && <Text style={[s.body, { marginTop: 4 }]} numberOfLines={3} lineBreakStrategyIOS="hangul-word">{it.body}</Text>}
      {!!it.region && <Text style={s.small}>수신 지역 {it.region} (참고용)</Text>}
      <Text style={[s.small, { marginTop: 4, color: C.sub }]}>{it.kind === 'message' ? '발송' : '발표'} {it.at} · 수집 {it.collectedAt}</Text>
    </Coupon>
  );
}
function FeedView({ kind }: { kind: 'warning' | 'earthquake' | 'message' }) {
  const { C } = useTheme();
  const what = kind === 'warning' ? '기상특보' : kind === 'earthquake' ? '지진정보' : '재난문자';
  const load = (page: number, force = false) => (kind === 'message' ? fetchMessages(page, force) : fetchNotices(kind === 'warning' ? 'KMA_WARNING' : 'KMA_EARTHQUAKE', page, force));
  const first = useLoad(kind, force => load(0, force), true, retainPreviousFeed);
  // 더 보기: 다음 묶음을 이어 붙임 (실패하면 그 묶음만 다시)
  // state = 추가로 받은 묶음 중 최신이 아니었던 상태 (항목이 와도 조회 문제는 위 상태 줄에 반영)
  const [extra, setExtra] = useState<{ items: OfficialItem[]; page: number; more: boolean; error?: string; busy?: boolean; state?: Feed['state'] }>({ items: [], page: 1, more: true });
  const next = useRef(0);
  const loaded = first.data;
  const feed = loaded && first.error ? { ...loaded, state: 'stale' as const }
    : loaded && loaded.state === 'latest' && extra.state ? { ...loaded, state: extra.state } : loaded;
  if (first.loading) return <ActivityIndicator color={C.tabOn} accessibilityLabel={`${what}를 불러오는 중`} />;
  if (!feed) return <Coupon><Empty icon="cloud-offline-outline" text={`${what}를 불러오지 못했어요.\n${first.error ?? ''}`} /><Btn title="다시 시도" icon="refresh" outline color={C.tabOn} onPress={first.reload} /></Coupon>;
  // 페이지(LIMIT/OFFSET)를 받는 사이 새 발표가 들어오면 앞 묶음 항목이 다음 묶음에 다시 옴 → 전체를 id 로 한 번만
  const seen = new Set<string>();
  const all = [...feed.items, ...extra.items].filter(x => (seen.has(x.id) ? false : (seen.add(x.id), true)));
  const canMore = extra.more && (kind === 'message' ? !!feed.more : feed.items.length === 20);
  const more = () => {
    const run = ++next.current;
    setExtra(e => ({ ...e, busy: true, error: undefined }));
    load(extra.page).then(r => setExtra(e => run !== next.current ? e :
      // 다음 묶음이 비었는데 출처 상태가 최신이 아니면 '목록 끝'이 아니라 조회 문제 → 같은 묶음을 다시 시도할 수 있게
      r.items.length === 0 && r.state !== 'latest'
        ? { ...e, busy: false, error: `다음 목록을 확인하지 못했어요 (${FEED_LABEL[r.state]}).` }
        : { items: [...e.items, ...r.items], page: e.page + 1, more: kind === 'message' ? !!r.more : r.items.length === 20,
          state: r.state !== 'latest' ? r.state : e.state }),
      err => setExtra(e => run !== next.current ? e : ({ ...e, busy: false, error: errText(err) })));
  };
  return (
    <>
      <FeedState feed={feed} what={what} />
      <Btn title="새로고침" icon="refresh" outline color={C.tabOn} onPress={() => {
        next.current++;
        setExtra({ items: [], page: 1, more: true });
        void first.reload();
      }} />
      {all.length === 0 && <Coupon><Empty icon="document-text-outline" text={feed.state === 'latest' ? `최근 ${what} 발표가 없어요.` : `확인할 수 있는 ${what}가 없어요.\n위 상태 때문에 발표가 없다고 단정할 수 없어요.`} /></Coupon>}
      {all.map(it => <OfficialRow key={it.id} it={it} />)}
      {extra.busy && <ActivityIndicator color={C.tabOn} />}
      {!!extra.error && <Text style={{ color: C.danger }}>더 불러오지 못했어요. {extra.error}</Text>}
      {canMore && !extra.busy && <Btn title="더 보기" icon="chevron-down" outline color={C.tabOn} onPress={more} />}
    </>
  );
}
// ── 산불 위험예보 (산림청): 예보이지 실제 산불 발생이 아님 ──
function RiskView() {
  const { C, s } = useTheme();
  const r = useLoad('risk', fetchWildfireRisk, true);
  if (r.loading) return <ActivityIndicator color={C.tabOn} accessibilityLabel="산불 위험예보를 불러오는 중" />;
  if (!r.data) return <Coupon><Empty icon="cloud-offline-outline" text={`산불 위험예보를 불러오지 못했어요.\n${r.error ?? ''}`} /><Btn title="다시 시도" icon="refresh" outline color={C.tabOn} onPress={r.reload} /></Coupon>;
  const d: WildfireRisk = r.data;
  const named = Object.values(RISK_REGIONS).filter((v, i, a) => a.indexOf(v) === i).join(', ');
  return (
    <Coupon head="산불 위험예보 · 산림청 국립산림과학원" headIcon="flame" right={<Badge text={d.data} color="#FFFFFF" />}>
      <Text style={s.bold}>위험예보는 산불 발생 정보가 아니라 산불이 날 위험을 예측한 자료예요.</Text>
      {/* 자료 상태와 수집 실행 상태를 따로 */}
      <Text style={[s.small, { marginTop: 6 }]}>자료 상태 {d.data} · 수집 실행 {d.run}{d.basis ? ` · ${d.basis}` : ''}</Text>
      {!!r.error && <Text style={s.small}>갱신하지 못했어요. 아래는 마지막 조회 자료예요.</Text>}
      <Btn title="새로고침" icon="refresh" outline color={C.tabOn} onPress={r.reload} />
      {d.forecasts.length === 0 && <Text style={[s.muted, { marginTop: 6 }]}>받은 예보가 없어요. 예보가 없다는 것이 산불 위험이 없다는 뜻은 아니에요.</Text>}
      {d.forecasts.map(f => (
        <View key={f.code} style={{ marginTop: 8 }} accessible>
          <Text style={s.bold}>{f.region} · {f.phase}</Text>
          <Text style={s.small}>분석 {f.analysisAt} · {f.validUntil}까지 유효{f.index !== undefined ? ` · 위험지수(평균) ${f.index}` : ''}</Text>
        </View>
      ))}
      <Text style={[s.small, { marginTop: 8 }]}>지금은 {named}만 수집해요. 그 밖의 지역은 &apos;수집하지 않은 지역&apos;이며, 위험이 없다는 뜻이 아니에요.</Text>
    </Coupon>
  );
}
