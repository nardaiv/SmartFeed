// Settings: device info, power mode, firmware updates (GitHub API check), cloud pairing, notifications.
import { useEffect, useState } from "react";
import { compareSemver, latestRelease, type ReleaseInfo } from "../lib/github";
import type { Transport } from "../lib/transport";
import type { Info } from "../lib/types";

export function Settings({ transport, info, ota }: { transport: Transport; info: Info | null; ota: { phase: string; pct?: number } | null }) {
  const [release, setRelease] = useState<ReleaseInfo | null>(null);
  const [relErr, setRelErr] = useState<string | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [file, setFile] = useState<File | null>(null);
  const [cloudUrl, setCloudUrl] = useState(info?.cloud.url ?? "");
  const [code, setCode] = useState("");

  useEffect(() => {
    if (!info) return;
    setCloudUrl(info.cloud.url);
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

  const upload = async () => {
    if (!file) return;
    const form = new FormData();
    form.append("firmware", file);
    setMsg("Uploading…");
    const res = await fetch("/api/ota/upload", { method: "POST", body: form });
    setMsg(res.ok ? "Uploaded, feeder is rebooting" : `Upload failed (${res.status})`);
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
            <input type="file" accept=".bin" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
            <button disabled={!file} onClick={upload}>Upload firmware</button>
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

      <section className="card">
        <h2>Notifications</h2>
        <button onClick={() => Notification.requestPermission().then((p) => setMsg(`Notifications: ${p}`))}>
          Enable browser notifications
        </button>
        <p className="muted small">Shown while this page is open. For alerts when you're away, use the Android app or the cloud.</p>
      </section>
      {msg && <p className="muted">{msg}</p>}
    </>
  );
}
