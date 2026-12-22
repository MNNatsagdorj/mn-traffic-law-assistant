// Drives review.html's real <script> against a fake DOM and a fake server:
// failed and repeated decisions, Cancel on reject, undo after a skip, CSRF
// refresh, escaping of scraped text, batch reload, and the history: the
// provision's past under the claim (a late answer for a row already left must
// not land on the next one) and the list behind the header button, which
// takes no decisions. Node built-ins only.
//
//   node src/test/js/review_desk_sim.js src/main/resources/static/review.html
const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const html = fs.readFileSync(process.argv[2], 'utf8');
const script = html.slice(html.indexOf('<script>') + 8, html.lastIndexOf('</script>'));

const els = {};
const el = sel => els[sel] ||= {
  textContent: '', innerHTML: '', hidden: false, value: '', style: {},
  classList: { toggle() {} }, focus() {}, scrollIntoView() {},
  click() { return this.onclick && this.onclick(); },
};
const document = {
  querySelector(sel) {
    if (sel === '#main mark') return el('#main').innerHTML.includes('<mark>') ? el('mark') : null;
    return el(sel);
  },
};

const ROWS = [
  { kind: 'penalty', row_id: 1, law_id: 'zorchil', law_name: 'Зөрчлийн тухай', article: '14.7', part: '5.3',
    value: '400', value_unit: 'нэгж', detail: 'unknown', heading_path: '14.7 дугаар зүйл. Тээврийн хэрэгсэл',
    raw_excerpt: 'дөрвөн зуун нэгжтэй', article_text: '5.3.согтуурсан\nбол хүнийг дөрвөн зуун\nнэгжтэй тэнцэх',
    source_url: 'https://legalinfo.mn/x' },
  { kind: 'deadline', row_id: 2, law_id: 'zorchil_shalgan', article: '1.12', part: '2', value: '5',
    value_unit: 'day (ажлын)', detail: 'appeal', heading_path: '1.12 дугаар зүйл. Гомдол',
    raw_excerpt: 'ажлын 5 өдөр', article_text: '<img src=x onerror=alert(1)> ажлын 5 өдөр',
    source_url: 'javascript:alert(1)' },
  { kind: 'penalty', row_id: 3, law_id: 'durem', article: '12.2', part: null, value: '50', value_unit: 'нэгж',
    detail: 'individual', heading_path: 'Арван хоёр. Хурд > 12.2', raw_excerpt: '', article_text: 'x' },
];

// History of the provision of each queue row, by row_id (newest first).
const HIST = {
  2: [
    { id: 9, at: '2026-12-22T06:00:00.000+00:00', kind: 'deadline', row_id: 2, event: 'qa_pass', source: 'desk',
      actor: 'dev1', actor_name: 'Хөгжүүлэгч', value: '5 day (ажлын) · appeal', lost: false, text_changed: false },
    { id: 8, at: '2026-12-21T06:00:00.000+00:00', kind: 'deadline', row_id: 77, event: 'removed', source: 'load',
      actor: 'embed_load', actor_name: 'embed_load', value: '7 day · appeal', lost: true, text_changed: false },
    { id: 7, at: '2026-12-21T06:00:00.000+00:00', kind: 'deadline', row_id: 66, event: 'removed', source: 'load',
      actor: 'embed_load', actor_name: 'embed_load', value: '6 day · appeal', lost: false, text_changed: false },
    { id: 5, at: '2026-12-20T06:00:00.000+00:00', kind: 'deadline', row_id: 66, event: 'reject', source: 'desk',
      actor: 'bat', actor_name: 'Бат<script>', value: '6 day · appeal', reason: '<b>буруу</b>', lost: false,
      text_changed: true },
    { id: 4, at: '2026-12-19T06:00:00.000+00:00', kind: 'deadline', row_id: 66, event: 'approve', source: 'db',
      actor: 'postgres', actor_name: 'postgres', value: '6 day · appeal', lost: false, text_changed: false },
  ],
};
// The recent-events list: 60 events, newest first.
const LOG = Array.from({ length: 60 }, (_, k) => ({
  id: 160 - k, at: '2026-12-22T05:00:00.000+00:00', kind: k % 2 ? 'deadline' : 'penalty', row_id: 1,
  event: 'qa_pass', source: 'desk', actor: k % 3 ? 'dev1' : 'bat', actor_name: k % 3 ? 'Хөгжүүлэгч' : 'Бат',
  law_id: 'zorchil', law_name: 'Зөрчлийн тухай', article: '14.7', part: '5.3',
  heading_path: '14.7 дугаар зүйл. Тээврийн хэрэгсэл', value: '400 нэгж · unknown', lost: false,
  text_changed: false,
}));
let holdRow = 1, release = null;   // the first history request for row 1 answers late

const calls = [];
const replies = [];   // queued replies for POSTs: {status, body}
let csrf = 'tok-1';
let decided = new Set();
async function fetch(path, opts = {}) {
  calls.push({ path, opts });
  const json = (status, body) => ({ ok: status < 300, status, json: async () => body });
  if (path === '/api/review/me') return json(200, { username: 'bat', displayName: 'Бат', stage: 'legal',
                                                   csrfHeader: 'X-CSRF-TOKEN', csrfToken: csrf });
  if (path.startsWith('/api/review/queue')) return json(200, ROWS.filter(r => !decided.has(r.row_id)));
  const q = new URLSearchParams(path.split('?')[1] || '');
  if (path.startsWith('/api/review/history/provision?')) {
    const id = Number(q.get('rowId'));
    if (id === holdRow) {
      holdRow = null;
      return new Promise(res => { release = () => res(json(200, [{ ...HIST[2][0], row_id: 1, actor_name: 'STALE' }])); });
    }
    return json(200, HIST[id] || []);
  }
  if (path.startsWith('/api/review/history?')) {
    const before = Number(q.get('before') || Infinity);
    return json(200, LOG.filter(e => e.id < before
                                   && (!q.get('kind') || e.kind === q.get('kind'))
                                   && (!q.get('mine') || e.actor === 'bat'))
                        .slice(0, Number(q.get('limit'))));
  }
  if (replies.length) {
    const r = replies.shift();
    if (r === 'network') throw new TypeError('Failed to fetch');
    return json(r.status, r.body);
  }
  const body = JSON.parse(opts.body);
  if (path === '/api/review/decide') decided.add(body.rowId);
  if (path === '/api/review/undo') decided.delete(body.rowId);
  return json(200, { updated: 1 });
}

let promptAnswer = null;
const handlers = {};
const ctx = { document, fetch, prompt: () => promptAnswer, addEventListener: (t, f) => { handlers[t] = f; },
              URLSearchParams, console };
vm.createContext(ctx);
vm.runInContext(script, ctx);

const tick = () => new Promise(r => setTimeout(r, 0));
const settle = async () => { for (let k = 0; k < 10; k++) await tick(); };
const main = () => el('#main').innerHTML;
const posts = () => calls.filter(c => c.opts.method === 'POST');
const gets = prefix => calls.filter(c => !c.opts.method && c.path.startsWith(prefix));
const hist = () => el('#rowHistory').innerHTML;
const items = html => (html.match(/<li/g) || []).length;
const press = k => handlers.keydown({ key: k, target: { tagName: 'BODY' }, preventDefault() {} });

(async () => {
  await settle();
  assert.match(el('#who').textContent, /Бат \(bat\)/);
  assert.strictEqual(el('#stage').textContent, 'Хууль зүйн баталгаа');
  assert.strictEqual(el('#count').textContent, '1 / 3');
  assert.match(main(), /14\.7 дугаар зүйлийн 5\.3 дахь хэсэг/, 'citation from heading_path');
  assert.match(main(), /<mark>дөрвөн зуун\nнэгжтэй<\/mark>/, 'highlight keeps line breaks');

  // 1. a failed decision stays on the row and says why
  replies.push({ status: 409, body: { message: 'STALE-MSG' } });
  await el('#ok').click(); await settle();
  assert.strictEqual(el('#count').textContent, '1 / 3', 'did not advance on 409');
  assert.strictEqual(el('#status').textContent, 'STALE-MSG');
  assert.strictEqual(el('#status').hidden, false);
  replies.push('network');
  await el('#ok').click(); await settle();
  assert.strictEqual(el('#count').textContent, '1 / 3', 'did not advance on network error');
  assert.match(el('#status').textContent, /Сервертэй холбогдож/);

  // 2. a double click sends one request
  const before = posts().length;
  el('#ok').click(); el('#ok').click(); await settle();
  assert.strictEqual(posts().length - before, 1, 'one POST for two clicks');
  assert.strictEqual(el('#count').textContent, '2 / 3');
  assert.strictEqual(el('#status').hidden, true, 'error cleared after success');
  const sent = JSON.parse(posts().at(-1).opts.body);
  assert.deepStrictEqual([sent.action, sent.rowId], ['approve', 1]);
  assert.strictEqual(posts().at(-1).opts.headers['X-CSRF-TOKEN'], 'tok-1');
  assert.ok(!('reviewer' in sent), 'reviewer comes from the account, not the page');

  // 2b. the provision's history under the claim; row 1's answer, late, is dropped
  assert.ok(gets('/api/review/history/provision?kind=penalty&rowId=1').length, 'row 1 history asked');
  assert.ok(gets('/api/review/history/provision?kind=deadline&rowId=2').length, 'row 2 history asked');
  release(); await settle();
  assert.ok(!hist().includes('STALE'), "row 1's late history did not land on row 2");
  assert.match(hist(), /Энэ заалтын түүх/);
  assert.strictEqual(items(hist()), 4, 'the carried-over removal of a reload is not listed');
  const li = hist().split('<li').slice(1);
  assert.match(li[0], /Уншилт зөв гэж шалгасан<\/span> · Хөгжүүлэгч/);
  assert.match(li[0], /2026-12-22 \d\d:\d\d/);
  assert.ok(!li[0].includes('5 day'), 'no value repeated for the row on screen');
  assert.match(li[1], /class="warn"/);
  assert.match(li[1], /Дахин ачаалахад шийдвэр алдагдсан<\/span> · дахин ачаалалт/);
  assert.match(li[1], /7 day · appeal/, 'the replaced row names its claim');
  assert.match(li[2], /Татгалзсан/);
  assert.match(li[2], /&lt;b&gt;буруу&lt;\/b&gt;/);
  assert.match(li[2], /Тухайн үеийн хуулийн бичвэр одоогийнхоос өөр байсан/);
  assert.ok(!hist().includes('<script>') && !hist().includes('<b>'), 'history escaped');
  assert.match(li[3], /class="warn"/);
  assert.match(li[3], /postgres — өгөгдлийн сангаас шууд/);

  // 3. markup and javascript: URLs from the data are inert
  assert.ok(!main().includes('<img'), 'article text escaped');
  assert.match(main(), /&lt;img src=x/);
  assert.ok(!main().includes('javascript:'), 'non-http link dropped');

  // 4. cancelling the reject prompt rejects nothing
  promptAnswer = null;
  const n = posts().length;
  await el('#no').click(); await settle();
  assert.strictEqual(posts().length, n, 'no POST after Cancel');
  assert.strictEqual(el('#count').textContent, '2 / 3');

  // 5. undo after a skip goes back to the undone row, and sends the action
  await el('#skip').click(); await settle();         // skip row 2
  assert.match(main(), /Замын хөдөлгөөний дүрмийн 12\.2/, 'durem citation');
  await el('#undo').click(); await settle();
  const u = posts().at(-1);
  assert.strictEqual(u.path, '/api/review/undo');
  assert.deepStrictEqual(JSON.parse(u.opts.body), { kind: 'penalty', rowId: 1, action: 'approve' });
  assert.strictEqual(el('#count').textContent, '1 / 3', 'back on row 1, not row 2');
  assert.match(main(), /14\.7 дугаар зүйл/);

  // 6. an expired CSRF token is refreshed once and the decision retried
  csrf = 'tok-2';
  replies.push({ status: 403, body: { status: 403, error: 'Forbidden' } });
  await el('#ok').click(); await settle();
  const last2 = posts().slice(-2);
  assert.strictEqual(last2[1].opts.headers['X-CSRF-TOKEN'], 'tok-2', 'retried with the fresh token');
  assert.strictEqual(el('#count').textContent, '2 / 3');

  // 7. a role refusal (403 with our message) is shown, not retried
  replies.push({ status: 403, body: { message: 'FORBIDDEN-MSG' } });
  const m = posts().length;
  await el('#ok').click(); await settle();
  assert.strictEqual(posts().length - m, 1, 'no retry');
  assert.strictEqual(el('#status').textContent, 'FORBIDDEN-MSG');

  // 8. end of the batch loads the next one; all skipped -> says so
  await el('#skip').click(); await settle();          // skip row 2 (still open)
  await el('#ok').click(); await settle();            // approve row 3 -> end -> reload
  assert.match(main(), /Хянах мөр үлдсэнгүй \(1 мөр алгассан\)/);

  // 9. the history list: no decisions from it, pages back, filters
  const p9 = posts().length;
  await el('#historyBtn').click(); await settle();
  assert.strictEqual(el('#desk').hidden, true, 'decision buttons hidden');
  assert.strictEqual(el('#mineWrap').hidden, false);
  assert.strictEqual(el('#historyBtn').textContent, 'Хянах руу буцах');
  assert.strictEqual(gets('/api/review/history?').at(-1).path, '/api/review/history?limit=50');
  assert.strictEqual(items(main()), 50);
  assert.match(main(), /14\.7 дугаар зүйлийн 5\.3 дахь хэсэг · Зөрчлийн тухай — 400 нэгж · unknown/);
  assert.match(main(), /id="more"/);
  press('1'); press('2'); press('0'); await settle();
  assert.strictEqual(posts().length, p9, 'number keys decide nothing in the list');
  await el('#more').click(); await settle();
  assert.strictEqual(gets('/api/review/history?').at(-1).path, '/api/review/history?limit=50&before=111');
  assert.strictEqual(items(main()), 60);
  assert.ok(!main().includes('id="more"'), 'no more pages');
  el('#mine').checked = true; await el('#mine').onchange(); await settle();
  assert.match(gets('/api/review/history?').at(-1).path, /mine=true/);
  assert.strictEqual(items(main()), 20);
  const queued = gets('/api/review/queue').length;
  el('#kind').value = 'penalty'; await el('#kind').onchange(); await settle();
  assert.match(gets('/api/review/history?').at(-1).path, /kind=penalty&mine=true/);
  assert.strictEqual(gets('/api/review/queue').length, queued, 'the queue waits until the desk is back');
  await el('#historyBtn').click(); await settle();
  assert.strictEqual(el('#desk').hidden, false);
  assert.match(gets('/api/review/queue').at(-1).path, /kind=penalty/, 'queue reloaded with the new filter');
  assert.strictEqual(el('#count').textContent, '1 / 1');

  console.log('review.html simulation: all checks passed');
})().catch(e => { console.error(e); process.exit(1); });
