// FS-NOTI-001 재난 알림 설정, FS-NOTI-002 알림 내역 (선택 시 재난 상세로)
import { router } from 'expo-router';
import { Platform, Pressable, Text, View } from 'react-native';
import { AppSwitch, Card, Chip, Empty, Header, Icon, Label, Page, notify, useTheme } from '../../components/ui';
import { pushAvailable } from '../../data/push';
import { Noti, errText } from '../../data/server';
import { LEVELS } from '../../data/types';
import { useApp } from '../../store/AppContext';

export default function NotiScreen() {
  const { C, s } = useTheme();
  const { noti, notiState, loadNoti, setNoti, areas, areasState, reloadAreas, pushState: device } = useApp();
  const targets = noti.areaIds.filter(a => areas.some(x => x.id === a)); // 삭제된 관심지역은 자동 제외
  // 서버에 저장. 실패하면 서버 값으로 되돌아가고 안내
  const save = (change: Partial<Noti>) => { setNoti(change).catch(e => notify('알림 설정을 저장하지 못했어요', errText(e))); };
  // 이 기기의 푸시 등록·해지는 AppContext 가 최신 알림 설정 하나만 따라 처리 (켜기 = 권한 요청 + FCM 토큰 등록, 끄기 = 등록 해지)
  const toggle = (on: boolean) => save({ on });
  const toggleArea = (a: string) => save({ areaIds: targets.includes(a) ? targets.filter(x => x !== a) : [...targets, a] });

  return (
    <View style={s.fill}>
      <Header title="재난 알림" />
      <Page>
        {/* 서버 설정을 받기 전·실패면 기본값을 실제 설정처럼 보여 주지 않음 */}
        {notiState !== 'ok' ? (
          <Card onPress={notiState === 'error' ? loadNoti : undefined}>
            <Empty icon={notiState === 'error' ? 'cloud-offline-outline' : 'sync-outline'}
              text={notiState === 'error' ? '알림 설정을 불러오지 못했어요. 눌러서 다시 시도하세요.' : '알림 설정을 불러오는 중…'} />
          </Card>
        ) : <>
        <Card>
          <View style={[s.row, { gap: 12 }]}>
            <Icon name="notifications" size={22} color={C.primary} />
            <Text style={[s.bold, { flex: 1 }]}>재난 알림 받기</Text>
            <AppSwitch accessibilityLabel="재난 알림 받기" value={noti.on} onValueChange={toggle} />
          </View>
          {/* 이 기기에서 푸시를 실제로 받을 수 있는지 (받을 수 없는데 켜져 있다고 착각하지 않게) */}
          <Text style={[s.small, { marginTop: 6, color: device === 'denied' || device === 'error' ? C.warning : C.sub }]}>
            {!pushAvailable()
              ? Platform.OS === 'android' ? '이 앱 빌드에는 푸시 설정(Firebase)이 없어 이 기기로는 알림이 오지 않아요.' : '이 기기(웹·iOS)에서는 아직 푸시 알림을 받을 수 없어요. 알림 설정은 서버에 저장돼요.'
              : device === 'denied' ? '휴대폰 설정에서 이 앱의 알림 권한을 허용해야 알림이 와요.'
              : device === 'error' ? '이 기기를 알림 받을 기기로 등록하지 못했어요. 알림을 껐다 켜서 다시 시도하세요.'
              : !noti.on ? '알림을 켜면 이 기기를 알림 받을 기기로 등록해요.' : device === 'ok' ? '이 기기를 알림 받을 기기로 등록했어요.' : '이 기기를 알림 받을 기기로 등록하는 중이에요…'}
          </Text>
          {/* FCM 실제 발송은 이번 범위에서 제외 (웹 우선 배포) → 켜져 있어도 푸시가 온다고 보이지 않게 */}
          <Text style={[s.small, { marginTop: 4, color: C.warning }]}>실제 푸시 알림 발송은 아직 준비 중이에요. 지금은 알림 설정만 서버에 저장돼요. 재난 정보는 앱 화면과 공식 재난문자·방송으로 확인하세요.</Text>
        </Card>

        {noti.on && (
          <>
            <Card>
              <Label icon="star" text="알림 받을 관심지역" />
              {/* 관심지역을 못 받았거나 받는 중이면 '등록하세요'라고 하지 않음 (등록된 지역을 없는 것처럼 보이게 됨) */}
              {areasState === 'error' && areas.length === 0 ? (
                <Pressable onPress={() => reloadAreas().catch(() => {})} accessibilityRole="button"><View style={s.row}><Text style={[s.link, { marginLeft: 0 }]}>관심지역 목록을 불러오지 못했어요 · 눌러서 다시 시도</Text><Icon name="refresh" size={16} color={C.primary} /></View></Pressable>
              ) : areasState !== 'ok' && areas.length === 0 ? (
                <Text style={s.muted}>관심지역 목록을 불러오는 중이에요…</Text>
              ) : areas.length === 0 ? (
                <Pressable onPress={() => router.push('/areas')} accessibilityRole="button"><View style={s.row}><Text style={[s.link, { marginLeft: 0 }]}>관심지역을 먼저 등록하세요</Text><Icon name="chevron-forward" size={16} color={C.primary} /></View></Pressable>
              ) : (
                <View style={[s.row, { flexWrap: 'wrap' }]}>
                  {areas.map(a => <Chip key={a.id} text={a.name} on={targets.includes(a.id)} onPress={() => toggleArea(a.id)} />)}
                </View>
              )}
            </Card>
            <Card>
              <Label icon="warning" text="최소 심각도" />
              {/* 좁은 화면(320px)에서는 칩 3개가 한 줄에 안 들어가 카드 밖으로 나감 → 줄바꿈 */}
              <View style={[s.row, { flexWrap: 'wrap' }]}>{LEVELS.map(l => <Chip key={l} text={`${l} 이상`} on={noti.minLevel === l} onPress={() => save({ minLevel: l })} />)}</View>
              <Text style={s.muted}>선택한 등급보다 낮은 재난은 알리지 않아요.</Text>
            </Card>
            <Card>
              <View style={[s.row, { gap: 12 }]}>
                <Icon name="moon" size={20} color={C.sub} />
                <View style={{ flex: 1 }}>
                  <Text style={s.bold}>야간 알림 (22시 이후)</Text>
                  <Text style={s.muted}>끄면 22시 이후에는 알림을 보내지 않아요.</Text>
                </View>
                <AppSwitch accessibilityLabel="야간 알림" value={noti.night} onValueChange={night => save({ night })} />
              </View>
            </Card>
          </>
        )}
        </>}

        <Text style={s.section}>알림 내역</Text>
        {/* ponytail: 백엔드에 회원별 알림 내역 조회 API 가 아직 없음. 생기면 목록 + 재난 상세 이동으로 */}
        <Empty icon="notifications-off-outline" text="알림 내역은 아직 볼 수 없어요. 받은 알림은 휴대폰 알림 센터에서 확인하세요." />
      </Page>
    </View>
  );
}
