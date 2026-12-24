import { useState } from 'react';

/**
 * A button's words that change with its state (Хадгалах → Хадгалж байна…).
 * Once they have changed, each new text is a new element that sharpens in
 * from a slight blur (.label-swap in index.css). The first text, shown with
 * the button, simply appears with it.
 */
export function SwapText({ text }: { text: string }) {
  const [first] = useState(text);
  const [changed, setChanged] = useState(false);
  if (!changed && text !== first) setChanged(true);
  return <span key={text} className={changed || text !== first ? 'label-swap' : undefined}>{text}</span>;
}
