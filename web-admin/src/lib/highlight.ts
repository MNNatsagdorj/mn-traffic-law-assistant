// Where the parsed excerpt sits in the article text, matching its words
// separated by any whitespace, so the article keeps its line breaks. No
// match, no highlight, rather than a wrong span. The caller renders the three
// parts as text (never as HTML): the article is scraped from legalinfo.mn.
export interface Highlighted {
  before: string;
  match: string;
  after: string;
}

export function highlight(text: string, excerpt: string | null | undefined): Highlighted | null {
  const words = (excerpt ?? '').trim().split(/\s+/).filter(Boolean)
    .map(w => w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  if (!words.length) return null;
  const m = new RegExp(words.join('\\s+')).exec(text);
  if (!m) return null;
  return { before: text.slice(0, m.index), match: m[0], after: text.slice(m.index + m[0].length) };
}
