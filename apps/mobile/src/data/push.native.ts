// FCM 푸시 (Android 네이티브 빌드 전용). iOS·google-services.json 없는 빌드에서는 pushAvailable() = false → 아무것도 하지 않음
// 흐름: 알림 채널 → 권한 → 네이티브 FCM 등록 토큰 → PUT /api/v1/notification-devices/{설치별 ID} (토큰 갱신 시 같은 경로에 다시 PUT)
//       알림 끄기·로그아웃(세션 폐기 전) → DELETE 같은 경로. 토큰은 저장·로그하지 않음 (설치 ID 와 주인만 기기에 저장)
// 백엔드 인수인계(docs/frontend-external-api-handoff.md): Expo 푸시 토큰·APNs 토큰을 이 API 에 보내지 않음
import Constants from 'expo-constants';
import * as Notifications from 'expo-notifications';
import { AndroidImportance } from 'expo-notifications';
import { Platform } from 'react-native';
import { sessionAccount } from './api';
import { ApiError, call } from './server';
import { getItem, removeItem, setItem } from './storage';

export const pushAvailable = () => Platform.OS === 'android' && Constants.expoConfig?.extra?.androidPushEnabled === true;
export type PushResult = 'ok' | 'denied' | 'unavailable';

const DEVICE = 'eodiisseo.push-device';
const CHANNEL = 'disaster';
const path = (id: string) => `/api/v1/notification-devices/${encodeURIComponent(id)}`;
const UUID = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/i;

// 등록·해지가 겹치지 않게 한 줄로 (빠르게 켰다 끄면 DELETE 뒤에 PUT 이 도착하지 않게)
let queue = Promise.resolve();
const serial = <T,>(work: () => Promise<T>): Promise<T> => {
  const next = queue.then(work);
  queue = next.then(() => {}, () => {});
  return next;
};

// 설치별 ID + 주인(회원 ID). 다른 계정이 로그인하면 이전 주인의 등록을 먼저 해지해야 함
async function device(): Promise<{ id: string; owner: string } | null> {
  try {
    const v = JSON.parse((await getItem(DEVICE)) ?? 'null');
    return typeof v?.id === 'string' && typeof v?.owner === 'string' ? v : null;
  } catch { return null; }
}
const newId = () => (globalThis.crypto?.randomUUID?.() ?? `android-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`);

async function put(id: string, token: Notifications.DevicePushToken, account: number) {
  // 등록 도중 로그아웃·계정 변경이면 보내지 않음. Android 가 아닌 토큰(APNs 등)은 보내지 않음
  if (sessionAccount() !== account || token.type !== 'android' || typeof token.data !== 'string') return;
  await call(path(id), { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ fcmToken: token.data, platform: 'ANDROID' }) }, 8000);
}

// 해지(알림 끄기·로그아웃)를 시작하면 올라감 → 그 전에 시작해 아직 PUT 을 보내지 않은 등록은 멈춤 (해지가 줄에서 오래 기다리지 않게)
let epoch = 0;

/** 이 기기를 owner 의 푸시 수신 기기로 등록 (이미 등록돼 있으면 최신 토큰으로 갱신). 권한 거부면 'denied' */
export function registerPush(owner: string): Promise<PushResult> {
  const account = sessionAccount();
  const mine = epoch;
  const stop = () => epoch !== mine || sessionAccount() !== account;
  // 서버 PUT + 기기 기록만 줄 세움 (권한 대화상자·토큰 발급 같은 SDK 대기는 줄 밖 → 해지가 그 뒤에서 기다리지 않음)
  // 줄에서 차례가 오면 해지가 시작됐는지 다시 보고, PUT 을 보낸 뒤에는 끝까지 기록 → 뒤에 줄 선 DELETE 가 이 등록을 찾아 지움
  const send = (token: Notifications.DevicePushToken) => serial(async () => {
    if (stop()) return 'cancel' as const;
    const stored = await device();
    // 이전 계정의 등록이 남아 있으면(로그아웃 때 해지 실패) 그 계정 세션이 없어 지울 수 없음 → 새 설치 ID 로 등록
    const id = stored?.owner === owner ? stored.id : newId();
    await put(id, token, account);
    if (sessionAccount() !== account) return 'cancel' as const;
    // 서버 등록이 성공한 뒤에만 기기에 기록 (실패하면 이전 주인의 기록을 지우지 않아 나중에 해지할 수 있게)
    await setItem(DEVICE, JSON.stringify({ id, owner }));
    return 'sent' as const;
  });
  return (async (): Promise<PushResult> => {
    if (!pushAvailable() || stop()) return 'unavailable';
    await Notifications.setNotificationChannelAsync(CHANNEL, { name: '재난 알림', importance: AndroidImportance.HIGH });
    const now = await Notifications.getPermissionsAsync();
    const perm = now.granted ? now : now.canAskAgain ? await Notifications.requestPermissionsAsync() : now;
    if (!perm.granted) return 'denied';
    if (stop()) return 'unavailable';
    let sent: 'sent' | 'cancel';
    try {
      sent = await send(await Notifications.getDevicePushTokenAsync());
    } catch (e) {
      // 같은 FCM 토큰이 이전 계정의 설치 ID 로 서버에 남아 있음(409 DEVICE_TOKEN_CONFLICT) → 이 기기의 FCM 토큰을 폐기·재발급해 한 번 다시
      if (!(e instanceof ApiError && e.code === 'DEVICE_TOKEN_CONFLICT') || stop()) throw e;
      await Notifications.unregisterForNotificationsAsync();
      sent = await send(await Notifications.getDevicePushTokenAsync());
    }
    return sent === 'sent' && !stop() ? 'ok' : 'unavailable';
  })();
}

/** 등록 해지 (알림 끄기·로그아웃 전). 이 계정이 등록한 게 아니면 아무것도 안 함 */
export function unregisterPush(owner: string): Promise<void> {
  epoch++; // 진행 중인 등록을 즉시 멈춤 (PUT 전이면 보내지 않음)
  return serial(async () => {
    const stored = await device();
    if (!stored || stored.owner !== owner) return;
    try {
      await call(path(stored.id), { method: 'DELETE' }, 5000);
    } catch (e) {
      // 서버 해지 실패(오프라인 등): 로그아웃하면 이 계정 세션이 없어 나중에 지울 수 없음 → 서버 등록이 남아 이전 계정 알림이 계속 옴
      // → 이 기기의 FCM 토큰 자체를 폐기해 남은 등록으로는 알림이 오지 않게 함 (다음 등록 때 새 토큰 발급)
      // 기기 기록은 남겨 같은 계정이 다시 로그인하면 같은 설치 ID 로 갱신·해지 가능
      await Notifications.unregisterForNotificationsAsync().catch(() => {});
      throw e;
    }
    await removeItem(DEVICE);
  });
}

/**
 * 알림 수신·탭 처리 + 토큰 갱신 감시 (로그인·알림 켜짐 동안). 반환값 = 해제 함수
 * 탭: data.disasterId 가 유효한 UUID 면 재난 상세로 (앱이 꺼져 있다가 알림으로 열린 경우 포함). 그 밖의 알림은 이동하지 않음
 */
export function watchPush(owner: string, onDisaster: (id: string) => void): () => void {
  if (!pushAvailable()) return () => {};
  const account = sessionAccount();
  const open = (r: Notifications.NotificationResponse | null) => {
    const id = r?.notification.request.content.data?.disasterId;
    if (sessionAccount() !== account || typeof id !== 'string' || !UUID.test(id)) return;
    Notifications.clearLastNotificationResponse();
    onDisaster(id);
  };
  // 앱을 보고 있을 때도 알림 배너 표시 (다른 계정으로 바뀐 뒤 도착한 알림은 숨김)
  Notifications.setNotificationHandler({
    handleNotification: async () => {
      const mine = sessionAccount() === account;
      return { shouldShowBanner: mine, shouldShowList: mine, shouldPlaySound: mine, shouldSetBadge: false };
    },
  });
  open(Notifications.getLastNotificationResponse());
  const tap = Notifications.addNotificationResponseReceivedListener(open);
  // FCM 토큰이 바뀌면 같은 설치 ID 로 다시 등록
  const refresh = Notifications.addPushTokenListener(token => {
    serial(async () => {
      const stored = await device();
      if (stored?.owner === owner) await put(stored.id, token, account);
    }).catch(() => {});
  });
  return () => { tap.remove(); refresh.remove(); Notifications.setNotificationHandler(null); };
}
