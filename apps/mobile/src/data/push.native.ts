import Constants from 'expo-constants';
import * as Notifications from 'expo-notifications';
import { Platform } from 'react-native';
import { sessionAccount } from './api';
import { call } from './server';
import { getItem, removeItem, setItem } from './storage';

export const androidPushAvailable = () => Platform.OS === 'android' &&
  Constants.expoConfig?.extra?.androidPushEnabled === true;

const DEVICE = 'eodiisseo.push-device';
const path = (id: string) => `/api/v1/notification-devices/${encodeURIComponent(id)}`;
let operations = Promise.resolve();

function serialize(work: () => Promise<void>): Promise<void> {
  const next = operations.then(work);
  operations = next.catch(() => {});
  return next;
}

async function device() {
  const stored = await getItem(DEVICE);
  if (!stored) return null;
  const value = JSON.parse(stored) as { id?: unknown; owner?: unknown };
  return typeof value.id === 'string' && typeof value.owner === 'string'
    ? { id: value.id, owner: value.owner } : null;
}

async function put(id: string, token: Notifications.DevicePushToken, account: number) {
  if (sessionAccount() !== account || token.type !== 'android' || typeof token.data !== 'string') return;
  await call(path(id), {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ fcmToken: token.data, platform: 'ANDROID' }),
  }, 5000);
}

export function registerPush(owner: string): Promise<void> {
  const account = sessionAccount();
  return serialize(async () => {
    if (!androidPushAvailable() || sessionAccount() !== account) throw new Error('Android 알림 빌드 설정이 필요해요.');
    await Notifications.setNotificationChannelAsync('default', {
      // eslint-disable-next-line import/namespace -- Expo SDK 58 re-exports AndroidImportance.
      name: '재난 알림', importance: Notifications.AndroidImportance.HIGH,
    });
    const existing = await Notifications.getPermissionsAsync();
    const permission = existing.granted ? existing : await Notifications.requestPermissionsAsync();
    if (!permission.granted) throw new Error('기기에서 알림 권한을 허용해 주세요.');
    const stored = await device();
    if (stored && stored.owner !== owner) throw new Error('이전 계정의 기기 등록을 먼저 해제해 주세요.');
    const id = stored?.id ?? `android-${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
    const token = await Notifications.getDevicePushTokenAsync();
    if (sessionAccount() !== account) return;
    // Save only the installation identifier and owner so a timed-out PUT can still be cleaned up.
    await setItem(DEVICE, JSON.stringify({ id, owner }));
    await put(id, token, account);
  });
}

export function unregisterPush(owner: string): Promise<void> {
  const account = sessionAccount();
  return serialize(async () => {
    const stored = await device();
    if (stored?.owner !== owner || sessionAccount() !== account) return;
    await call(path(stored.id), { method: 'DELETE' }, 3500);
    await removeItem(DEVICE);
  });
}

export function watchPush(owner: string, onDisaster: (id: string) => void): () => void {
  if (!androidPushAvailable()) return () => {};
  const account = sessionAccount();
  const respond = (response: Notifications.NotificationResponse | null) => {
    const id = response?.notification.request.content.data?.disasterId;
    if (sessionAccount() === account && typeof id === 'string' &&
        /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/i.test(id)) {
      onDisaster(id);
      Notifications.clearLastNotificationResponse();
    }
  };
  Notifications.setNotificationHandler({
    handleNotification: async () => ({
      shouldShowBanner: sessionAccount() === account,
      shouldShowList: sessionAccount() === account,
      shouldPlaySound: false, shouldSetBadge: false,
    }),
  });
  respond(Notifications.getLastNotificationResponse());
  const response = Notifications.addNotificationResponseReceivedListener(respond);
  const tokens = Notifications.addPushTokenListener(token => {
    void serialize(async () => {
      const stored = await device();
      if (stored?.owner === owner) await put(stored.id, token, account);
    }).catch(() => {});
  });
  return () => {
    response.remove();
    tokens.remove();
    Notifications.setNotificationHandler(null);
  };
}
