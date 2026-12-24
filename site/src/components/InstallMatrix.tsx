import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import type { OsId } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { Link } from "../lib/router";
import { PxArrowRight } from "./PixelIcons";
import { CopyButton } from "./Primitives";

type InstallMode = "play" | "build";

const MODES: readonly { id: InstallMode; label: string }[] = [
  { id: "play", label: "Play" },
  { id: "build", label: "Build a mod" },
];

const OSES: readonly { id: OsId; label: string; shell: string }[] = [
  { id: "win", label: "Windows", shell: "PowerShell" },
  { id: "mac", label: "macOS", shell: "Terminal" },
  { id: "linux", label: "Linux", shell: "Terminal" },
];

function buildCmd(mode: InstallMode, os: OsId): string {
  const bootstrap =
    os === "win"
      ? "irm https://marrowmc.com/install.ps1 | iex"
      : "curl -fsSL https://marrowmc.com/install.sh | sh";
  if (mode === "play") {
    return `${bootstrap}\nmarrow install --prism <instance-dir> --mc 26.4.1`;
  }
  return `${bootstrap}\nmarrow new my-mod\nmarrow test my-mod\nmarrow fuse --compile my-mod -o pack.clot --mc 26.4.1`;
}

function moveTabIndex(key: string, idx: number, len: number): number | null {
  if (key === "ArrowRight") return (idx + 1) % len;
  if (key === "ArrowLeft") return (idx - 1 + len) % len;
  if (key === "Home") return 0;
  if (key === "End") return len - 1;
  return null;
}

export function InstallMatrix() {
  const uid = useId();
  const [mode, setMode] = useState<InstallMode>("play");
  const [os, setOs] = useState<OsId>("win");
  const modeRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const osRefs = useRef<(HTMLButtonElement | null)[]>([]);

  useEffect(() => {
    const ua = navigator.userAgent.toLowerCase();
    if (ua.includes("mac")) setOs("mac");
    else if (ua.includes("linux")) setOs("linux");
    else setOs("win");
  }, []);

  const onModeKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, MODES.length);
    if (next === null) return;
    e.preventDefault();
    setMode(MODES[next].id);
    modeRefs.current[next]?.focus();
  };

  const onOsKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, OSES.length);
    if (next === null) return;
    e.preventDefault();
    setOs(OSES[next].id);
    osRefs.current[next]?.focus();
  };

  const entries = useMemo(() => {
    const list: { key: string; mode: InstallMode; os: OsId; label: string; cmd: string; html: string }[] = [];
    for (const m of MODES) {
      for (const o of OSES) {
        const cmd = buildCmd(m.id, o.id);
        list.push({
          key: `${m.id}:${o.id}`,
          mode: m.id,
          os: o.id,
          label: o.shell,
          cmd,
          html: highlightCode(cmd, "shell"),
        });
      }
    }
    return list;
  }, []);

  const active = entries.find((e) => e.mode === mode && e.os === os) ?? entries[0];

  return (
    <div className="install-block">
      <div className="install-controls">
        <div className="tabs" role="tablist" aria-label="Install goal">
          {MODES.map((m, idx) => {
            const selected = mode === m.id;
            return (
              <button
                key={m.id}
                ref={(el) => {
                  modeRefs.current[idx] = el;
                }}
                id={`${uid}-mode-${m.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={selected ? 0 : -1}
                aria-selected={selected}
                aria-controls={`${uid}-cmd`}
                data-active={selected}
                onClick={() => setMode(m.id)}
                onKeyDown={(e) => onModeKeyDown(e, idx)}
              >
                {m.label}
              </button>
            );
          })}
        </div>

        <div className="tabs" role="tablist" aria-label="Operating system">
          {OSES.map((o, idx) => {
            const selected = os === o.id;
            return (
              <button
                key={o.id}
                ref={(el) => {
                  osRefs.current[idx] = el;
                }}
                id={`${uid}-os-${o.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={selected ? 0 : -1}
                aria-selected={selected}
                aria-controls={`${uid}-cmd`}
                data-active={selected}
                onClick={() => setOs(o.id)}
                onKeyDown={(e) => onOsKeyDown(e, idx)}
              >
                {o.label}
              </button>
            );
          })}
        </div>
      </div>

      <div className="code-wrap">
        <div className="code-bar">
          <span className="code-lang">{active.label}</span>
          <CopyButton text={active.cmd} />
        </div>
        <div id={`${uid}-cmd`} className="code-stack" role="tabpanel" aria-labelledby={`${uid}-mode-${mode} ${uid}-os-${os}`}>
          {entries.map((entry) => {
            const isActive = entry.mode === mode && entry.os === os;
            return (
              <pre
                key={entry.key}
                className={`code-pre ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
                tabIndex={isActive ? undefined : -1}
              >
                <code dangerouslySetInnerHTML={{ __html: entry.html }} />
              </pre>
            );
          })}
        </div>
      </div>

      <div className="install-foot">
        <span className="install-note">
          Builds from source for now, so you will need git, Blood, and JDK 25. Prebuilt releases are on the way.
        </span>

        <Link href="/docs/quickstart/" className="text-link">
          <span>Read the quickstart</span>
          <PxArrowRight size={10} />
        </Link>
      </div>
    </div>
  );
}
