// Habit analytics: ALL statistics are computed on the client, never on the ESP32 (plan.md Phase 7).
// The Android app (Kotlin or Flutter) must implement the same algorithm and pass the same fixtures
// in ./__fixtures__ (spec in docs/analytics.md).
import type { FeederEvent, LogRecord } from "./types";

export interface Meal {
  start: number;        // epoch s
  end: number;
  eatenG: number;       // grams removed from the bowl
  durationMin: number;
}

export interface DaySummary {
  day: string;          // local YYYY-MM-DD
  dispensedG: number;
  eatenG: number;
  meals: number;
  leftoverG: number;    // bowl weight at end of day
}

export const EATING = {
  /** A drop of at least this many grams between samples counts as eating. */
  minDropG: 2,
  /** Drops separated by more than this many minutes start a new meal. */
  gapMin: 10,
  /** Meals smaller than this are treated as noise (bumping the bowl). */
  minMealG: 3,
};

/** Group bowl-weight decreases into eating sessions. Weight increases (feeds) are ignored. */
export function detectMeals(records: LogRecord[]): Meal[] {
  const samples = records.filter((r) => r.type !== "event").sort((a, b) => a.ts - b.ts);
  const meals: Meal[] = [];
  let cur: Meal | null = null;
  for (let i = 1; i < samples.length; i++) {
    const prev = samples[i - 1];
    const s = samples[i];
    const drop = prev.bowl_g - s.bowl_g;
    if (drop < EATING.minDropG) continue;
    if (cur && s.ts - cur.end <= EATING.gapMin * 60) {
      cur.end = s.ts;
      cur.eatenG += drop;
    } else {
      if (cur) meals.push(cur);
      cur = { start: prev.ts, end: s.ts, eatenG: drop, durationMin: 0 };
    }
  }
  if (cur) meals.push(cur);
  return meals
    .filter((m) => m.eatenG >= EATING.minMealG)
    .map((m) => ({ ...m, eatenG: round1(m.eatenG), durationMin: round1((m.end - m.start) / 60) }));
}

export function dailySummaries(records: LogRecord[], events: FeederEvent[], tzOffsetMin = 7 * 60): DaySummary[] {
  const localDay = (ts: number) => new Date((ts + tzOffsetMin * 60) * 1000).toISOString().slice(0, 10);
  const days = new Map<string, DaySummary>();
  const get = (d: string) => {
    if (!days.has(d)) days.set(d, { day: d, dispensedG: 0, eatenG: 0, meals: 0, leftoverG: 0 });
    return days.get(d)!;
  };
  for (const e of events) {
    if (e.type === "feed_done") get(localDay(e.ts)).dispensedG += Number(e.data.dispensed_g ?? 0);
  }
  for (const m of detectMeals(records)) {
    const d = get(localDay(m.start));
    d.eatenG += m.eatenG;
    d.meals += 1;
  }
  const sorted = [...records].sort((a, b) => a.ts - b.ts);
  for (const r of sorted) get(localDay(r.ts)).leftoverG = r.bowl_g;
  return [...days.values()]
    .map((d) => ({ ...d, dispensedG: round1(d.dispensedG), eatenG: round1(d.eatenG), leftoverG: round1(d.leftoverG) }))
    .sort((a, b) => a.day.localeCompare(b.day));
}

/**
 * Linear fit of hopper distance over time → days until the hopper reaches `emptyMm`.
 * Returns null when there is not enough data or the level isn't falling.
 */
export function daysUntilEmpty(records: LogRecord[], emptyMm: number): number | null {
  const pts = records.filter((r) => r.hopper_mm > 0).map((r) => [r.ts / 86400, r.hopper_mm] as const);
  if (pts.length < 2) return null;
  const n = pts.length;
  const mx = pts.reduce((s, p) => s + p[0], 0) / n;
  const my = pts.reduce((s, p) => s + p[1], 0) / n;
  const sxy = pts.reduce((s, p) => s + (p[0] - mx) * (p[1] - my), 0);
  const sxx = pts.reduce((s, p) => s + (p[0] - mx) ** 2, 0);
  if (sxx === 0) return null;
  const slope = sxy / sxx;            // mm per day; distance GROWS as food is used
  if (slope <= 0) return null;
  const last = pts[n - 1];
  return round1(Math.max(0, (emptyMm - last[1]) / slope));
}

/** Flags appetite changes: today's intake vs. the median of the previous 7 days (±30 %). */
export function appetiteAlert(days: DaySummary[]): "low" | "high" | null {
  if (days.length < 4) return null;
  const today = days[days.length - 1].eatenG;
  const prev = days.slice(-8, -1).map((d) => d.eatenG).sort((a, b) => a - b);
  const median = prev[Math.floor(prev.length / 2)];
  if (median <= 0) return null;
  if (today < median * 0.7) return "low";
  if (today > median * 1.3) return "high";
  return null;
}

function round1(x: number) {
  return Math.round(x * 10) / 10;
}
