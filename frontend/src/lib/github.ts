// Update check through the GitHub API (plan.md §6.7). The UI only offers "Update" when the
// latest release is newer than the firmware reported by /api/info.
// api.github.com allows browser CORS; results are cached for 1 h (60 requests/h/IP limit).

export interface ReleaseInfo {
  tag: string;
  version: string;
  notes: string;
  publishedAt: string;
  manifestUrl?: string;
  firmwareUrl?: string;
}

export function compareSemver(a: string, b: string): number {
  const pa = a.replace(/^v/, "").split(".").map((x) => parseInt(x, 10) || 0);
  const pb = b.replace(/^v/, "").split(".").map((x) => parseInt(x, 10) || 0);
  for (let i = 0; i < 3; i++) {
    const d = (pa[i] ?? 0) - (pb[i] ?? 0);
    if (d) return d;
  }
  return 0;
}

const CACHE_KEY = "pf.latestRelease";
const CACHE_MS = 60 * 60 * 1000;

export async function latestRelease(repo: string, force = false): Promise<ReleaseInfo | null> {
  if (!repo || repo.includes("OWNER")) return null;  // not configured yet
  if (!force) {
    const cached = localStorage.getItem(CACHE_KEY);
    if (cached) {
      const { at, repo: r, data } = JSON.parse(cached);
      if (r === repo && Date.now() - at < CACHE_MS) return data;
    }
  }
  const res = await fetch(`https://api.github.com/repos/${repo}/releases/latest`, {
    headers: { Accept: "application/vnd.github+json" },
  });
  if (!res.ok) throw new Error(`GitHub API ${res.status}`);
  const r = await res.json();
  const asset = (name: string) => r.assets?.find((a: { name: string }) => a.name === name)?.browser_download_url;
  const data: ReleaseInfo = {
    tag: r.tag_name,
    version: String(r.tag_name).replace(/^v/, ""),
    notes: r.body ?? "",
    publishedAt: r.published_at,
    manifestUrl: asset("manifest.json"),
    firmwareUrl: asset("firmware.bin"),
  };
  localStorage.setItem(CACHE_KEY, JSON.stringify({ at: Date.now(), repo, data }));
  return data;
}
