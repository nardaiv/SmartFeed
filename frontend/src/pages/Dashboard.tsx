// 🟥 MUST (original plan): status card, Instant Feed button, portion slider.
import { useState } from "react";
import type { Transport } from "../lib/transport";
import type { useFeeder } from "../lib/useFeeder";
import { FreshBadge, LiveSensors } from "../components/LiveSensors";

export function Dashboard({ transport, live }: { transport: Transport; live: ReturnType<typeof useFeeder> }) {
  const [grams, setGrams] = useState(20);
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<string | null>(null);
  const s = live.status;

  const feed = async () => {
    setBusy(true);
    setMsg(null);
    try {
      const ack = await transport.command({ cmd: "feed", args: { grams } });
      setMsg(ack.ok ? `Dispensing ${grams} g…` : `Error: ${ack.error}`);
    } catch (e) {
      setMsg(String(e));
    } finally {
      setBusy(false);
    }
  };

  if (!s) return <p className="center">{live.error ? `Can't reach the feeder: ${live.error}` : "Connecting…"}</p>;
  const next = s.next_feed ? new Date(s.next_feed.ts * 1000) : null;

  return (
    <>
      <section className="card grid2 stats">
        <div className="stats-head"><FreshBadge updatedAt={live.updatedAt} /></div>
        <Stat label="Bowl" value={`${s.bowl_g.toFixed(1)} g`} />
        <Stat label="Hopper" value={`${s.hopper_pct}%`} warn={s.hopper_pct < 15} />
        <Stat label="Feeder" value={s.feeder} warn={s.feeder === "fault"} />
        <Stat label="Next meal" value={next ? `${next.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })} · ${s.next_feed!.grams} g` : "—"} />
      </section>

      <section className="card feed">
        <h2>Instant feed</h2>
        <label className="row">
          <input type="range" min={5} max={100} step={5} value={grams} onChange={(e) => setGrams(+e.target.value)} />
          <strong>{grams} g</strong>
        </label>
        <button className="primary big" disabled={busy || s.feeder !== "idle"} onClick={feed}>
          {s.feeder === "idle" ? "Feed now" : `Busy: ${s.feeder}`}
        </button>
        {msg && <p className="muted">{msg}</p>}
      </section>

      <LiveSensors status={s} updatedAt={live.updatedAt} />

      <section className="card activity">
        <h2>Recent activity</h2>
        <ul className="events">
          {live.events.slice(0, 6).map((e, i) => (
            <li key={i}><time>{new Date(e.ts * 1000).toLocaleTimeString()}</time> {e.type.replace(/_/g, " ")} <span className="muted">({e.source})</span></li>
          ))}
          {live.events.length === 0 && <li className="muted">No events yet</li>}
        </ul>
      </section>

      <p className="muted small statusline">
        Wi-Fi {s.wifi} {s.rssi ? `(${s.rssi} dBm)` : ""} · BLE {s.ble} · Cloud {s.cloud}
      </p>
    </>
  );
}

function Stat({ label, value, warn }: { label: string; value: string; warn?: boolean }) {
  return (
    <div className={`stat ${warn ? "warn" : ""}`}>
      <span className="muted small">{label}</span>
      <strong>{value}</strong>
    </div>
  );
}
