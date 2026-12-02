import assert from 'node:assert/strict';
import test from 'node:test';
import { chatReplyDisplay } from '../src/data/chatDisplay.ts';

const guide = category => 'https://www.safekorea.go.kr/safekorea-kor/acts/nacts/action-guide.do?menuSn=4&category=' + category;
const followUps = [
  '지금 실내, 실외, 지하 또는 차량 중 어디에 있나요?',
  '다친 사람이나 혼자 빠져나오기 어려운 사람이 있나요?',
  '지금 가장 급한 위험이나 달라진 상황이 있나요?',
];
for (const [category, title] of [['earthQuake','지진'], ['heavyRain','침수 및 호우'], ['inundation','침수 및 호우'], ['forestFires','산불']]) {
  test(`only the fixed rows are hidden for ${category}; the source uses the embedded guide`, () => {
    const sources = Object.freeze([Object.freeze({ organization: '행정안전부 국민안전24', title: title + ' 국민행동요령' })]);
    const raw = ['안내를 확인하세요.', '', `국민안전24 ${guide(category)}`, '', ...followUps, '', '고립되면 119에 신고하세요.'].join('\r\n');
    assert.deepEqual(chatReplyDisplay(raw, sources), {
      text: '안내를 확인하세요.\n\n고립되면 119에 신고하세요.',
      sources: [{ label: `행정안전부 국민안전24 · ${title} 국민행동요령`, url: guide(category) }],
    });
    assert.match(raw, /국민안전24/);
    assert.equal(sources[0].title, title + ' 국민행동요령');
  });
}

test('preserves announcement links, quoted questions and non-exact URL rows', () => {
  const raw = [
    `안전한 곳에서 확인해 주세요. ${followUps[0]}`,
    'https://www.weather.go.kr/w/wnuri-fct2021/weather/warning.do',
    `국민안전24 ${guide('earthQuake')}&revision=1`,
    guide('forestFires'),
  ].join('\n');
  assert.equal(chatReplyDisplay(raw).text, raw);
  assert.deepEqual(chatReplyDisplay(raw).sources, []);
});

test('ambiguous labels without embedded evidence link only to the organization', () => {
  const { sources } = chatReplyDisplay('안전수칙', [
    { organization: '국민안전24', title: '침수 및 호우 국민행동요령' },
    { organization: '국민안전24', title: '호우 국민행동요령' },
  ]);
  assert.equal(sources[0].url, 'https://www.safekorea.go.kr');
  assert.equal(sources[1].url, guide('heavyRain'));
});
