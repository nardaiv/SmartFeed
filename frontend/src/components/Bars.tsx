// Tiny dependency-free SVG bar chart: keeps the single-file device build small (no chart library).
import { useLayoutEffect, useRef, useState } from "react";

export function Bars({ data, unit }: { data: { label: string; value: number }[]; unit: string }) {
  const box = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(0);
  const empty = data.length === 0;
  useLayoutEffect(() => {
    if (!box.current) return;
    const ro = new ResizeObserver(([e]) => setWidth(Math.round(e.contentRect.width)));
    ro.observe(box.current);
    return () => ro.disconnect();
  }, [empty]);

  if (empty) return <p className="muted">No data yet</p>;
  const max = Math.max(1, ...data.map((d) => d.value));
  // Phones keep a 300-unit drawing that scales to fit. Wide cards are drawn 1:1, so text doesn't blow up.
  const wide = width > 560;
  const w = wide ? width : 300, h = wide ? 180 : 120, gap = wide ? 16 : 6;
  const slot = (w - gap * (data.length - 1)) / data.length;
  const bw = wide ? Math.min(slot, 72) : slot;
  return (
    <div ref={box}>
      <svg viewBox={`0 0 ${w} ${h + 18}`} className={wide ? "bars wide" : "bars"} role="img" aria-label="bar chart">
        {data.map((d, i) => {
          const bh = (d.value / max) * (h - 14);
          const x = i * (slot + gap) + (slot - bw) / 2;
          return (
            <g key={d.label}>
              <rect x={x} y={h - bh} width={bw} height={bh} rx={3} />
              <text x={x + bw / 2} y={h - bh - 3} textAnchor="middle" className="v">{Math.round(d.value)}{unit}</text>
              <text x={x + bw / 2} y={h + 14} textAnchor="middle">{d.label}</text>
            </g>
          );
        })}
      </svg>
    </div>
  );
}
