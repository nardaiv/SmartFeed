// First-time setup in the browser (any gadget): join the feeder's hotspot, then pick home Wi-Fi.
import { useEffect, useState } from "react";
import type { Transport } from "../lib/transport";

interface Net { ssid: string; rssi: number; secure: boolean }

export function Setup({ transport }: { transport: Transport }) {
  const [nets, setNets] = useState<Net[]>([]);
  const [ssid, setSsid] = useState("");
  const [pass, setPass] = useState("");
  const [state, setState] = useState<"scan" | "form" | "saving" | "done" | "error">("scan");
  const [err, setErr] = useState("");

  const scan = () => {
    setState("scan");
    fetch("/api/wifi/scan").then((r) => r.json()).then((n: Net[]) => {
      setNets(n.sort((a, b) => b.rssi - a.rssi));
      setState("form");
    }).catch((e) => { setErr(String(e)); setState("error"); });
  };
  useEffect(scan, []);

  const save = async () => {
    setState("saving");
    // Give the feeder the correct time right away (the phone/laptop clock).
    await transport.command({ cmd: "set_time", args: { epoch: Math.floor(Date.now() / 1000) } }).catch(() => {});
    const res = await fetch("/api/wifi", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ ssid, pass }),
    });
    if (res.ok) setState("done");
    else { setErr(`HTTP ${res.status}`); setState("error"); }
  };

  return (
    <div className="app setup">
      <h1>🐾 Feeder setup</h1>
      {state === "scan" && <p>Scanning for Wi-Fi networks…</p>}
      {state === "form" && (
        <section className="card">
          <label>Network
            <select value={ssid} onChange={(e) => setSsid(e.target.value)}>
              <option value="">Choose…</option>
              {nets.map((n) => <option key={n.ssid} value={n.ssid}>{n.ssid} ({n.rssi} dBm){n.secure ? " 🔒" : ""}</option>)}
            </select>
          </label>
          <label>Or type it <input value={ssid} onChange={(e) => setSsid(e.target.value)} /></label>
          <label>Password <input type="password" value={pass} onChange={(e) => setPass(e.target.value)} /></label>
          <div className="row">
            <button onClick={scan}>Rescan</button>
            <button className="primary" disabled={!ssid} onClick={save}>Connect</button>
          </div>
        </section>
      )}
      {state === "saving" && <p>Saving…</p>}
      {state === "done" && (
        <section className="card">
          <p>✓ Saved. The feeder is restarting and joining <strong>{ssid}</strong>.</p>
          <p>Reconnect this device to your home Wi-Fi and open <a href="http://petfeeder.local">http://petfeeder.local</a>
            {" "}(or the IP shown on the feeder's screen, Network page).</p>
        </section>
      )}
      {state === "error" && <p className="banner low">Error: {err} <button onClick={scan}>Retry</button></p>}
      <p className="muted small">Prefer the app? Open the Pet Feeder Android app and choose "Set up over Bluetooth".</p>
    </div>
  );
}
