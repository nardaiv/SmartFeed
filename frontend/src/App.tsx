// One UI, two targets. The device build talks to the ESP32 directly (no account).
// The cloud build first needs a login and a device choice, then uses the same pages via CloudTransport.
import { useEffect, useMemo, useState } from "react";
import { AUTH_REQUIRED_EVENT, CloudTransport, LocalTransport, type Transport } from "./lib/transport";
import { PinPrompt } from "./components/PinPrompt";
import { Logo } from "./components/Logo";
import { useFeeder } from "./lib/useFeeder";
import type { Info } from "./lib/types";
import { Dashboard } from "./pages/Dashboard";
import { Schedule } from "./pages/Schedule";
import { History } from "./pages/History";
import { Settings } from "./pages/Settings";
import { Setup } from "./pages/Setup";
import { CloudLogin, DevicePicker } from "./pages/Cloud";

type Tab = "home" | "schedule" | "history" | "settings";
const TABS: [Tab, string][] = [["home", "Home"], ["schedule", "Schedule"], ["history", "History"], ["settings", "Settings"]];

export function App({ demo }: { demo?: Transport }) {
  if (demo) return <DeviceApp transport={demo} />;
  if (__TARGET__ === "cloud") return <CloudApp />;
  return <LocalApp />;
}

function LocalApp() {
  return <DeviceApp transport={useMemo(() => new LocalTransport(), [])} />;
}

function CloudApp() {
  const [loggedIn, setLoggedIn] = useState<boolean | null>(null);
  const [deviceId, setDeviceId] = useState<string | null>(null);
  useEffect(() => {
    fetch("/api/v1/me", { credentials: "include" }).then((r) => setLoggedIn(r.ok)).catch(() => setLoggedIn(false));
  }, []);
  const transport = useMemo(() => (deviceId ? new CloudTransport(deviceId) : null), [deviceId]);
  if (loggedIn === null) return <p className="center">Loading…</p>;
  if (!loggedIn) return <CloudLogin onLogin={() => setLoggedIn(true)} />;
  if (!transport) return <DevicePicker onPick={setDeviceId} />;
  return <DeviceApp transport={transport} onBack={() => setDeviceId(null)} />;
}

function DeviceApp({ transport, onBack }: { transport: Transport; onBack?: () => void }) {
  const [tab, setTab] = useState<Tab>("home");
  const [info, setInfo] = useState<Info | null>(null);
  const [needPin, setNeedPin] = useState(false);
  const [session, setSession] = useState(0);  // bumps after unlocking so pages reload
  const live = useFeeder(transport);
  useEffect(() => { transport.info().then(setInfo).catch(() => {}); }, [transport, session]);
  useEffect(() => {
    if (transport.kind !== "local") return;
    const onAuth = () => setNeedPin(true);
    window.addEventListener(AUTH_REQUIRED_EVENT, onAuth);
    return () => window.removeEventListener(AUTH_REQUIRED_EVENT, onAuth);
  }, [transport]);

  if (info?.mode === "setup" && transport.kind === "local") return <Setup transport={transport} />;

  // `.side` is invisible on phones and tablets (header on top, nav fixed at the bottom); on wide screens
  // it becomes the left sidebar (styles.css).
  return (
    <div className="app shell">
      <div className="side">
        <header>
          {onBack && <button className="link" onClick={onBack}>‹ Devices</button>}
          <h1><Logo />SmartFeed</h1>
          <span className="pill">{transport.kind === "cloud" ? "CLOUD" : "LAN"}</span>
          <span className={`pill ${live.error ? "bad" : "ok"}`}>{live.error ? "offline" : live.status?.mode ?? "…"}</span>
        </header>
        <nav>
          {TABS.map(([id, label]) => (
            <button key={id} className={tab === id ? "active" : ""} aria-current={tab === id ? "page" : undefined} onClick={() => setTab(id)}>{label}</button>
          ))}
        </nav>
      </div>
      <div className="content">
        {live.status && !live.status.time_synced && (
          <div className="banner">
            Device clock is not synchronised.{" "}
            <button onClick={() => transport.command({ cmd: "set_time", args: { epoch: Math.floor(Date.now() / 1000) } })}>
              Sync from this device
            </button>
          </div>
        )}
        {needPin && <PinPrompt onCancel={() => setNeedPin(false)} onDone={() => { setNeedPin(false); setSession((n) => n + 1); }} />}
        <main key={session} className={`page-${tab}`}>
          {tab === "home" && <Dashboard transport={transport} live={live} />}
          {tab === "schedule" && <Schedule transport={transport} />}
          {tab === "history" && <History transport={transport} events={live.events} />}
          {tab === "settings" && <Settings transport={transport} info={info} ota={live.ota} onInfoChange={() => transport.info().then(setInfo).catch(() => {})} />}
        </main>
      </div>
    </div>
  );
}
