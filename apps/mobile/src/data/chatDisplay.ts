export type ChatSource = { organization?: string | null; title?: string | null };

const SAFE24 = 'https://www.safekorea.go.kr/safekorea-kor/acts/nacts/action-guide.do?menuSn=4&category=';
const GUIDES = [
  { title: /지진/, url: SAFE24 + 'earthQuake' },
  { title: /호우|홍수/, url: SAFE24 + 'heavyRain' },
  { title: /침수/, url: SAFE24 + 'inundation' },
  { title: /산불/, url: SAFE24 + 'forestFires' },
];
const ORGANIZATIONS: [RegExp, string][] = [
  [/국민안전24|행정안전부/, 'https://www.safekorea.go.kr'],
  [/기상청/, 'https://www.weather.go.kr'],
  [/산림청/, 'https://www.forest.go.kr'],
  [/소방청/, 'https://www.nfa.go.kr'],
];
const FOLLOW_UPS = new Set([
  '지금 실내, 실외, 지하 또는 차량 중 어디에 있나요?',
  '다친 사람이나 혼자 빠져나오기 어려운 사람이 있나요?',
  '지금 가장 급한 위험이나 달라진 상황이 있나요?',
]);
const GUIDE_LINES = new Map(GUIDES.map(guide => [`국민안전24 ${guide.url}`, guide.url]));

export function chatReplyDisplay(answer: string, sources: readonly ChatSource[] = []) {
  const embedded = new Set<string>();
  let removed = false;
  const lines = answer.split(/\r?\n/).filter(line => {
    const exact = line.trim();
    const guide = GUIDE_LINES.get(exact);
    if (guide) embedded.add(guide);
    if (!guide && !FOLLOW_UPS.has(exact)) return true;
    removed = true;
    return false;
  });
  const text = removed
    ? lines.join('\n').replace(/\n(?:[^\S\n]*\n){2,}/g, '\n\n').trim()
    : answer;
  return {
    text,
    sources: sources.map(({ organization, title }) => {
      const org = organization ?? '출처 미상';
      const matches = /국민안전24|행정안전부/.test(org)
        ? GUIDES.filter(guide => guide.title.test(title ?? '')) : [];
      const preferred = matches.filter(guide => embedded.has(guide.url));
      const guide = preferred.length === 1 ? preferred[0] : matches.length === 1 ? matches[0] : undefined;
      return { label: title ? `${org} · ${title}` : org,
        url: guide?.url ?? ORGANIZATIONS.find(([pattern]) => pattern.test(org))?.[1] };
    }),
  };
}
