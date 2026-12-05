const SEAL_COLOR = "rgba(204, 28, 28, 0.91)";
const DEFAULT_MAIN_TEXT = "模拟测试专用章";
const DEFAULT_SUB_TEXT = "电子签章模拟";

function normalize(raw: string | undefined, fallback: string, maxChars: number) {
  if (raw === undefined) return fallback;
  const trimmed = raw.trim();
  if (!trimmed) return fallback;
  const chars = [...trimmed];
  return chars.length <= maxChars ? trimmed : chars.slice(0, maxChars).join("");
}

function drawStar(
  ctx: CanvasRenderingContext2D,
  cx: number,
  cy: number,
  outerRadius: number,
  innerRadius: number,
) {
  ctx.beginPath();
  for (let i = 0; i < 10; i++) {
    const r = i % 2 === 0 ? outerRadius : innerRadius;
    const angle = ((-90 + i * 36) * Math.PI) / 180;
    const x = cx + r * Math.cos(angle);
    const y = cy + r * Math.sin(angle);
    if (i === 0) ctx.moveTo(x, y);
    else ctx.lineTo(x, y);
  }
  ctx.closePath();
  ctx.fill();
}

export function renderMockSealDataUrl(mainText?: string, subText?: string): string {
  if (typeof document === "undefined") return "";
  const size = 240;
  const canvas = document.createElement("canvas");
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext("2d");
  if (!ctx) return "";

  const resolvedMain = normalize(mainText, DEFAULT_MAIN_TEXT, 24);
  const resolvedSub = subText === undefined ? DEFAULT_SUB_TEXT : normalize(subText, "", 16);

  const cx = size / 2;
  const cy = size / 2;

  ctx.clearRect(0, 0, size, size);
  ctx.strokeStyle = SEAL_COLOR;
  ctx.fillStyle = SEAL_COLOR;

  // 外粗圆环与内细圆环
  ctx.lineWidth = 5.6;
  ctx.beginPath();
  ctx.arc(cx, cy, 110, 0, Math.PI * 2);
  ctx.stroke();

  ctx.lineWidth = 1.8;
  ctx.beginPath();
  ctx.arc(cx, cy, 102, 0, Math.PI * 2);
  ctx.stroke();

  // 中央五角星
  drawStar(ctx, cx, cy, 31, 12);

  // 上弧形主文字
  const chars = [...resolvedMain];
  if (chars.length > 0) {
    const fontSize = chars.length <= 10 ? 19 : chars.length <= 16 ? 16 : 12.5;
    ctx.font = `700 ${fontSize}px "Microsoft YaHei", "PingFang SC", "Noto Sans SC", serif`;
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";

    const radius = 81;
    const spanDeg = Math.min(250, Math.max(96, chars.length * 22));
    const startDeg = -90 - spanDeg / 2;
    const stepDeg = chars.length === 1 ? 0 : spanDeg / (chars.length - 1);

    for (let i = 0; i < chars.length; i++) {
      const angleDeg = chars.length === 1 ? -90 : startDeg + i * stepDeg;
      const angleRad = (angleDeg * Math.PI) / 180;
      const x = cx + radius * Math.cos(angleRad);
      const y = cy + radius * Math.sin(angleRad);

      ctx.save();
      ctx.translate(x, y);
      ctx.rotate(angleRad + Math.PI / 2);
      ctx.fillText(chars[i]!, 0, 0);
      ctx.restore();
    }
  }

  // 下方横排副文字
  if (resolvedSub) {
    const subChars = [...resolvedSub];
    const fontSize = subChars.length <= 6 ? 15 : subChars.length <= 10 ? 12.5 : 10.5;
    ctx.font = `700 ${fontSize}px "Microsoft YaHei", "PingFang SC", "Noto Sans SC", serif`;
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    ctx.fillText(resolvedSub, cx, cy + 54, 136);
  }

  return canvas.toDataURL("image/png");
}
