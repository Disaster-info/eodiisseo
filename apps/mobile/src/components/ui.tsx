// 공통 UI 컴포넌트 + 스타일
import { ComponentProps, ReactNode, createContext, useContext, useState, useSyncExternalStore } from 'react';
import { ActionSheetIOS, Alert, Modal, Platform, Pressable, PressableProps, ScrollViewProps, StyleSheet, Switch, SwitchProps, Text, View, useWindowDimensions } from 'react-native';
import { Ionicons } from '@react-native-vector-icons/ionicons';
import { Stack } from 'expo-router';
import { KeyboardAwareScrollView } from 'react-native-keyboard-controller';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { Impact, Level } from '../data/types';

export { Ionicons as Icon };
export type IconName = ComponentProps<typeof Ionicons>['name'];

// 도로표지 팔레트 — 바탕은 중립 회색, 색은 표지판(상태·대피 안내)에만.
// 표지판: sign = 판 색, signInk = 판 위 글자색, signLine = 판 테두리(빨강·청색·녹색은 안쪽, 노랑은 바깥). 글자/바탕 대비 4.5:1 이상
// 반응형 폭 (Page·위치 동의·챗봇·헤더·탭 바가 함께 씀). 웹·앱(휴대폰·태블릿·가로 화면) 같은 규칙:
// 폭 제한 없이 화면을 따라 넓어지고 좌우 여백만 화면 크기별로 고정 (768 미만 16 · 1024 미만 32 · 그 이상 48)
// gutter = 본문 좌우 여백, column = 가운데 칸 스타일
export function useLayout() {
  const { width } = useWindowDimensions();
  const gutter = width >= 1024 ? 48 : width >= 768 ? 32 : 16;
  return { gutter, column: { width: '100%', alignSelf: 'center' } as const };
}
const SIGN = { blue: '#0B5CAD', green: '#0E7A4F', red: '#D7261E', yellow: '#F5C400' };
const SIGN_INK = { blue: '#FFFFFF', green: '#FFFFFF', red: '#FFFFFF', yellow: '#16181B' };
const SIGN_LINE = { blue: '#FFFFFF', green: '#FFFFFF', red: '#FFFFFF', yellow: SIGN.yellow };
// 다크 모드 표지판 = '어두운 면': 원색 판은 어두운 화면에서 눈부셔서 어두운 색면 + 밝은 색 글자 + 색 테두리로 (네 판 모두 판 밝기 1.2~1.3 으로 맞춤)
// 글자/판 대비: 경보 9.02 · 주의보 9.46 · 정보 8.68 · 대피 8.73
const DARK_SIGN = {
  sign: { blue: '#172A40', green: '#13301F', red: '#3A1D1B', yellow: '#33290F' },
  signInk: { blue: '#A9CBF2', green: '#93D9B6', red: '#FFB4AC', yellow: '#F0CF6E' },
  signLine: { blue: '#3F7FC6', green: '#2F9466', red: '#C4473F', yellow: '#B8932E' },
};
const LIGHT = {
  primary: '#0B5CAD', fill: '#0B4A6B', primarySoft: '#DCE8F6', noticeText: '#0A4C8F', // primary: 글자·아이콘, fill: 흰 글자를 얹는 버튼·선택 칩·스위치 바탕 (페트롤 블루)
  danger: '#B3201A', dangerSoft: '#FBE6E4', dangerText: '#B3201A',
  warning: '#8A5A00', success: '#0E7A4F',
  text: '#16181B', sub: '#4E5B6A', border: '#D3DEEA', bg: '#E7EAF0', card: '#FFFFFF', // bg: C안(탑승권) 회청색 바탕
  bar: '#FFFFFF', barBorder: '#D3DEEA',
  rim: '#000000', // 아이콘·배지 테두리: 색이 바탕과 비슷해도 경계가 보이게 (바탕 대비 17.8:1)
  sign: SIGN, signInk: SIGN_INK, signLine: SIGN_LINE, onSign: '#FFFFFF',
  // C안(탑승권): navy = 승차권 머리 띠·채운 버튼 색(페트롤 블루로 통일), 고정폭 숫자색, 절취선 / B안(노선도): 노선 녹색, 출구 번호 노랑
  navy: '#0B4A6B', carbon: '#4A3C8C', perf: '#C3CAD6',
  // 화면 상단(헤더 + 본문 위 띠) = 페트롤 블루. headSub = 띠 위 보조 글자, headLine = 띠 위 칩 테두리
  head: '#0B4A6B', headSub: '#CFE3EE', headLine: '#4C82A3',
  line: '#00A05A', exit: '#FFC629', tabOn: '#0B4A6B', // tabOn: 선택된 탭·테두리 버튼 글자색
};
const DARK: typeof LIGHT = {
  primary: '#7DB2EC', fill: '#1F67B5', primarySoft: '#16263A', noticeText: '#A9CBF2',
  danger: '#FF8F85', dangerSoft: '#3A1A18', dangerText: '#FFB0A8',
  warning: '#F2C230', success: '#5FC89A',
  text: '#EDEEEC', sub: '#A3A8AE', border: '#30353A', bg: '#121416', card: '#1C1F22',
  bar: '#1C1F22', barBorder: '#30353A',
  rim: '#C9CED6', // 어두운 하얀색 (바탕 대비 11.7:1)
  ...DARK_SIGN, onSign: '#FFFFFF',
  navy: '#0B4A6B', carbon: '#B9AEF0', perf: '#3A4048',
  head: '#0B4A6B', headSub: '#CFE3EE', headLine: '#4C82A3',
  line: '#2F9466', exit: '#FFC629', tabOn: '#7DB2EC',
};
export type Colors = typeof LIGHT;

// 위험수준 = 도로표지 종류: 정보는 청색 안내, 주의보는 노란 주의표지, 경보는 빨간 규제표지 (색 + 아이콘 모양 + 글자)
export const LEVEL_TONE = { 경보: 'red', 주의보: 'yellow', 정보: 'blue' } as const;
export const levelFill = (C: Colors, l: Level) => C.sign[LEVEL_TONE[l]];
export const levelInk = (C: Colors, l: Level) => C.signInk[LEVEL_TONE[l]];
export const impactColor = (C: Colors, i: Impact) =>
  i === '영향지역 포함' ? C.danger : i === '영향지역 밖' ? C.success : C.sub;

const shadow = Platform.select({
  web: { boxShadow: '0 1px 3px rgba(22,24,27,0.08)' },
  default: { shadowColor: '#16181B', shadowOpacity: 0.08, shadowRadius: 6, shadowOffset: { width: 0, height: 2 }, elevation: 1 },
});

// 테마: 루트 레이아웃이 AppThemeProvider 로 라이트/다크를 내려주고, 화면·부품은 useTheme() 으로 C(색)·s(스타일)를 읽음
const THEMES = { light: { C: LIGHT, s: makeStyles(LIGHT), dark: false }, dark: { C: DARK, s: makeStyles(DARK), dark: true } };
const ThemeCtx = createContext(THEMES.light);
export const AppThemeProvider = ({ dark, children }: { dark: boolean; children: ReactNode }) =>
  <ThemeCtx.Provider value={dark ? THEMES.dark : THEMES.light}>{children}</ThemeCtx.Provider>;
export const useTheme = () => useContext(ThemeCtx);

// 확인·알림 대화상자. 앱은 시스템 Alert, 웹은 앱 안 대화상자(DialogHost)
// 웹에서 window.confirm/alert 를 쓰지 않는 이유: 앱 내장 브라우저·카카오톡 인앱 브라우저 등은 대화상자를 막아
// confirm 이 창도 없이 바로 '취소'를 돌려줌(로그아웃·탈퇴·그룹 나가기 등이 아무 반응 없이 안 됨), alert 는 아무것도 안 보임
// 요청은 줄을 세워 하나씩 보여 줌 (연달아 난 오류도 잃지 않음). 화면을 옮겨도 루트의 DialogHost 가 계속 보여 줌
type Dialog = { id: number; title: string; message: string; ok?: { text: string; onOk: () => void } };
let dialogs: Dialog[] = [];
let dialogSeq = 0;
const dialogSubs = new Set<() => void>();
const emitDialogs = () => dialogSubs.forEach(f => f());
const pushDialog = (d: Omit<Dialog, 'id'>) => { dialogs = [...dialogs, { ...d, id: ++dialogSeq }]; emitDialogs(); };
const closeDialog = (id: number) => { dialogs = dialogs.filter(d => d.id !== id); emitDialogs(); };

/** 확인 후 실행: '확인'을 누를 때만 onOk 를 한 번 실행 (취소·닫기·Esc 는 실행 안 함) */
export function confirm(title: string, message: string, okText: string, onOk: () => void) {
  if (Platform.OS === 'web') return pushDialog({ title, message, ok: { text: okText, onOk } });
  Alert.alert(title, message, [{ text: '취소', style: 'cancel' }, { text: okText, style: 'destructive', onPress: onOk }]);
}
/** 알림: 사용자가 닫을 때까지 보여 줌 */
export function notify(title: string, message = '') {
  if (Platform.OS === 'web') return pushDialog({ title, message });
  Alert.alert(title, message);
}

/** 웹 전용 앱 안 대화상자. 루트 레이아웃에 한 번만 둠 (앱은 시스템 Alert 를 쓰므로 아무것도 그리지 않음) */
export function DialogHost() {
  const { C, s } = useTheme();
  const d = useSyncExternalStore(f => { dialogSubs.add(f); return () => { dialogSubs.delete(f); }; }, () => dialogs[0]);
  if (Platform.OS !== 'web' || !d) return null;
  const ok = () => { closeDialog(d.id); d.ok?.onOk(); };
  const btn = { flex: 1, minHeight: 46, borderRadius: 10, justifyContent: 'center' as const, alignItems: 'center' as const };
  return (
    <Modal visible transparent animationType="fade" onRequestClose={() => closeDialog(d.id)}>
      <View style={{ flex: 1, backgroundColor: 'rgba(0,0,0,0.45)', justifyContent: 'center', alignItems: 'center', padding: 20 }}>
        <View role="alertdialog" aria-modal aria-label={d.title}
          style={{ width: '100%', maxWidth: 420, backgroundColor: C.card, borderRadius: 16, padding: 20, gap: 10 }}>
          <Text style={[s.bold, { fontSize: 18 }]}>{d.title}</Text>
          {!!d.message && <Text style={[s.muted, { color: C.text }]}>{d.message}</Text>}
          <View style={[s.row, { gap: 8, marginTop: 8 }]}>
            {d.ok && (
              <Pressable onPress={() => closeDialog(d.id)} accessibilityRole="button" accessibilityLabel="취소"
                style={({ pressed }) => [btn, { borderWidth: 1, borderColor: C.border }, pressed && s.pressed]}>
                <Text style={[s.bold, { color: C.sub }]}>취소</Text>
              </Pressable>
            )}
            <Pressable onPress={ok} accessibilityRole="button" accessibilityLabel={d.ok ? d.ok.text : '확인'}
              style={({ pressed }) => [btn, { backgroundColor: C.primary }, pressed && s.pressed]}>
              <Text style={{ color: '#FFFFFF', fontWeight: '800', fontSize: 16 }}>{d.ok ? d.ok.text : '확인'}</Text>
            </Pressable>
          </View>
        </View>
      </View>
    </Modal>
  );
}

// 행마다 붙는 보조 동작(이름 변경·삭제 등)을 '…' 버튼 하나로 모음. 작은 글자 링크를 나란히 두지 않음
// iOS 는 시스템 액션 시트, 안드로이드·웹은 아래에서 올라오는 시트 (Alert 는 버튼 3개까지라 부족)
export type MenuItem = { text: string; onPress: () => void; destructive?: boolean };
export function ActionMenu({ title, items }: { title: string; items: MenuItem[] }) {
  const { C, s } = useTheme();
  const [open, setOpen] = useState(false);
  const { bottom } = useSafeAreaInsets();
  const show = () => {
    if (Platform.OS !== 'ios') return setOpen(true);
    const destructive = items.findIndex(i => i.destructive);
    ActionSheetIOS.showActionSheetWithOptions(
      { title, options: [...items.map(i => i.text), '취소'], cancelButtonIndex: items.length, destructiveButtonIndex: destructive < 0 ? undefined : destructive },
      i => items[i]?.onPress());
  };
  const pick = (i: MenuItem) => { setOpen(false); i.onPress(); };
  return (
    <>
      <Pressable onPress={show} hitSlop={8} accessibilityRole="button" accessibilityLabel={`${title} 더보기`}
        style={({ pressed }) => [{ width: 44, height: 44, borderRadius: 22, justifyContent: 'center', alignItems: 'center' }, pressed && { backgroundColor: C.border }]}>
        <Ionicons name="ellipsis-horizontal" size={22} color={C.sub} />
      </Pressable>
      <Modal visible={open} transparent animationType="slide" onRequestClose={() => setOpen(false)} statusBarTranslucent navigationBarTranslucent>
        <Pressable style={{ flex: 1, backgroundColor: 'rgba(0,0,0,0.4)' }} onPress={() => setOpen(false)} accessibilityLabel="닫기" />
        <View style={{ backgroundColor: C.card, borderTopLeftRadius: 16, borderTopRightRadius: 16, paddingTop: 8, paddingBottom: 8 + bottom }}>
          <Text style={[s.small, { textAlign: 'center', paddingVertical: 8 }]}>{title}</Text>
          {[...items, { text: '취소', onPress: () => {} }].map((i, n) => (
            <Pressable key={i.text} onPress={() => pick(i)} accessibilityRole="button"
              style={({ pressed }) => [{ minHeight: 56, justifyContent: 'center', paddingHorizontal: 24 }, s.divTop, pressed && { backgroundColor: C.bg }]}>
              <Text style={[s.body, { color: i.destructive ? C.danger : C.text, fontWeight: n === items.length ? '700' : '400' }]}>{i.text}</Text>
            </Pressable>
          ))}
        </View>
      </Modal>
    </>
  );
}

// 2~4개 중 하나를 고르는 전환 (iOS 세그먼트 컨트롤 / Material 세그먼트 버튼 역할). 각 칸 높이 44 이상
export function Segmented<T extends string>({ items, value, onChange, label }: { items: readonly { value: T; label: string }[] | readonly T[]; value: T; onChange: (v: T) => void; label?: string }) {
  const { C, s } = useTheme();
  const list = items.map(i => (typeof i === 'string' ? { value: i, label: i } : i)) as { value: T; label: string }[];
  return (
    <View accessibilityRole="tablist" accessibilityLabel={label} style={{ flexDirection: 'row', backgroundColor: C.border, borderRadius: 10, padding: 3, gap: 3 }}>
      {list.map(i => {
        const on = i.value === value;
        return (
          <Pressable key={i.value} onPress={() => onChange(i.value)} accessibilityRole="tab" accessibilityState={{ selected: on }}
            style={[{ flex: 1, minHeight: 44, borderRadius: 8, justifyContent: 'center', alignItems: 'center', paddingHorizontal: 6 }, on && { backgroundColor: C.card, ...shadow }]}>
            <Text style={[s.muted, { marginTop: 0, textAlign: 'center', color: on ? C.text : C.sub, fontWeight: on ? '700' : '500' }]}>{i.label}</Text>
          </Pressable>
        );
      })}
    </View>
  );
}

// a11y: 체크박스처럼 버튼이 아닌 역할·상태가 필요할 때 (기본: 누를 수 있으면 버튼)
type A11y = Pick<PressableProps, 'accessibilityRole' | 'accessibilityState' | 'accessibilityLabel' | 'accessibilityHint'>;
// 스위치 색을 한 곳에서: 켜짐 = fill, 꺼짐 = border, 손잡이 = 흰색
// activeThumbColor: react-native-web 전용 (웹은 켜짐 손잡이를 thumbColor 대신 이 값으로 그림). 네이티브 타입에 없어 웹에서만 넘김
const WEB_THUMB = Platform.OS === 'web' ? ({ activeThumbColor: '#FFFFFF' } as object) : {};
export function AppSwitch(props: SwitchProps & { accessibilityLabel: string }) {
  const { C } = useTheme();
  return <Switch trackColor={{ true: C.fill, false: C.border }} thumbColor="#FFFFFF" ios_backgroundColor={C.border} {...WEB_THUMB} {...props} />;
}

export function Card({ children, onPress, ...a11y }: { children: ReactNode; onPress?: () => void } & A11y) {
  const { s } = useTheme();
  return (
    <Pressable onPress={onPress} disabled={!onPress} accessible={!!onPress} accessibilityRole={onPress ? 'button' : undefined} {...a11y}
      style={({ pressed }) => [s.card, pressed && s.pressed]}>{children}</Pressable>
  );
}

// textColor: 채운 버튼의 글자색 (기본 C.onSign 흰색. 카카오 노란 버튼처럼 밝은 바탕이면 어두운 색을 넘김)
export function Btn({ title, onPress, color, textColor, outline, icon }:
  { title: string; onPress: () => void; color?: string; textColor?: string; outline?: boolean; icon?: IconName }) {
  const { C, s } = useTheme();
  const c = color ?? (outline ? C.primary : C.fill);
  const fg = outline ? c : textColor ?? C.onSign;
  return (
    <Pressable onPress={onPress} accessibilityRole="button"
      style={({ pressed }) => [s.btn, outline ? { borderWidth: 1.5, borderColor: c, backgroundColor: C.card } : { backgroundColor: c }, pressed && s.pressed]}>
      {icon && <Ionicons name={icon} size={20} color={fg} />}
      <Text style={[s.btnText, { color: fg }]}>{title}</Text>
    </Pressable>
  );
}

// solid: 표지판처럼 색을 꽉 채운 배지 (fg 는 그 위 글자색). 아니면 옅은 바탕 + 색 글자 (color 는 글자용 색이어야 함)
// rim: 테두리 색. 기본은 테마 테두리(라이트 검정·다크 밝은 회색), 표지판 위에서는 판 글자색을 넘김
export function Badge({ text, color, icon, solid, fg, rim }: { text: string; color: string; icon?: IconName; solid?: boolean; fg?: string; rim?: string }) {
  const { C, s } = useTheme();
  const ink = solid ? fg ?? C.onSign : color;
  return (
    <View style={[s.badge, s.rim, rim && { borderColor: rim }, { backgroundColor: solid ? color : color + '1A' }]}>
      {icon && <Ionicons name={icon} size={13} color={ink} />}
      <Text style={[s.badgeText, { color: ink }]}>{text}</Text>
    </View>
  );
}

export function Chip({ text, on, onPress }: { text: string; on: boolean; onPress: () => void }) {
  const { C, s } = useTheme();
  return (
    <Pressable onPress={onPress} style={[s.chip, on && s.chipOn]} accessibilityRole="button" accessibilityState={{ selected: on }}>
      <Text style={[s.chipText, on && { color: C.onSign }]}>{text}</Text>
    </Pressable>
  );
}

// 도로표지 판. red = 경보(규제판), yellow = 주의보(주의판), blue = 평시 상태(안내판), green = 대피 안내
// 빨강·청색·녹색은 안쪽 흰 테두리, 노랑은 판과 같은 색 테두리 (두께 3 은 유지해 판 크기가 변하지 않게)
export type SignTone = 'red' | 'yellow' | 'blue' | 'green';
export const signInk = (C: Colors, tone: SignTone) => C.signInk[tone];
export function Sign({ tone, children, onPress, label }: { tone: SignTone; children: ReactNode; onPress?: () => void; label?: string }) {
  const { C, s } = useTheme();
  const yellow = tone === 'yellow';
  return (
    <Pressable onPress={onPress} disabled={!onPress} accessible={!!onPress || !!label} accessibilityRole={onPress ? 'button' : undefined} accessibilityLabel={label}
      style={({ pressed }) => [{ borderRadius: 12, overflow: 'hidden', backgroundColor: C.sign[tone] },
        yellow ? { borderWidth: 3, borderColor: C.signLine.yellow } : { padding: 4 }, pressed && s.pressed]}>
      <View style={[{ gap: 4 }, yellow ? { padding: 12 } : { borderWidth: 2, borderColor: C.signLine[tone], borderRadius: 8, padding: 14 }]}>{children}</View>
    </Pressable>
  );
}

// 표지판 안의 버튼. solid = 밝은 바탕 + 판 색 글자 (주 행동), 아니면 판 글자색 테두리 (보조 행동)
export function SignBtn({ tone, title, icon, onPress, solid }: { tone: SignTone; title: string; icon?: IconName; onPress: () => void; solid?: boolean }) {
  const { C, s } = useTheme();
  const ink = signInk(C, tone);
  // solid 바탕: 판 글자색(라이트 흰색, 다크 밝은 색). 노란 판은 글자가 검정이라 흰 바탕 유지
  const solidBg = tone === 'yellow' ? C.onSign : C.signInk[tone];
  const fg = solid ? (tone === 'yellow' ? C.signInk.yellow : C.sign[tone]) : ink;
  return (
    <Pressable onPress={onPress} accessibilityRole="button"
      style={({ pressed }) => [s.btn, { flex: 1, minHeight: 48 }, solid ? { backgroundColor: solidBg } : { borderWidth: 2, borderColor: ink }, pressed && s.pressed]}>
      {icon && <Ionicons name={icon} size={20} color={fg} />}
      <Text style={[s.btnText, { color: fg, fontWeight: '800' }]}>{title}</Text>
    </Pressable>
  );
}

// 상태 아이콘을 테두리 있는 원 안에 (옅은 색 바탕 + 같은 색 아이콘). 아이콘 색이 바탕과 비슷해도 경계가 보임
export function IconMark({ name, color, size = 28, label }: { name: IconName; color: string; size?: number; label?: string }) {
  const { s } = useTheme();
  return (
    <View accessible={!!label} accessibilityLabel={label}
      style={[s.rim, { width: size, height: size, borderRadius: size / 2, backgroundColor: color + '1A', justifyContent: 'center', alignItems: 'center' }]}>
      <Ionicons name={name} size={Math.round(size * 0.55)} color={color} />
    </View>
  );
}

// 아이콘 + 제목 (카드 안 섹션 제목)
export function Label({ icon, text, color }: { icon: IconName; text: string; color?: string }) {
  const { C, s } = useTheme();
  return (
    <View style={[s.row, { marginBottom: 6 }]}>
      <Ionicons name={icon} size={20} color={color ?? C.primary} />
      <Text style={s.bold}>{text}</Text>
    </View>
  );
}

// 아이콘 + 한 줄 정보 (상세 화면의 주소·시각 등)
export function InfoRow({ icon, text }: { icon: IconName; text: string }) {
  const { C, s } = useTheme();
  return (
    <View style={[s.row, { paddingVertical: 4 }]}>
      <Ionicons name={icon} size={18} color={C.sub} />
      <Text style={[s.body, { flex: 1 }]}>{text}</Text>
    </View>
  );
}

// 결과가 없을 때의 빈 상태 (오류가 아닌 정상 상태로 안내)
export function Empty({ icon, text }: { icon: IconName; text: string }) {
  const { C, s } = useTheme();
  return (
    <View style={{ alignItems: 'center', padding: 24, gap: 8 }}>
      <Ionicons name={icon} size={36} color={C.sub} />
      <Text style={[s.muted, { textAlign: 'center' }]}>{text}</Text>
    </View>
  );
}

// 지도가 들어갈 자리
export function MapBox({ children }: { children: ReactNode }) {
  const { C, s } = useTheme();
  return (
    <View style={s.map}>
      <Ionicons name="map-outline" size={32} color={C.primary} />
      {children}
    </View>
  );
}

// 상세 화면 제목. 네이티브 스택 헤더(뒤로가기 버튼·스와이프 포함)에 제목만 넘김
export const Header = ({ title }: { title: string }) => <Stack.Screen options={{ title }} />;

// 스크롤 가능한 본문. 입력칸을 누르면 키보드에 가리지 않도록 자동 스크롤 (bottomOffset: 키보드와의 간격)
// keyboardShouldPersistTaps: 키보드가 열린 상태에서도 버튼이 한 번에 눌리도록
// 안드로이드는 화면이 하단 내비게이션 바 뒤까지 그려지므로(edge-to-edge) 그 높이만큼 아래 여백 추가
// iPad·가로 넓은 창: 휴대폰 화면을 늘리지 않고 읽기 좋은 폭으로 가운데 정렬
// contentInsetAdjustmentBehavior: iOS 26+ 기본 헤더는 투명(Liquid Glass)이라 내용이 헤더 뒤에서 시작함.
//   'automatic' 이면 iOS 가 헤더·홈 인디케이터만큼 안쪽 여백을 직접 넣어 가려지지 않음 (iOS 전용, 다른 OS 는 무시)
//   → iOS 는 아래 여백을 시스템이 넣으므로 bottom 을 더하지 않음 (두 번 더해지지 않게)
// refreshControl: 아래로 당겨 새로고침 (홈 등 필요한 화면만 넘김)
// band: 상단 띠 높이. 헤더와 이어지는 페트롤 블루 면을 본문 맨 위에 깔아 첫 카드가 띠에 걸치게 함 (위로 당겨도 남색이 이어지게 위쪽으로 길게)
export function Page({ children, refreshControl, band }: { children: ReactNode; refreshControl?: ScrollViewProps['refreshControl']; band?: number }) {
  const { C } = useTheme();
  const { bottom } = useSafeAreaInsets();
  const { gutter, column } = useLayout();
  return (
    <KeyboardAwareScrollView bottomOffset={24} keyboardShouldPersistTaps="handled" contentInsetAdjustmentBehavior="automatic" refreshControl={refreshControl}
      // 헤더가 색 면이라 위 끝에서 더 당겨지면 헤더가 끌려 내려오는 듯 보임 → 당겨지지 않게 (iOS 튕김 · 안드로이드 늘어남 · 웹 당김 모두 끔)
      // 아래로 당겨 새로고침(refreshControl)을 쓰는 화면만 예외
      {...(!refreshControl && { bounces: false, overScrollMode: 'never' as const, style: Platform.OS === 'web' ? ({ overscrollBehaviorY: 'none' } as object) : undefined })}
      contentContainerStyle={[column, { paddingTop: 16, paddingHorizontal: gutter, gap: 12, paddingBottom: 32 + (Platform.OS === 'ios' ? 0 : bottom) }]}>
      {!!band && <View style={{ position: 'absolute', left: 0, right: 0, top: -1000, height: 1000 + band, backgroundColor: C.head }} />}
      {children}
    </KeyboardAwareScrollView>
  );
}

// 이 시간(분)이 지나면 오래된 위치. 백엔드 LOCATION_STALE_AFTER_SECONDS(기본 300초)와 같게 — 서버 값을 바꾸면 여기도 맞춤
export const STALE_MIN = 5;
// 오래된 위치로는 영향상태를 확정하지 않음 → '판단 불가' 로 취급 (요약·정렬용)
/** 위치 갱신 시각(ms) → 지금까지 몇 분. 없으면 undefined (보여 줄 때마다 계산해 시간이 지나면 늘어남) */
export const ageMin = (at?: number) => (at === undefined ? undefined : Math.max(0, Math.floor((Date.now() - at) / 60000)));
// 서버가 위치를 오래됐다고 표시(loc '오래됨')했거나 기기 시계로도 오래됐으면 오래된 위치
export const staleLoc = (m: { updatedAt?: number; loc?: string }) => m.loc === '오래됨' || (ageMin(m.updatedAt) ?? 0) > STALE_MIN;
export const knownImpact = (m: { impact: Impact; updatedAt?: number; loc?: string }): Impact =>
  staleLoc(m) && (m.impact === '영향지역 포함' || m.impact === '영향지역 밖') ? '판단 불가' : m.impact;
// 위치 최신성 문구 (영향 판정과 따로). loc = 서버 locationStatus
export const freshness = (at?: number, loc?: string) => {
  if (loc === '위치 없음') return '공유 중 · 아직 받은 위치 없음';
  if (loc === '확인 불가') return '위치 상태 확인 불가';
  const min = ageMin(at);
  return min === undefined ? '위치 없음' : staleLoc({ updatedAt: at, loc }) ? `${min}분 전 · 오래된 위치` : `${min}분 전 · 최신`;
};

// 글자 단계: display 34(큰 숫자) · h1 30 · h2 20 · section/body/bold 17 · muted 15 · small 13 (하한). 시스템 글자 크기 설정에 따라 함께 커짐
function makeStyles(C: Colors) { return StyleSheet.create({
  fill: { flex: 1 },
  divTop: { borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: C.border }, // 목록 줄 사이 구분선 (두 번째 줄부터)
  center: { flex: 1, justifyContent: 'center', alignItems: 'center', padding: 24 },
  display: { fontSize: 34, lineHeight: 40, fontWeight: '900', color: C.text, fontVariant: ['tabular-nums'] },
  h1: { fontSize: 30, lineHeight: 36, fontWeight: '800', letterSpacing: -0.5, color: C.text },
  h2: { fontSize: 20, lineHeight: 26, fontWeight: '700', color: C.text },
  section: { fontSize: 17, lineHeight: 24, fontWeight: '700', color: C.text, marginTop: 8 },
  body: { fontSize: 17, lineHeight: 24, color: C.text },
  bold: { fontSize: 17, lineHeight: 24, fontWeight: '700', color: C.text },
  muted: { fontSize: 15, lineHeight: 22, color: C.sub, marginTop: 2 },
  small: { fontSize: 13, lineHeight: 18, color: C.sub },
  num: { fontVariant: ['tabular-nums'] }, // 거리·시각 숫자 자릿수 폭 고정
  link: { color: C.primary, fontWeight: '600', fontSize: 15, lineHeight: 20, paddingVertical: 12, marginLeft: 12 }, // 터치 높이 44
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  card: { backgroundColor: C.card, borderRadius: 12, padding: 16, gap: 2, ...shadow },
  pressed: { opacity: 0.7 },
  btn: { flexDirection: 'row', gap: 8, borderRadius: 10, minHeight: 52, paddingHorizontal: 12, justifyContent: 'center', alignItems: 'center', alignSelf: 'stretch' },
  btnText: { fontWeight: '700', fontSize: 17, flexShrink: 1, textAlign: 'center' }, // 큰 글자에서 줄바꿈
  badge: { flexDirection: 'row', alignItems: 'center', gap: 4, paddingHorizontal: 8, paddingVertical: 3, borderRadius: 6 },
  badgeText: { fontSize: 13, fontWeight: '700' },
  rim: { borderWidth: 1.25, borderColor: C.rim }, // 아이콘·배지 테두리
  chip: { borderWidth: 1, borderColor: C.border, borderRadius: 999, paddingHorizontal: 14, paddingVertical: 9, minHeight: 44, justifyContent: 'center', backgroundColor: C.card, marginBottom: 6 },
  chipOn: { backgroundColor: C.fill, borderColor: C.fill },
  chipText: { fontSize: 15, color: C.text, fontWeight: '500' },
  input: { borderWidth: 1, borderColor: C.border, borderRadius: 10, paddingHorizontal: 14, paddingVertical: 12, marginVertical: 10, fontSize: 17, backgroundColor: C.bg, color: C.text },
  map: { height: 160, borderRadius: 12, backgroundColor: C.primarySoft, justifyContent: 'center', alignItems: 'center', gap: 6 },
  bar: { height: 10, backgroundColor: C.border, borderRadius: 5, marginTop: 10, overflow: 'hidden' },
  barFill: { height: 10, backgroundColor: C.success, borderRadius: 5 },
  divider: { height: StyleSheet.hairlineWidth, backgroundColor: C.border, marginVertical: 10 },
  notice: { backgroundColor: C.primarySoft, color: C.noticeText, fontSize: 15, lineHeight: 20, padding: 12, borderRadius: 10, textAlign: 'center' },
  noticeError: { backgroundColor: C.dangerSoft, color: C.dangerText },
}); }
