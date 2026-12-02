// 공식 발표 상세 (기상특보·지진정보·긴급재난문자) — 실제 재난 사건(재난 상세)과 구분되는 기관 발표 원문
// 순서: 발표 승차권(분류·시각·출처) → AI 요약(공지만, 점선으로 공식 정보와 구분) → 원문 → 출처 링크
import { ActivityIndicator, Linking, Text, View } from 'react-native';
import { Coupon, Field, Perf } from '../../components/ticket';
import { Badge, Btn, Header, Label, Page, useTheme } from '../../components/ui';
import { NoticeSummary, OfficialKind, fetchOfficial } from '../../data/official';
import { useLoad } from '../../data/server';

const KIND: Record<OfficialKind, { title: string; icon: 'megaphone-outline' | 'pulse' | 'chatbox-ellipses-outline' }> = {
  warning: { title: '기상특보', icon: 'megaphone-outline' }, earthquake: { title: '지진정보', icon: 'pulse' }, message: { title: '긴급재난문자', icon: 'chatbox-ellipses-outline' },
};

function SummaryBody({ s: sum }: { s: NoticeSummary }) {
  const { C, s } = useTheme();
  switch (sum.status) {
    case '완료': return <Text style={s.body} lineBreakStrategyIOS="hangul-word">{sum.text}</Text>;
    case '대기': return <View style={s.row}><ActivityIndicator color={C.primary} /><Text style={[s.muted, { flex: 1 }]}>요약을 아직 만들지 않았어요. 아래 공식 원문을 확인하세요.</Text></View>;
    case '갱신 대기': return (
      <>
        {/* note 가 있으면 원문·요약 리비전이 달라 요약을 숨긴 경우 (예전 요약을 보여 주지 않음) */}
        <Text style={[s.muted, { color: C.warning, marginBottom: 6 }]}>{sum.note ?? '원문이 바뀌어 새 요약을 기다리고 있어요. 아래는 이전 원문 기준 요약이에요.'}</Text>
        {!sum.note && !!sum.text && <Text style={[s.body, { color: C.sub }]}>{sum.text}</Text>}
      </>
    );
    default: return <Text style={s.muted}>요약을 받지 못했어요.{sum.note ? ` (${sum.note})` : ''} 아래 공식 원문을 확인하세요.</Text>;
  }
}

export default function OfficialDetailScreen({ id, kind }: { id: string; kind: OfficialKind }) {
  const { C, s } = useTheme();
  const res = useLoad(id ? `${kind}:${id}` : null, () => fetchOfficial(kind, id));
  const title = KIND[kind].title;
  if (res.loading) return <View style={s.fill}><Header title={title} /><ActivityIndicator style={{ marginTop: 40 }} color={C.tabOn} accessibilityLabel="공식 발표를 불러오는 중" /></View>;
  if (res.error) return (
    <View style={s.fill}><Header title={title} />
      <Page><Text style={s.center}>공식 발표를 불러오지 못했어요.{'\n'}{res.error}</Text><Btn title="다시 시도" icon="refresh" color={C.navy} onPress={res.reload} /></Page>
    </View>
  );
  const d = res.data;
  if (!d) return <View style={s.fill}><Header title={title} /><Text style={s.center}>공식 발표를 찾을 수 없어요.</Text></View>;
  const it = d.item;
  return (
    <View style={s.fill}>
      <Header title={title} />
      <Page>
        <Coupon head={`공식 발표 · ${title}`} headIcon={KIND[kind].icon} right={<Text style={[s.small, { color: '#FFFFFF', fontWeight: '700' }]}>재난 사건 아님</Text>}>
          <Text style={[s.h2, { fontWeight: '900' }]} lineBreakStrategyIOS="hangul-word">{it.title}</Text>
          {!!it.impact && <Text style={[s.bold, { marginTop: 4 }]}>{it.impact}</Text>}
          {it.details?.map(x => <Text key={x} style={s.body}>{x}</Text>)}
          {!!it.region && <Text style={[s.body, { marginTop: 4 }]}>수신 지역 · {it.region}</Text>}
          <Perf />
          <View style={[s.row, { gap: 12 }]}>
            <Field label={kind === 'message' ? '발송' : '발표'} value={it.at} mono />
            <Field label="서버 수집" value={it.collectedAt} mono />
          </View>
          <Text style={[s.small, { marginTop: 6 }]}>출처 · {it.org}</Text>
          {!!d.mapping && <Text style={[s.small, { marginTop: 4, color: C.warning }]}>{d.mapping}</Text>}
        </Coupon>

        {d.summary && (
          <Coupon dashed>
            <View style={[s.row, { marginBottom: 6 }]}>
              <Label icon="sparkles" text="AI 요약" color={C.tabOn} />
              <View style={{ marginLeft: 'auto', marginBottom: 6 }}><Badge text={d.summary.status === '완료' ? 'AI 생성' : d.summary.status} color={C.tabOn} /></View>
            </View>
            <SummaryBody s={d.summary} />
            <Text style={[s.muted, { marginTop: 8 }]}>AI 요약은 참고용이며 공식 발표 원문을 대체하지 않아요.{d.summary.at ? ` · 생성 ${d.summary.at}` : ''}</Text>
          </Coupon>
        )}

        <Coupon head={`공식 원문 · ${it.org}`} headIcon="document-text">
          {it.body ? <Text style={s.body} selectable lineBreakStrategyIOS="hangul-word">{it.body}</Text>
            : <Text style={s.muted}>{it.detailNote ?? '원문 본문이 없는 발표예요.'} 위 제목과 시각을 기준으로 확인하세요.</Text>}
        </Coupon>
        {!!it.sourceUrl && <Btn title="제공 기관 자료 안내 열기" icon="open-outline" outline color={C.tabOn} onPress={() => Linking.openURL(it.sourceUrl!).catch(() => {})} />}
      </Page>
    </View>
  );
}
