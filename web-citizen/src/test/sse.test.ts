import { describe, expect, it } from 'vitest';
import { sseParser } from '../lib/sse';

describe('the event-stream parser', () => {
  it('reads events as Spring writes them', () => {
    const p = sseParser();
    expect(p.feed('event:progress\ndata:{"step":"Журам хайж байна"}\n\nevent:answer\ndata:{}\n\n')).toEqual([
      { event: 'progress', data: '{"step":"Журам хайж байна"}' },
      { event: 'answer', data: '{}' },
    ]);
  });

  it('waits for the blank line, wherever the chunks are cut', () => {
    const text = 'event: answer\r\ndata: {"a":1}\r\n\r\n';
    for (let cut = 1; cut < text.length; cut++) {
      const p = sseParser();
      const events = [...p.feed(text.slice(0, cut)), ...p.feed(text.slice(cut))];
      expect(events, `cut at ${cut}`).toEqual([{ event: 'answer', data: '{"a":1}' }]);
    }
    const p = sseParser();
    expect(p.feed('event:answer\ndata:{}\n')).toEqual([]);
    expect(p.feed('\n')).toEqual([{ event: 'answer', data: '{}' }]);
  });

  it('takes any of the three line endings', () => {
    expect(sseParser().feed('data:a\rdata:b\r\rdata:c\n\n')).toEqual([
      { event: 'message', data: 'a\nb' },
      { event: 'message', data: 'c' },
    ]);
  });

  it('joins the data lines of one event and removes one leading space only', () => {
    expect(sseParser().feed('data: one\ndata:  two\ndata\n\n')).toEqual([{ event: 'message', data: 'one\n two\n' }]);
  });

  it('skips comments, unknown fields and events without data, and forgets the name after each event', () => {
    const p = sseParser();
    expect(p.feed(': keep-alive\n\nevent:progress\n\nid:7\nretry:1000\nevent:answer\ndata:x\n\ndata:y\n\n')).toEqual([
      { event: 'answer', data: 'x' },
      { event: 'message', data: 'y' },
    ]);
  });
});
