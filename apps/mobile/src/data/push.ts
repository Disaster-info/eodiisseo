export const androidPushAvailable = () => false;
export async function registerPush(_owner: string): Promise<void> {
  throw new Error('Android 알림 빌드 설정이 필요해요.');
}
export async function unregisterPush(_owner: string): Promise<void> {}
export function watchPush(_owner: string, _onDisaster: (id: string) => void): () => void {
  return () => {};
}
