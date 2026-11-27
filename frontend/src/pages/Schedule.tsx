// 🟥 MUST (original plan): schedule editor + portion targets.
import { useEffect, useState } from "react";
import type { Transport } from "../lib/transport";
import type { Config, ScheduleSlot } from "../lib/types";

export function Schedule({ transport }: { transport: Transport }) {
  const [cfg, setCfg] = useState<Config | null>(null);
  const [slots, setSlots] = useState<ScheduleSlot[]>([]);
  const [saved, setSaved] = useState<string | null>(null);

  useEffect(() => {
    transport.getConfig().then((c) => { setCfg(c); setSlots(c.schedule); }).catch((e) => setSaved(String(e)));
  }, [transport]);

  const update = (i: number, patch: Partial<ScheduleSlot>) =>
    setSlots((s) => s.map((x, j) => (j === i ? { ...x, ...patch } : x)));

  const add = () => setSlots((s) => [...s, { id: Math.max(0, ...s.map((x) => x.id)) + 1, time: "12:00", grams: 20, enabled: true }]);
  const remove = (i: number) => setSlots((s) => s.filter((_, j) => j !== i));

  const save = async () => {
    try {
      const c = await transport.putConfig({ schedule: slots });
      setCfg(c);
      setSaved("Saved ✓");
    } catch (e) {
      setSaved(`Error: ${e}`);
    }
  };

  if (!cfg) return <p className="center">{saved ?? "Loading…"}</p>;
  return (
    <section className="card">
      <h2>Feeding schedule</h2>
      {slots.map((s, i) => (
        <div key={s.id} className="row slot">
          <input type="checkbox" checked={s.enabled} onChange={(e) => update(i, { enabled: e.target.checked })} />
          <input type="time" value={s.time} onChange={(e) => update(i, { time: e.target.value })} />
          <input type="number" min={5} max={200} value={s.grams} onChange={(e) => update(i, { grams: +e.target.value })} />
          <span>g</span>
          <button className="link" onClick={() => remove(i)}>✕</button>
        </div>
      ))}
      <div className="row">
        <button onClick={add} disabled={slots.length >= 8}>+ Add meal</button>
        <button className="primary" onClick={save}>Save</button>
      </div>
      {saved && <p className="muted">{saved}</p>}
      <p className="muted small">Times are in the feeder's timezone ({cfg.tz}). The feeder keeps this schedule in ECO mode too.</p>
    </section>
  );
}
