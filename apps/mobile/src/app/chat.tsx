// 계정이 바뀌면(로그아웃 후 다른 계정 로그인 포함) 챗봇 화면을 새로 만들어 이전 대화·conversationId·동의 상태를 모두 비움
import ChatScreen from '../screens/chat/ChatScreen';
import { useApp } from '../store/AppContext';

export default function Chat() {
  const { member } = useApp();
  return <ChatScreen key={member?.id ?? 'signed-out'} />;
}
