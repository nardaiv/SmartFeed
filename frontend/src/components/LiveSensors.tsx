// Live readings from the feeder's sensors, with how fresh they are and a progress bar while a feed runs.
import { useEffect, useState } from "react";
import type { Status } from "../lib/types";

const FEEDING = ["prechime", "opening", "dispensing", "closing", "settle"];

/** What to show for the battery: never a made-up number. */
export function batteryText(s: Status): { text: string; warn: boolean } {
  if (s.battery === false) return { text: "No battery (powered by USB)", warn: false };
  if (s.vbat_mv > 2500) return { text: `${(s.vbat_mv / 1000).toFixed(2)} V`, warn: s.vbat_mv < 3400 };
  if (s.battery === true) return { text: "Waiting for a reading", warn: false };
  return { text: "Not reported by this firmware", warn: false };   // firmware older than the battery setting
}

/** "Live" while updates keep arriving; otherwise how long ago the last one was. */
export function freshness(ageS: number): { label: string; state: "live" | "slow" | "stale" } {
  if (ageS <= 5) return { label: "Live", state: "live" };
  const label = ageS < 90 ? `Updated ${ageS} s ago` : `Updated ${Math.round(ageS / 60)} min ago`;
  return { label, state: ageS <= 20 ? "slow" : "stale" };
}

/** Green "Live" dot, or how old the readings are. Ticks by itself so it ages even when nothing arrives. */
export function FreshBadge({ updatedAt }: { updatedAt: number | null }) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, []);
  const fresh = freshness(updatedAt ? Math.max(0, Math.round((now - updatedAt) / 1000)) : 999);
  return <span className={`fresh ${fresh.state}`}><i aria-hidden="true" />{fresh.label}</span>;
}

export function LiveSensors({ status: s, updatedAt }: { status: Status; updatedAt: number | null }) {
  const bat = batteryText(s);
  const feeding = FEEDING.includes(s.feeder) && (s.feed_target_g ?? 0) > 0;
  const target = s.feed_target_g ?? 0;
  const got = Math.min(s.feed_dispensed_g ?? 0, target);

  return (
    <section className="card sensors" aria-label="Live sensors">
      <div className="sensors-head">
        <h2>Live sensors</h2>
        <FreshBadge updatedAt={updatedAt} />
      </div>
      {feeding && (
        <div className="pour">
          <div className="row"><span>Dispensing</span><strong>{got.toFixed(0)} of {target.toFixed(0)} g</strong></div>
          <progress max={target} value={got} />
        </div>
      )}
      <dl className="readings">
        <dt>Bowl weight</dt><dd>{s.bowl_g.toFixed(1)} g</dd>
        <dt>Food distance</dt><dd>{s.hopper_mm > 0 ? `${Math.round(s.hopper_mm)} mm · ${s.hopper_pct}% left` : "No reading"}</dd>
        <dt>Battery</dt><dd className={bat.warn ? "warn" : ""}>{bat.text}</dd>
        <dt>Wi-Fi signal</dt><dd>{s.rssi ? `${s.rssi} dBm` : "—"}</dd>
      </dl>
    </section>
  );
}
