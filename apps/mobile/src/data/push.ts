// 푸시 (웹·기본): 웹 푸시는 아직 지원하지 않음 → 아무것도 하지 않음. Android 네이티브는 push.native.ts
export const pushAvailable = () => false;
export type PushResult = 'ok' | 'denied' | 'unavailable';
export const registerPush = async (_owner: string): Promise<PushResult> => 'unavailable';
export const unregisterPush = async (_owner: string): Promise<void> => {};
export const watchPush = (_owner: string, _onDisaster: (id: string) => void): (() => void) => () => {};
