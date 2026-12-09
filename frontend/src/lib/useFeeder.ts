// React hook: live status + latest events from the active transport, plus browser notifications.
import { useEffect, useRef, useState } from "react";
import type { Transport } from "./transport";
import type { FeederEvent, Status } from "./types";

const NOTIFY: Partial<Record<FeederEvent["type"], (e: FeederEvent) => string>> = {
  low_food: (e) => `Hopper is low (${e.data.hopper_pct ?? "?"}%)`,
  feed_fault: (e) => `Feeding failed: ${e.data.reason ?? "unknown"}`,
  feed_done: (e) => `Fed ${Number(e.data.dispensed_g ?? 0).toFixed(0)} g`,
  feed_missed: () => "A scheduled meal was missed",
  battery_low: () => "Feeder battery is low",
};

export function useFeeder(t: Transport) {
  const [status, setStatus] = useState<Status | null>(null);
  const [events, setEvents] = useState<FeederEvent[]>([]);
  const [updatedAt, setUpdatedAt] = useState<number | null>(null);   // when the last status arrived (ms)
  const [error, setError] = useState<string | null>(null);
  const [ota, setOta] = useState<{ phase: string; pct?: number } | null>(null);
  const tRef = useRef(t);
  tRef.current = t;

  useEffect(() => {
    let alive = true;
    t.status().then((s) => { if (alive) { setStatus(s); setUpdatedAt(Date.now()); } }).catch((e) => alive && setError(String(e)));
    t.events().then((ev) => alive && setEvents(ev.slice(-50).reverse())).catch(() => {});
    const unsub = t.subscribe((f) => {
      if (f.t === "status") { setStatus(f.d); setUpdatedAt(Date.now()); setError(null); }
      if (f.t === "event") {
        setEvents((prev) => [f.d, ...prev].slice(0, 50));
        const msg = NOTIFY[f.d.type]?.(f.d);
        if (msg && "Notification" in window && Notification.permission === "granted") {
          new Notification("SmartFeed", { body: msg });
        }
      }
      if (f.t === "ota") setOta(f.d);
    });
    return () => { alive = false; unsub(); };
  }, [t]);

  return { status, events, error, ota, updatedAt };
}
