// FS-CHAT-001: AI 재난 대응 안내 — 공식 행동요령 검색 → 근거가 있을 때만 AI 답변, 없으면 기본 행동요령
// C안: 남색 띠 위에 안내 문구, 내 질문은 남색 말풍선, AI 답변은 점선 쿠폰(공식 정보와 구분)
import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, ActivityIndicator, Linking, Pressable, ScrollView, Text, TextInput, View, type ScrollViewInstance } from 'react-native';
import { KeyboardAvoidingView } from 'react-native-keyboard-controller';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { AppSwitch, Badge, Btn, Chip, Header, Icon, notify, useLayout, useTheme } from '../../components/ui';
import { chatReplyDisplay, type ChatSource } from '../../data/chatDisplay';
import { AI_QUESTION_MAX, AiConsent, aiConsentApi, askGuidance, errText, useLoad } from '../../data/server';
import { useApp } from '../../store/AppContext';

// retry = 실패한 답의 원래 질문 (다시 시도 버튼으로 같은 질문을 다시 보냄)
type Msg = { id: number; me: boolean; text: string; sources?: ChatSource[]; fallback?: boolean; failed?: boolean; retry?: string };

function ReplySources({ sources }: { sources: ReturnType<typeof chatReplyDisplay>['sources'] }) {
  const [expanded, setExpanded] = useState(false);
  const { C, s } = useTheme();
  if (!sources.length) return null;
  return (
    <View style={{ marginTop: 4 }}>
      <Pressable accessibilityRole="button" accessibilityState={{ expanded }}
        onPress={() => setExpanded(open => !open)} style={[s.row, { alignSelf: 'flex-start', minHeight: 36, gap: 4 }]}>
        <Icon name={expanded ? 'chevron-up' : 'chevron-down'} size={14} color={C.sub} />
        <Text style={s.small}>출처 확인</Text>
      </Pressable>
      {expanded && sources.map(({ label, url }, index) => (
        <View key={`${label}:${index}`} style={[s.row, { marginTop: 4 }]}>
          <Icon name={url ? 'open-outline' : 'document-text-outline'} size={14} color={url ? C.primary : C.sub} />
          {url
            ? <Text style={[s.muted, { marginTop: 0, color: C.primary, textDecorationLine: 'underline', flexShrink: 1 }]}
                accessibilityRole="link" accessibilityLabel={`출처 ${label}, 공식 누리집 열기`}
                onPress={() => Linking.openURL(url).catch(() => {})}>{label}</Text>
            : <Text style={[s.muted, { marginTop: 0, flexShrink: 1 }]}>{label}</Text>}
        </View>
      ))}
    </View>
  );
}
// 답변 안의 http(s) 주소는 눌러서 열 수 있게 (서버가 공식 발표 원문 주소를 붙여 줄 때가 있음)
const URL_RE = /(https?:\/\/[^\s)]+)/g;
function Linked({ text, style, link }: { text: string; style: object; link: object }) {
  const parts = text.split(URL_RE);
  return (
    <Text style={style} lineBreakStrategyIOS="hangul-word">
      {parts.map((p, i) => (i % 2 === 1
        ? <Text key={i} style={link} accessibilityRole="link" onPress={() => Linking.openURL(p).catch(() => {})}>{p}</Text>
        : p))}
    </Text>
  );
}
const SUGGEST = ['지진이 나면 어떻게 해요?', '집 앞이 침수되고 있어요', '산불 연기가 보여요'];


export default function ChatScreen() {
  const { C, s } = useTheme();
  const { gutter, column } = useLayout();
  const [msgs, setMsgs] = useState<Msg[]>([]);
  const [q, setQ] = useState('');
  const [pending, setPending] = useState(false);
  // 연속 대화: 서버가 답과 함께 준 대화 ID 를 다음 질문에 붙임. 새 대화를 시작하면 비움
  const conversation = useRef<string | undefined>(undefined);
  // 이번 질문에 기준 위치를 함께 보낼지 (사용자가 직접 켬). 위치 동의가 있고 기준 위치를 알 때만 고를 수 있음
  const { locConsent, basePos, location } = useApp();
  const [sendLoc, setSendLoc] = useState(false);
  const session = useRef(0); // 새 대화를 시작한 뒤 도착한 이전 대화의 답은 버림
  // 외부 AI 처리 동의: 동의해야 질문이 외부 AI 로 전달돼 답을 만듦. 아니면 공식 기본 행동요령만
  const consentRes = useLoad('ai-consent', aiConsentApi.get);
  const [consent, setConsent] = useState<AiConsent | null>(null);
  const [saving, setSaving] = useState(false);
  const cs = consent ?? consentRes.data;
  const changeConsent = (on: boolean) => {
    if (saving) return;
    setSaving(true);
    aiConsentApi.set(on).then(setConsent, e => notify(on ? '동의를 저장하지 못했어요' : '동의를 철회하지 못했어요', errText(e))).finally(() => setSaving(false));
  };
  const scroll = useRef<ScrollViewInstance>(null); // RN 0.88: ref 타입은 컴포넌트가 아닌 인스턴스 타입
  const { bottom } = useSafeAreaInsets();
  const alive = useRef(true); // 화면을 떠난 뒤 도착한 답은 버림
  useEffect(() => { // 다시 붙을 때(개발 모드 재실행·Fast Refresh)도 켜 둠 — 꺼진 채 남으면 이후 답을 모두 버림
    alive.current = true;
    return () => { alive.current = false; };
  }, []);

  // 중복 요청 방지: 상태값(pending)은 다음 그리기 때 바뀌어 빠른 연속 탭·Enter 가 둘 다 통과할 수 있음 → ref 로 즉시 막음
  const busy = useRef(false);
  const newChat = () => { conversation.current = undefined; session.current++; busy.current = false; setPending(false); setMsgs([]); setQ(''); };
  // retryOf = 다시 시도한 실패 답의 id (그 답의 버튼을 없애고, 질문 말풍선은 다시 붙이지 않음)
  const ask = (text: string, retryOf?: number) => {
    const t = text.trim().slice(0, AI_QUESTION_MAX);
    if (!t || busy.current) return;
    busy.current = true;
    if (retryOf === undefined) { setMsgs(m => [...m, { id: Date.now(), me: true, text: t }]); setQ(''); }
    else setMsgs(m => m.map(x => (x.id === retryOf ? { ...x, retry: undefined } : x)));
    setPending(true);
    const mine = session.current;
    // 서버가 공식 자료를 검색해 근거가 있을 때만 AI 답변, 없으면 기본 행동요령(FALLBACK). 응답 제한 60초 (askGuidance)
    askGuidance(t, conversation.current, sendLoc && locConsent && basePos ? basePos : undefined).then(({ conversationId, ...a }) => {
      // ID 가 없는 답(철회 중 긴급 안내 등)이면 이전 대화를 끊음 → 재동의 뒤 철회 전 상황으로 돌아가지 않게
      if (mine === session.current) conversation.current = conversationId;
      return { id: Date.now(), me: false, ...a };
    }, e => ({ id: Date.now(), me: false, failed: true, fallback: true, retry: t,
      text: `답변을 받지 못했어요. (${errText(e)})\n위급하면 바로 119에 신고하고 공식 재난문자·방송 안내를 따르세요.` }))
      .then((a: Msg) => {
        if (mine !== session.current) return; // 그사이 새 대화를 시작함
        busy.current = false;
        if (!alive.current) return;
        setMsgs(m => [...m, a]);
        AccessibilityInfo.announceForAccessibility(a.failed ? '답변을 받지 못했어요' : a.fallback ? '기본 행동요령을 안내했어요' : '행동요령 답변이 도착했어요');
        setPending(false);
      });
  };

  return (
    // 키보드 애니메이션과 같은 프레임으로 아래 여백을 늘려 입력창을 키보드 바로 위에 붙임 (iOS·안드로이드 동일)
    // automaticOffset: 헤더 높이 자동 보정. -bottom: 키보드가 하단 바를 덮으므로 그 여백만큼 덜 올림
    <KeyboardAvoidingView style={s.fill} behavior="padding" automaticOffset keyboardVerticalOffset={-bottom}>
      <Header title="재난 행동요령 AI" />
      <ScrollView ref={scroll} bounces={false} overScrollMode="never" contentInsetAdjustmentBehavior="automatic" onContentSizeChange={() => scroll.current?.scrollToEnd()} contentContainerStyle={[column, { paddingVertical: 16, paddingHorizontal: gutter, gap: 12 }]}>
        {/* 헤더와 이어지는 상단 띠 (위로 당겨도 남색이 이어지게 위쪽으로 길게). 아래 끝은 안내 문구 줄이 직접 칠함 (줄 수가 바뀌어도 맞게) */}
        <View style={{ position: 'absolute', left: 0, right: 0, top: -1000, height: 1000, backgroundColor: C.head }} />
        <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center', backgroundColor: C.head, marginHorizontal: -gutter, paddingHorizontal: gutter, marginTop: -16, paddingTop: 16, paddingBottom: 16 }}>
          <Icon name="information-circle" size={18} color={C.headSub} />
          <Text style={[s.muted, { color: C.headSub, flex: 1, marginTop: 0 }]}>행정안전부·소방청·기상청·산림청 공식 자료를 근거로 AI가 안내해요. 위급하면 바로 신고하세요.</Text>
        </View>
        {/* 외부 AI 처리 동의 (조회·동의·철회). 확인 전·실패 시에는 동의했다고 보지 않음 */}
        <View style={[s.card, { gap: 6 }]}>
          <View style={s.row}>
            <Icon name="shield-checkmark-outline" size={18} color={C.sub} />
            <Text style={[s.bold, { flex: 1 }]}>외부 AI 처리 동의</Text>
            {cs && <AppSwitch accessibilityLabel="외부 AI 처리 동의" value={cs.consented} disabled={saving} onValueChange={changeConsent} />}
          </View>
          <Text style={s.small}>
            {consentRes.loading && !cs ? '동의 상태를 확인하는 중…'
              : !cs ? `동의 상태를 확인하지 못했어요. 확인 전에는 기본 행동요령만 안내될 수 있어요. (${consentRes.error ?? ''})`
              : cs.consented ? '동의함 — 질문이 외부 AI로 전달돼 공식 자료를 바탕으로 답을 만들어요. 언제든 끌 수 있어요.'
              : cs.explicitlyDenied ? '철회함 — 질문을 외부 AI로 보내지 않고 공식 기본 행동요령만 안내해요.'
              : '아직 동의하지 않음 — 켜면 질문이 외부 AI로 전달돼요. 끄면 공식 기본 행동요령만 안내해요.'}
          </Text>
          {cs && !cs.processingEnabled && <Text style={[s.small, { color: C.warning }]}>지금은 서버에서 외부 AI 처리가 꺼져 있어 동의와 관계없이 기본 행동요령으로 안내해요.</Text>}
          {!cs && !consentRes.loading && <Btn title="다시 확인" icon="refresh" outline color={C.tabOn} onPress={consentRes.reload} />}
        </View>
        {/* 주변 대피소·지역 날씨 질문용: 서버는 저장된 위치가 아니라 이번 요청의 위치를 씀 */}
        {locConsent && basePos && (
          <View style={[s.card, s.row, { gap: 8 }]}>
            <Icon name="location-outline" size={18} color={C.sub} />
            <Text style={[s.small, { flex: 1 }]}>질문에 기준 위치({location}) 함께 보내기 · 주변 대피소·지역 날씨 안내에만 쓰여요</Text>
            <AppSwitch accessibilityLabel="질문에 기준 위치 함께 보내기" value={sendLoc} onValueChange={setSendLoc} />
          </View>
        )}
        {msgs.length > 0 && (
          <View style={[s.row, { justifyContent: 'flex-end' }]}>
            <Chip text="+ 새 대화 시작" on={false} onPress={newChat} />
          </View>
        )}
        {msgs.length === 0 && (
          <View style={[s.row, { flexWrap: 'wrap' }]}>{SUGGEST.map(x => <Chip key={x} text={x} on={false} onPress={() => ask(x)} />)}</View>
        )}
        {msgs.map(m => {
          if (m.me) return (
          <View key={m.id} style={{ alignSelf: 'flex-end', maxWidth: '85%', backgroundColor: C.navy, borderRadius: 16, borderBottomRightRadius: 4, padding: 12 }}>
            <Text style={[s.body, { color: C.onSign }]} lineBreakStrategyIOS="hangul-word">{m.text}</Text>
          </View>
          );
          const reply = m.failed ? { text: m.text, sources: [] } : chatReplyDisplay(m.text, m.sources);
          return (
          <View key={m.id} style={[s.card, { maxWidth: '92%', borderWidth: 1.5, borderStyle: 'dashed', borderColor: m.fallback ? C.perf : C.tabOn }]}>
            <View style={{ alignSelf: 'flex-start', marginBottom: 6 }}>
              {/* FALLBACK = 서버가 구성한 검증된 기본 안전수칙 (오류 아님). 오류는 '응답 실패'로만 */}
              <Badge text={m.failed ? '응답 실패' : m.fallback ? '검증된 기본 안전수칙' : 'AI 생성 안내'} icon={m.failed ? 'cloud-offline-outline' : m.fallback ? 'book-outline' : 'sparkles'} color={m.failed ? C.danger : m.fallback ? C.sub : C.tabOn} />
            </View>
            {!!reply.text && <Linked text={reply.text} style={s.body} link={{ color: C.primary, textDecorationLine: 'underline' }} />}
            {!!m.retry && <View style={{ marginTop: 8 }}><Btn title="다시 시도" icon="refresh" color={C.navy} onPress={() => ask(m.retry!, m.id)} /></View>}
            <ReplySources sources={reply.sources} />
          </View>
          );
        })}
        {pending && <View style={s.row}><ActivityIndicator color={C.tabOn} /><Text style={s.muted}>공식 자료를 찾고 있어요…</Text></View>}
      </ScrollView>
      <View style={{ paddingTop: 12, paddingHorizontal: Math.max(12, gutter), paddingBottom: 12 + bottom, backgroundColor: C.card, borderTopWidth: 1, borderTopColor: C.border }}>
        {/* 입력줄도 대화와 같은 폭 칸에 (바 배경은 화면 끝까지) */}
        <View style={[s.row, column]}>
        <TextInput accessibilityLabel="재난 대응 질문" style={[s.input, { flex: 1, marginVertical: 0 }]} placeholder="재난 대응 방법을 물어보세요" placeholderTextColor={C.sub}
          value={q} onChangeText={setQ} onSubmitEditing={() => ask(q)} returnKeyType="send" maxLength={AI_QUESTION_MAX} />
        <View style={{ width: 64 }}><Btn title="전송" color={C.navy} onPress={() => ask(q)} /></View>
        </View>
        {/* 제한에 가까워지면 남은 글자 수 안내 (서버도 2,000자를 넘으면 거절) */}
        {q.length > AI_QUESTION_MAX - 200 && <Text style={[s.muted, column, { textAlign: 'right' }]}>{q.length.toLocaleString()}/{AI_QUESTION_MAX.toLocaleString()}자</Text>}
      </View>
    </KeyboardAvoidingView>
  );
}
