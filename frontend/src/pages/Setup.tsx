// First-time setup in the browser (any gadget): join the feeder's hotspot, then pick home Wi-Fi.
import { useEffect, useState } from "react";
import { localFetch, type Transport } from "../lib/transport";

interface Net { ssid: string; rssi: number; secure: boolean }

export function Setup({ transport }: { transport: Transport }) {
  const [nets, setNets] = useState<Net[]>([]);
  const [ssid, setSsid] = useState("");
  const [pass, setPass] = useState("");
  const [state, setState] = useState<"scan" | "form" | "saving" | "done" | "error">("scan");
  const [err, setErr] = useState("");
  const [ip, setIp] = useState("");

  const scan = () => {
    setState("scan");
    (async () => {
      // The feeder scans asynchronously: 202 while scanning, 200 with the list when done.
      for (let i = 0; i < 20; i++) {
        const res = await localFetch("/api/wifi/scan").catch(() => null);
        if (res?.status === 200) {
          const n: Net[] = await res.json();
          setNets(n.sort((a, b) => b.rssi - a.rssi));
          setState("form");
          return;
        }
        await new Promise((r) => setTimeout(r, 700));
      }
      setErr("Wi-Fi scan timed out. You can still type the network name.");
      setState("form");
    })();
  };
  useEffect(scan, []);

  const save = async () => {
    setState("saving");
    // Give the feeder the correct time right away (the phone/laptop clock).
    await transport.command({ cmd: "set_time", args: { epoch: Math.floor(Date.now() / 1000) } }).catch(() => {});
    const res = await localFetch("/api/wifi", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ ssid, pass }),
    }).catch(() => null);
    if (!res || !res.ok) { setErr(res ? `HTTP ${res.status}` : "feeder unreachable"); setState("error"); return; }

    // The feeder tests the connection (up to 15 s). Its hotspot can briefly drop while the radio
    // switches channel, so poll and tolerate failed requests.
    for (let i = 0; i < 40; i++) {
      await new Promise((r) => setTimeout(r, 1000));
      const st = await localFetch("/api/wifi/status").then((r) => r.json()).catch(() => null);
      if (st?.state === "ok") { setIp(st.ip); setState("done"); return; }
      if (st?.state === "fail") { setErr(st.error ?? "could not connect"); setState("error"); return; }
    }
    setErr("no answer from the feeder: check its screen");
    setState("error");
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
          {err && <p className="muted small">{err}</p>}
          <label>Or type it <input value={ssid} onChange={(e) => setSsid(e.target.value)} /></label>
          <label>Password <input type="password" value={pass} onChange={(e) => setPass(e.target.value)} /></label>
          <div className="row">
            <button onClick={scan}>Rescan</button>
            <button className="primary" disabled={!ssid} onClick={save}>Connect</button>
          </div>
        </section>
      )}
      {state === "saving" && <p>Testing the connection to <strong>{ssid}</strong>… (up to 15 s)</p>}
      {state === "done" && (
        <section className="card">
          <p>✓ Connected to <strong>{ssid}</strong> (IP {ip}). The feeder is restarting in normal mode.</p>
          <p>Reconnect this device to your home Wi-Fi and open <a href="http://petfeeder.local">http://petfeeder.local</a>
            {" "}or <a href={`http://${ip}`}>http://{ip}</a>.</p>
        </section>
      )}
      {state === "error" && <p className="banner low">Error: {err} <button onClick={() => setState("form")}>Try again</button></p>}
      <p className="muted small">Prefer the app? Open the Pet Feeder Android app and choose "Set up over Bluetooth".</p>
    </div>
  );
}
