// Settings: device info, power mode, firmware updates (GitHub API check), cloud pairing, notifications.
import { useEffect, useState } from "react";
import { compareSemver, latestRelease, type ReleaseInfo } from "../lib/github";
import { enablePush, pushSupported } from "../lib/push";
import { localFetch, setToken, type Transport } from "../lib/transport";
import type { Config, Info } from "../lib/types";

export function Settings({ transport, info, ota, onInfoChange }: {
  transport: Transport; info: Info | null; ota: { phase: string; pct?: number } | null; onInfoChange?: () => void;
}) {
  const [release, setRelease] = useState<ReleaseInfo | null>(null);
  const [relErr, setRelErr] = useState<string | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [file, setFile] = useState<File | null>(null);
  const [sigFile, setSigFile] = useState<File | null>(null);
  const [cloudUrl, setCloudUrl] = useState(info?.cloud.url ?? "");
  const [code, setCode] = useState("");
  const [pin, setPin] = useState("");
  const [battery, setBattery] = useState<boolean | null>(null);   // config power.battery; null = not loaded yet

  const savePin = async (value: string) => {
    const res = await localFetch("/api/auth/pin", {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ pin: value }),
    });
    const body = await res.json().catch(() => ({}));
    if (!res.ok) return setMsg(`PIN: ${body.error ?? res.status}`);
    // Changing the PIN ends every session, including ours: log back in with the new one.
    setToken("");
    if (value) {
      const login = await fetch("/api/auth", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ pin: value }) });
      if (login.ok) setToken((await login.json()).token);
    }
    setPin("");
    onInfoChange?.();
    setMsg(value ? "PIN set: control and settings now need it" : "PIN removed");
  };

  useEffect(() => {
    if (!info) return;
    setCloudUrl(info.cloud.url);
    transport.getConfig().then((c) => setBattery(!!c.power.battery)).catch(() => {});
    latestRelease(info.ota_repo).then(setRelease).catch((e) => setRelErr(String(e)));
  }, [info]);

  if (!info) return <p className="center">Loading…</p>;
  const updateAvailable = release && compareSemver(info.fw, release.version) < 0;

  const run = async (cmd: string, args?: Record<string, unknown>) => {
    try {
      const ack = await transport.command({ cmd, args });
      setMsg(ack.ok ? `${cmd}: ok` : `${cmd}: ${ack.error}`);
    } catch (e) {
      setMsg(String(e));
    }
  };

  const saveBattery = async (on: boolean) => {
    setBattery(on);
    try {
      await transport.putConfig({ power: { battery: on } } as unknown as Partial<Config>);
      setMsg(on ? "Battery readings on" : "Battery readings off: the app will say there is no battery");
    } catch (e) {
      setBattery(!on);
      setMsg(`Battery setting: ${e}`);
    }
  };

  const upload = async () => {
    if (!file || !sigFile) return;
    const form = new FormData();
    // The signature goes first so the feeder has it when the image finishes (plan.md §15 R5).
    form.append("sig", (await sigFile.text()).trim());
    form.append("firmware", file);
    setMsg("Uploading…");
    const res = await localFetch("/api/ota/upload", { method: "POST", body: form });
    const body = await res.json().catch(() => ({}));
    setMsg(res.ok ? "Uploaded and verified, feeder is rebooting" : `Upload failed: ${body.error ?? res.status}`);
  };

  return (
    <>
      <section className="card">
        <h2>Device</h2>
        <dl>
          <dt>ID</dt><dd>{info.device_id}</dd>
          <dt>Firmware</dt><dd>{info.fw}</dd>
          <dt>Web UI</dt><dd>{info.www}</dd>
          <dt>Mode</dt><dd>{info.mode}</dd>
        </dl>
        <div className="row">
          <button onClick={() => run("tare")}>Tare scale</button>
          <button onClick={() => run("buzz")}>Test buzzer</button>
          <button onClick={() => confirm("Switch to ECO? Wi-Fi and Bluetooth turn off until you long-press the button (3 s).") && run("set_mode", { mode: "eco" })}>
            Enter ECO mode
          </button>
        </div>
      </section>

      <section className="card">
        <h2>Test the servo</h2>
        <div className="row">
          <button disabled={transport.kind !== "local"} onClick={() => run("servo_test", { action: "open" })}>Open gate (3 s)</button>
          <button disabled={transport.kind !== "local"} onClick={() => run("servo_test", { action: "close" })}>Close gate</button>
          <button disabled={transport.kind !== "local"} onClick={() => run("servo_test", { action: "sweep" })}>Sweep twice</button>
        </div>
        <p className="muted small">
          Moves the gate with no food, to check the servo and its linkage. It never stays open: "Open" closes by itself after 3 seconds.
          {transport.kind !== "local" ? " Only available on the home network or Bluetooth, with you at the feeder." : " Stay near the feeder; it refuses while a feed is running."}
        </p>
      </section>

      <section className="card">
        <h2>Power</h2>
        <label className="row">
          <input type="checkbox" checked={!!battery} disabled={battery === null} onChange={(e) => saveBattery(e.target.checked)} />
          <span>The feeder runs on a battery</span>
        </label>
        <p className="muted small">Off when it is powered from USB or an adapter: the feeder then skips the battery reading and the apps say "No battery" instead of showing a number.</p>
      </section>

      <section className="card">
        <h2>Firmware update</h2>
        {relErr && <p className="muted small">Update check failed: {relErr}</p>}
        {!release && !relErr && <p className="muted">{info.ota_repo.includes("OWNER") ? "Set the GitHub repository in config.ota.repo" : "Checking GitHub…"}</p>}
        {release && !updateAvailable && <p>You're up to date (latest {release.version}).</p>}
        {updateAvailable && (
          <>
            <p><strong>Update available: {release!.version}</strong></p>
            <pre className="notes">{release!.notes}</pre>
            {transport.kind === "local" || info.mode === "normal" ? (
              <button className="primary" onClick={() => run("ota_start", { target: "both" })}>Update now</button>
            ) : null}
          </>
        )}
        {ota && <p className="muted">OTA: {ota.phase} {ota.pct !== undefined ? `${ota.pct}%` : ""}</p>}
        {transport.kind === "local" && (
          <details>
            <summary>Manual upload (no internet on the feeder)</summary>
            <p className="muted small">Pick <b>firmware.bin</b> and its <b>firmware.bin.sig</b> from the same GitHub release. The feeder only installs signed firmware.</p>
            <label>Firmware <input type="file" accept=".bin" onChange={(e) => setFile(e.target.files?.[0] ?? null)} /></label>
            <label>Signature <input type="file" accept=".sig" onChange={(e) => setSigFile(e.target.files?.[0] ?? null)} /></label>
            <button disabled={!file || !sigFile} onClick={upload}>Upload firmware</button>
          </details>
        )}
      </section>

      {transport.kind === "local" && (
        <section className="card">
          <h2>Remote access (optional)</h2>
          <p className="muted small">
            Only needed to check the feeder when you're away. Create an account on the cloud site (or your
            self-hosted server), click "Add device" to get a 6-digit code, and enter it here.
          </p>
          <label>Server URL <input value={cloudUrl} onChange={(e) => setCloudUrl(e.target.value)} placeholder="https://cloud.example.com" /></label>
          <label>Pairing code <input value={code} onChange={(e) => setCode(e.target.value)} inputMode="numeric" maxLength={6} /></label>
          <button disabled={code.length !== 6} onClick={() => run("cloud_claim", { url: cloudUrl, code })}>Pair</button>
        </section>
      )}

      {transport.kind === "local" && (
        <section className="card">
          <h2>Local PIN {info.pin_set ? "(on)" : "(off)"}</h2>
          <p className="muted small">
            Optional. Anyone on your Wi-Fi can see the status; with a PIN, feeding and settings need it.
            Bluetooth uses its own pairing code. Forgot it? Hold the feeder's button 10 s.
          </p>
          <div className="row">
            <input type="password" inputMode="numeric" pattern="[0-9]*" maxLength={8} placeholder="4–8 digits" value={pin} onChange={(e) => setPin(e.target.value)} />
            <button disabled={pin.length < 4} onClick={() => savePin(pin)}>{info.pin_set ? "Change PIN" : "Set PIN"}</button>
            {info.pin_set && <button onClick={() => confirm("Remove the PIN?") && savePin("")}>Remove</button>}
          </div>
        </section>
      )}

      <section className="card">
        <h2>Notifications</h2>
        {transport.kind === "cloud" ? (
          <>
            <button disabled={!pushSupported()} onClick={() => enablePush().then(setMsg).catch((e) => setMsg(String(e)))}>
              Enable push notifications on this browser
            </button>
            <p className="muted small">Low food, failed feeds and offline alerts arrive even when this page is closed.</p>
          </>
        ) : (
          <>
            <button onClick={() => Notification.requestPermission().then((p) => setMsg(`Notifications: ${p}`))}>
              Enable browser notifications
            </button>
            <p className="muted small">Shown while this page is open. For alerts when you're away, use the Android app or the cloud.</p>
          </>
        )}
      </section>
      {msg && <p className="muted">{msg}</p>}
    </>
  );
}
