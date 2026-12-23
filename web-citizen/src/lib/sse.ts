// A parser for text/event-stream, fed as the bytes arrive. EventSource cannot
// be used: it only sends GET, and a question must never be in a URL.

export interface SseEvent {
  /** "message" when the stream names none. */
  event: string;
  data: string;
}

/**
 * feed() returns the events the new text completed. A line may end in \n,
 * \r\n or \r, and a chunk may end anywhere: in the middle of a line, or
 * between the \r and the \n of one line ending.
 */
export function sseParser() {
  let buffer = '';
  let event = '';
  let data: string[] = [];

  function line(text: string, done: SseEvent[]) {
    if (text === '') {
      // A blank line ends the event; one with no data is not an event.
      if (data.length) done.push({ event: event || 'message', data: data.join('\n') });
      event = '';
      data = [];
      return;
    }
    if (text.startsWith(':')) return; // a comment, used as a keep-alive
    const colon = text.indexOf(':');
    const field = colon < 0 ? text : text.slice(0, colon);
    let value = colon < 0 ? '' : text.slice(colon + 1);
    if (value.startsWith(' ')) value = value.slice(1);
    if (field === 'event') event = value;
    else if (field === 'data') data.push(value);
    // id and retry mean nothing here: a question is asked once, never resumed.
  }

  return {
    feed(text: string): SseEvent[] {
      buffer += text;
      const done: SseEvent[] = [];
      let start = 0;
      for (;;) {
        let end = -1;
        let width = 0;
        for (let k = start; k < buffer.length; k++) {
          const c = buffer.charCodeAt(k);
          if (c === 10) { end = k; width = 1; break; }
          if (c === 13) {
            // The \n of this \r may be in the next chunk: wait for it.
            if (k + 1 === buffer.length) break;
            end = k;
            width = buffer.charCodeAt(k + 1) === 10 ? 2 : 1;
            break;
          }
        }
        if (end < 0) break;
        line(buffer.slice(start, end), done);
        start = end + width;
      }
      buffer = buffer.slice(start);
      return done;
    },
  };
}
