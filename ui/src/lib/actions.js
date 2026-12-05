/**
 * Focuses (and selects the text of) an input when it appears. The `autofocus` attribute only works on page load,
 * so inputs that appear after a click (rename forms, "new board") need this instead.
 */
export function focusOnMount(node) {
  const t = setTimeout(() => {
    node.focus();
    node.select?.();
  });
  return { destroy: () => clearTimeout(t) };
}
