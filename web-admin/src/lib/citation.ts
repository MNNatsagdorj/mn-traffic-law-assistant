// The citation the product itself serves (HybridRetriever.Chunk.citation in
// the backend). The ordinal suffix follows vowel harmony, so it is taken from
// headingPath rather than built; Замын хөдөлгөөний дүрэм has no зүйл at all.
export interface Cited {
  headingPath: string | null;
  lawId: string | null;
  article: string | null;
  part: string | null;
}

export function citation(row: Cited): string {
  const h = row.headingPath ?? '';
  const z = h.indexOf(' зүйл');
  if (z > 0) return h.slice(0, z) + ' зүйл' + (row.part ? 'ийн ' + row.part + ' дахь хэсэг' : '');
  if (row.lawId === 'durem') {
    return 'Замын хөдөлгөөний дүрмийн ' + (row.article ?? '')
      + (row.part && row.part !== row.article ? ' · ' + row.part : '');
  }
  return (row.article ?? '') + ' дугаар зүйл' + (row.part ? ' · ' + row.part : '');
}

/** Only http(s) links from the data become links. */
export function safeUrl(url: string | null | undefined): string | null {
  return url && /^https?:\/\//i.test(url) ? url : null;
}
