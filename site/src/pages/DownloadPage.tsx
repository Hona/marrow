import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { LogoMark } from "../components/LogoMark";
import { PxArrowRight } from "../components/PixelIcons";
import { CopyButton } from "../components/Primitives";
import {
  LATEST_STABLE,
  RELEASE_LIST,
  RELEASES_PAGE_URL,
  RUNTIME_JDK,
  RUNTIME_MC,
  formatReleaseDate,
} from "../data/releaseData";
import type { OsId } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { Link } from "../lib/router";

type QuickTab = "cli" | "agent";
type AgentSub = "prompt" | "mcp";
type LauncherTarget = "windows-x86_64" | "macos-arm64" | "linux-x86_64";

interface LauncherPlatform {
  os: OsId;
  target: LauncherTarget;
  label: string;
  cta: string;
}

interface LauncherRelease {
  version: string;
  sizes: Partial<Record<LauncherTarget, number>>;
}

const LAUNCHER_FEED_URL = "https://update.marrowmc.com/release/marrow/desktop/stable.json";
const LAUNCHER_DOWNLOAD_BASE = "https://update.marrowmc.com/download";
const LAUNCHER_RELEASES_URL = "https://github.com/MarrowMC/launcher/releases";
const LAUNCHER_FALLBACK_META = "Windows, macOS (Apple Silicon), and Linux";
const LAUNCHER_VERSION_RE = /^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$/;
const MAX_LAUNCHER_BYTES = 10 * 1024 * 1024 * 1024;

const LAUNCHER_PLATFORMS: readonly LauncherPlatform[] = [
  { os: "win", target: "windows-x86_64", label: "Windows", cta: "Download for Windows" },
  { os: "mac", target: "macos-arm64", label: "macOS", cta: "Download for macOS" },
  { os: "linux", target: "linux-x86_64", label: "Linux", cta: "Download for Linux" },
];

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function parseLauncherRelease(payload: unknown): LauncherRelease | null {
  if (!isRecord(payload) || !isRecord(payload.release)) return null;
  const { version, downloads } = payload.release;
  if (typeof version !== "string" || version.length > 32 || !LAUNCHER_VERSION_RE.test(version)) {
    return null;
  }
  if (!isRecord(downloads)) return null;
  const sizes: Partial<Record<LauncherTarget, number>> = {};
  for (const platform of LAUNCHER_PLATFORMS) {
    if (!Object.prototype.hasOwnProperty.call(downloads, platform.target)) continue;
    const entry = downloads[platform.target];
    if (!isRecord(entry)) continue;
    const size = entry.size;
    if (typeof size === "number" && Number.isFinite(size) && size > 0 && size <= MAX_LAUNCHER_BYTES) {
      sizes[platform.target] = size;
    }
  }
  return { version, sizes };
}

function formatSizeMb(bytes: number): string {
  return Math.max(0.1, bytes / (1024 * 1024)).toFixed(1);
}

const QUICK_TABS: readonly { id: QuickTab; label: string }[] = [
  { id: "cli", label: "CLI" },
  { id: "agent", label: "Agent" },
];

const OS_OPTIONS: readonly { id: OsId; label: string }[] = [
  { id: "win", label: "Windows" },
  { id: "mac", label: "macOS" },
  { id: "linux", label: "Linux" },
];

const AGENT_OPTIONS: readonly { id: AgentSub; label: string }[] = [
  { id: "prompt", label: "Prompt" },
  { id: "mcp", label: "MCP" },
];

function quickCmd(tab: QuickTab, os: OsId, agentSub: AgentSub, mc: string): string {
  if (tab === "cli") {
    const install =
      os === "win"
        ? "irm https://marrowmc.com/install.ps1 | iex"
        : "curl -fsSL https://marrowmc.com/install.sh | sh";
    return `${install}\nmarrow install --prism <instance-dir> --mc ${mc}`;
  }
  if (agentSub === "mcp") {
    return [
      "{",
      '  "mcpServers": {',
      '    "marrow": {',
      '      "command": "marrow",',
      '      "args": ["mcp", "--game-dir", "/path/to/minecraft"]',
      "    }",
      "  }",
      "}",
    ].join("\n");
  }
  return `Read https://marrowmc.com/llms.txt, install Marrow, and run marrow doctor and marrow skill.`;
}

function moveIdx(key: string, idx: number, len: number): number | null {
  if (key === "ArrowRight") return (idx + 1) % len;
  if (key === "ArrowLeft") return (idx - 1 + len) % len;
  if (key === "Home") return 0;
  if (key === "End") return len - 1;
  return null;
}

export function DownloadPage() {
  const uid = useId();
  const [tab, setTab] = useState<QuickTab>("cli");
  const [os, setOs] = useState<OsId>("win");
  const [agentSub, setAgentSub] = useState<AgentSub>("prompt");
  const [launcherRelease, setLauncherRelease] = useState<LauncherRelease | null>(null);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const subRefs = useRef<(HTMLButtonElement | null)[]>([]);

  useEffect(() => {
    const ua = navigator.userAgent.toLowerCase();
    if (ua.includes("mac")) setOs("mac");
    else if (ua.includes("linux")) setOs("linux");
    else setOs("win");
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    fetch(LAUNCHER_FEED_URL, { signal: controller.signal, credentials: "omit" })
      .then((res) => (res.ok ? (res.json() as Promise<unknown>) : null))
      .then((data) => {
        if (controller.signal.aborted || data === null) return;
        const parsed = parseLauncherRelease(data);
        if (parsed) setLauncherRelease(parsed);
      })
      .catch(() => {
        // Keep fallback text silently when offline or unavailable.
      });
    return () => controller.abort();
  }, []);

  const activeLauncher = LAUNCHER_PLATFORMS.find((p) => p.os === os) ?? LAUNCHER_PLATFORMS[0];
  const otherLaunchers = LAUNCHER_PLATFORMS.filter((p) => p.os !== activeLauncher.os);
  const activeSize = launcherRelease?.sizes[activeLauncher.target];
  const launcherMeta =
    launcherRelease && activeSize !== undefined
      ? `v${launcherRelease.version} · ${formatSizeMb(activeSize)} MB`
      : LAUNCHER_FALLBACK_META;

  const mc = LATEST_STABLE?.mc ?? RUNTIME_MC;
  const cmd = useMemo(() => quickCmd(tab, os, agentSub, mc), [tab, os, agentSub, mc]);
  const cmdHtml = useMemo(() => {
    if (tab === "agent" && agentSub === "prompt") return null;
    if (tab === "agent" && agentSub === "mcp") return highlightCode(cmd, "json");
    return highlightCode(cmd, "shell");
  }, [tab, agentSub, cmd]);

  const onTabKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveIdx(e.key, idx, QUICK_TABS.length);
    if (next === null) return;
    e.preventDefault();
    setTab(QUICK_TABS[next].id);
    tabRefs.current[next]?.focus();
  };

  const subItems = tab === "agent" ? AGENT_OPTIONS : OS_OPTIONS;
  const onSubKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveIdx(e.key, idx, subItems.length);
    if (next === null) return;
    e.preventDefault();
    if (tab === "agent") setAgentSub(AGENT_OPTIONS[next].id);
    else setOs(OS_OPTIONS[next].id);
    subRefs.current[next]?.focus();
  };

  return (
    <div className="cat-shell">
      <div className="cat-page dl-page">
        <header className="dl-head">
          <h1 className="cat-title">Download</h1>
          <p className="cat-sub">For Minecraft {mc} only</p>
        </header>

        {/* Marrow Launcher */}
        <section aria-labelledby={`${uid}-launcher-h`}>
          <div className="mc-panel dl-launcher">
            <div className="mc-well dl-launcher-slot" aria-hidden="true">
              <LogoMark size={26} />
            </div>
            <div className="dl-launcher-copy">
              <h2 id={`${uid}-launcher-h`} className="dl-launcher-title">
                Marrow Launcher
              </h2>
              <p className="dl-launcher-desc">Desktop app for mods, packs, and shaders. Updates itself.</p>
            </div>
            <a
              className="mc-btn mc-btn-primary mc-btn-sm dl-launcher-btn"
              href={`${LAUNCHER_DOWNLOAD_BASE}/${activeLauncher.target}`}
            >
              {activeLauncher.cta}
            </a>
          </div>
          <div className="dl-qs-foot dl-launcher-foot">
            <span className="dl-qs-note dl-launcher-meta">{launcherMeta}</span>
            <span className="dl-launcher-links">
              {otherLaunchers.map((p) => (
                <a
                  key={p.target}
                  className="dl-text-link"
                  href={`${LAUNCHER_DOWNLOAD_BASE}/${p.target}`}
                >
                  {p.label}
                </a>
              ))}
              <a
                className="dl-text-link"
                href={LAUNCHER_RELEASES_URL}
                target="_blank"
                rel="noopener noreferrer"
              >
                Releases
              </a>
            </span>
          </div>
          {os === "mac" ? (
            <p className="dl-launcher-note">
              macOS 15+, Apple Silicon (.app.zip). Unsigned preview: open via Privacy &amp; Security, or run:{" "}
              <code>xattr -dr com.apple.quarantine /Applications/Marrow.app</code>
            </p>
          ) : null}
        </section>

        {/* CLI & Agent quickstart */}
        <section className="dl-sec" id="quickstart" aria-label="Quickstart">
          <div className="mc-tabs" role="tablist" aria-label="Install method">
            {QUICK_TABS.map((t, idx) => {
              const selected = tab === t.id;
              return (
                <button
                  key={t.id}
                  ref={(el) => {
                    tabRefs.current[idx] = el;
                  }}
                  id={`${uid}-tab-${t.id}`}
                  type="button"
                  role="tab"
                  className="mc-tab"
                  tabIndex={selected ? 0 : -1}
                  aria-selected={selected}
                  aria-controls={`${uid}-qs-panel`}
                  data-active={selected || undefined}
                  onClick={() => setTab(t.id)}
                  onKeyDown={(e) => onTabKey(e, idx)}
                >
                  {t.label}
                </button>
              );
            })}
          </div>

          <div
            id={`${uid}-qs-panel`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-${tab}`}
            className="mc-panel dl-qs-panel"
          >
            <div className="mc-well dl-code">
              <div className="dl-code-bar">
                <div
                  className="dl-inline-tabs"
                  role="tablist"
                  aria-label={tab === "agent" ? "Agent format" : "Operating system"}
                >
                  {subItems.map((opt, idx) => {
                    const selected = tab === "agent" ? agentSub === opt.id : os === opt.id;
                    return (
                      <button
                        key={opt.id}
                        ref={(el) => {
                          subRefs.current[idx] = el;
                        }}
                        type="button"
                        role="tab"
                        className="dl-inline-tab"
                        tabIndex={selected ? 0 : -1}
                        aria-selected={selected}
                        data-active={selected || undefined}
                        onClick={() => {
                          if (tab === "agent") setAgentSub(opt.id as AgentSub);
                          else setOs(opt.id as OsId);
                        }}
                        onKeyDown={(e) => onSubKey(e, idx)}
                      >
                        {opt.label}
                      </button>
                    );
                  })}
                </div>
                <CopyButton text={cmd} ariaLabel="Copy" />
              </div>
              <pre className={cmdHtml === null ? "dl-code-pre is-wrap" : "dl-code-pre"}>
                {cmdHtml === null ? <code>{cmd}</code> : <code dangerouslySetInnerHTML={{ __html: cmdHtml }} />}
              </pre>
            </div>
          </div>

          <div className="dl-qs-foot">
            {tab === "cli" ? (
              <>
                <span className="dl-qs-note">Needs Java {RUNTIME_JDK} and PrismLauncher.</span>
                <Link href="/docs/quickstart/" className="dl-more-link">
                  <span>Quickstart</span>
                  <PxArrowRight size={10} />
                </Link>
              </>
            ) : (
              <>
                <a href="/llms.txt" className="dl-text-link">
                  llms.txt
                </a>
                <Link href="/docs/agents/" className="dl-more-link">
                  <span>Agent guide</span>
                  <PxArrowRight size={10} />
                </Link>
              </>
            )}
          </div>
        </section>

        {/* Versions */}
        <section className="dl-sec dl-sec-versions" id="versions" aria-labelledby={`${uid}-ver-h`}>
          <div className="dl-sec-title-row">
            <h2 id={`${uid}-ver-h`} className="dl-sec-title">
              Versions
            </h2>
            <Link href="/changelog/" className="dl-more-link">
              <span>Changelog</span>
              <PxArrowRight size={10} />
            </Link>
          </div>

          {RELEASE_LIST.length === 0 ? (
            <p className="dl-footnote">
              No releases yet.{" "}
              <a href={RELEASES_PAGE_URL} target="_blank" rel="noopener noreferrer">
                View on GitHub
              </a>
              .
            </p>
          ) : (
            <ul className="dl-ver-list">
              {RELEASE_LIST.map((rel) => {
                const isLatest = LATEST_STABLE?.tag === rel.tag;
                const isStable = rel.channel === "stable";
                return (
                  <li key={rel.tag} className="dl-ver-row">
                    <span className="dl-ver-name">
                      <span className="dl-ver-tag">{rel.tag}</span>
                      {isLatest ? (
                        <span className="dl-badge" data-tone="ok">
                          Latest
                        </span>
                      ) : !isStable ? (
                        <span className="dl-badge" data-tone="warn">
                          {rel.channel}
                        </span>
                      ) : null}
                    </span>
                    <span className="dl-ver-mc">Minecraft {rel.mc}</span>
                    <time className="dl-ver-date" dateTime={rel.released}>
                      {formatReleaseDate(rel.released)}
                    </time>
                    <span className="dl-ver-links">
                      <Link href={rel.changelogHref}>Notes</Link>
                      <a href={rel.url} target="_blank" rel="noopener noreferrer">
                        Files
                      </a>
                    </span>
                  </li>
                );
              })}
            </ul>
          )}

          <p className="dl-footnote">
            Earlier 1.7.10, 1.21.1, and 26.1.2 multi-version support is no longer maintained and is archived on{" "}
            <a href="https://github.com/MarrowMC/marrow/tree/archive/legacy-multi-version" target="_blank" rel="noopener noreferrer">
              GitHub
            </a>
            . Marrow does not load Forge, Fabric, or NeoForge JARs.
          </p>
        </section>
      </div>
    </div>
  );
}
