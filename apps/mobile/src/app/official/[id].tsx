import { useLocalSearchParams } from 'expo-router';
import OfficialDetailScreen from '../../screens/home/OfficialDetailScreen';
import { OfficialKind } from '../../data/official';

// /official/<id>?kind=earthquake|warning|message
export default function Route() {
  const { id, kind } = useLocalSearchParams<{ id: string; kind?: string }>();
  const k: OfficialKind = kind === 'earthquake' || kind === 'message' ? kind : 'warning';
  return <OfficialDetailScreen id={String(id ?? '')} kind={k} />;
}
