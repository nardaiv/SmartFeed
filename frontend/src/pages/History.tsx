// 🟥 MUST: feeding history log. 🟦 EXT: client-side habit analytics (the ESP32 only stores raw data).
import { useEffect, useState } from "react";
import { appetiteAlert, dailySummaries, daysUntilEmpty, detectMeals, type DaySummary, type Meal } from "../lib/analytics";
import { dayKey } from "../lib/logs";
import type { Transport } from "../lib/transport";
import type { FeederEvent, LogRecord } from "../lib/types";
import { Bars } from "../components/Bars";

export function History({ transport, events }: { transport: Transport; events: FeederEvent[] }) {
  const [records, setRecords] = useState<LogRecord[]>([]);
  const [allEvents, setAllEvents] = useState<FeederEvent[]>(events);
  const [emptyMm, setEmptyMm] = useState(250);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    (async () => {
      const now = Math.floor(Date.now() / 1000);
      const days = Array.from({ length: 7 }, (_, i) => dayKey(now - i * 86400));
      const chunks = await Promise.all(days.map((d) => transport.logs(d).catch(() => [])));
      setRecords(chunks.flat());
      setAllEvents(await transport.events().catch(() => events));
      setEmptyMm((await transport.getConfig().catch(() => null))?.hopper.empty_mm ?? 250);
      setLoading(false);
    })();
  }, [transport]);

  if (loading) return <p className="center">Loading 7 days of logs…</p>;
  const days: DaySummary[] = dailySummaries(records, allEvents);
  const meals: Meal[] = detectMeals(records).slice(-10).reverse();
  const left = daysUntilEmpty(records, emptyMm);
  const alert = appetiteAlert(days);
  const feeds = allEvents.filter((e) => e.type.startsWith("feed_")).slice(-20).reverse();

  return (
    <>
      <section className="card">
        <h2>Eaten per day</h2>
        <Bars data={days.map((d) => ({ label: d.day.slice(5), value: d.eatenG }))} unit="g" />
        {alert && <p className={`banner ${alert}`}>Appetite looks {alert === "low" ? "lower" : "higher"} than usual today.</p>}
        <p className="muted small">{left !== null ? `Hopper empty in about ${left} days` : "Not enough data to estimate the hopper"}</p>
      </section>
      <section className="card">
        <h2>Meals</h2>
        <ul className="events">
          {meals.map((m) => (
            <li key={m.start}><time>{new Date(m.start * 1000).toLocaleString()}</time> ate {m.eatenG} g in {m.durationMin} min</li>
          ))}
          {meals.length === 0 && <li className="muted">No meals detected yet</li>}
        </ul>
      </section>
      <section className="card">
        <h2>Feeding log</h2>
        <ul className="events">
          {feeds.map((e, i) => (
            <li key={i}>
              <time>{new Date(e.ts * 1000).toLocaleString()}</time> {e.type.replace("feed_", "")}
              {e.data.dispensed_g !== undefined && ` · ${Number(e.data.dispensed_g).toFixed(1)} g`} <span className="muted">({e.source})</span>
            </li>
          ))}
        </ul>
      </section>
    </>
  );
}
