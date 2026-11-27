// Tiny dependency-free SVG bar chart: keeps the single-file device build small (no chart library).
export function Bars({ data, unit }: { data: { label: string; value: number }[]; unit: string }) {
  if (data.length === 0) return <p className="muted">No data yet</p>;
  const max = Math.max(1, ...data.map((d) => d.value));
  const w = 300, h = 120, gap = 6;
  const bw = (w - gap * (data.length - 1)) / data.length;
  return (
    <svg viewBox={`0 0 ${w} ${h + 18}`} className="bars" role="img" aria-label="bar chart">
      {data.map((d, i) => {
        const bh = (d.value / max) * (h - 14);
        const x = i * (bw + gap);
        return (
          <g key={d.label}>
            <rect x={x} y={h - bh} width={bw} height={bh} rx={3} />
            <text x={x + bw / 2} y={h - bh - 3} textAnchor="middle" className="v">{Math.round(d.value)}{unit}</text>
            <text x={x + bw / 2} y={h + 14} textAnchor="middle">{d.label}</text>
          </g>
        );
      })}
    </svg>
  );
}
