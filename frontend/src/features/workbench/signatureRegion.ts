export function formatSignatureRegion(rect: readonly number[]): string {
  const [left, bottom, right, top] = rect.map((coordinate) => coordinate.toFixed(2));
  return `左下 (${left}, ${bottom}) · 右上 (${right}, ${top})`;
}
