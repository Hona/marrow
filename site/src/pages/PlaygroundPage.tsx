import { useMemo, useState } from "react";
import { CodeBlock, ShareBar, StatusTag } from "../components/Primitives";
import { CAP_DEFS, CLOT_SECTIONS, HOOK_DEFS } from "../data/siteData";

const INITIAL_MANIFEST = `Mod {
    id: "compass"
    name: "Compass & Waypoints"
    version: "0.0.1"
    sdk: "^0.3.1"
    side: .Client
    mc: ["26.4.1"]
    caps: [.Hud, .Input, .Render]
    deps: []
}`;

function parseManifestClient(src: string) {
  const idMatch = /\bid\s*:\s*"([^"]+)"/.exec(src);
  const sideMatch = /\bside\s*:\s*\.(Client|Server|Both)/.exec(src);
  const capsMatch = /\bcaps\s*:\s*\[([^\]]*)\]/.exec(src);
  const id = (idMatch?.[1] ?? "mod").replace(/[^a-zA-Z0-9_]/g, "_");
  const side = sideMatch?.[1] ?? "Client";
  const rawCaps = capsMatch
    ? capsMatch[1]
        .split(",")
        .map((s) => s.trim().replace(/^\./, ""))
        .filter(Boolean)
    : [];

  let mask = 0;
  const knownCaps: typeof CAP_DEFS = [];
  const unknownCaps: string[] = [];
  for (const c of rawCaps) {
    const def = CAP_DEFS.find((d) => d.id === c);
    if (def) {
      knownCaps.push(def);
      mask |= 1 << def.bit;
    } else {
      unknownCaps.push(c);
    }
  }
  const hasHost = knownCaps.some((c) => c.group === "host");
  return { id, side, knownCaps, unknownCaps, mask: mask >>> 0, hasHost };
}

/** Replaced on the client by vite.config.ts to preload the lazy chunk. */
export function preloadPlaygroundPage(): void {}

export function PlaygroundPage() {
  const [sectId, setSectId] = useState<number>(4);
  const [manifest, setManifest] = useState(INITIAL_MANIFEST);
  const [hooks, setHooks] = useState<string[]>(["HOOK_INIT", "HOOK_FRAME_BEGIN", "HOOK_HUD_2D"]);

  const totalBytes = 64 + 256 + CLOT_SECTIONS.reduce((acc, s) => acc + s.bytes, 0);
  const activeSect = CLOT_SECTIONS.find((s) => s.id === sectId) ?? CLOT_SECTIONS[0];

  const toggleHook = (id: string) => {
    setHooks((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };

  const parsed = useMemo(() => parseManifestClient(manifest), [manifest]);
  const hooksMask = useMemo(() => {
    let m = 0;
    for (const h of HOOK_DEFS) {
      if (hooks.includes(h.id)) m |= 1 << h.bit;
    }
    return m >>> 0;
  }, [hooks]);

  const generated = useMemo(() => {
    const layerNames: Record<string, string> = {
      "marrow.Core": "marrow.BmodCoreLayer",
      "marrow.Input": "marrow.BmodInputLayer",
      "marrow.Assets": "marrow.BmodAssetsLayer",
      "marrow.Net": "marrow.BmodNetLayer",
      "marrow.Admin": "marrow.BmodAdminLayer",
      "marrow.Ui": "marrow.BmodUiLayer",
      "marrow.Gpu": "marrow.BmodGpuLayer",
      "marrow.WorldRead": "marrow.BmodWorldReadLayer",
      "marrow.WorldWrite": "marrow.BmodWorldWriteLayer",
      "marrow.Save": "marrow.BmodSaveLayer",
      "marrow.Data": "marrow.BmodDataLayer",
      "marrow.InputWrite": "marrow.BmodInputWriteLayer",
      "marrow.MenuWrite": "marrow.BmodMenuWriteLayer",
      "marrow.Audio": "marrow.BmodAudioLayer",
      "marrow.Mic": "marrow.BmodMicLayer",
      "marrow.Files": "marrow.BmodFilesLayer",
      "marrow.Cache": "marrow.BmodCacheLayer",
    };
    const granted = new Set<string>(["marrow.Core"]);
    for (const c of parsed.knownCaps) {
      if (c.group !== "engine") continue;
      for (const s of c.service.split(",")) {
        const trimmed = s.trim();
        if (trimmed) granted.add(trimmed);
      }
    }
    const services = Object.keys(layerNames).filter((s) => granted.has(s));
    const provideList = services.map((s) => `${s} = ${layerNames[s]}(ctx)`).join(", ");
    const selectedHooks = HOOK_DEFS.filter((h) => hooks.includes(h.id));
    const hookExpr = selectedHooks.length ? selectedHooks.map((h) => `wire.${h.id}`).join(" | ") : "0u64";
    const arms = selectedHooks.length
      ? selectedHooks
          .map(
            (h) => `        wire.${h.id} => provide { ${provideList} } {
            ${parsed.id}.${h.fn}()
        }`
          )
          .join("\n")
      : "        _ => {}";

    return `// Auto-emitted by marrow fuse (marrow/manifest)
// side: .${parsed.side} · caps_mask: 0x${parsed.mask.toString(16).toUpperCase().padStart(8, "0")}u64
${parsed.hasHost ? "// WARNING: requires --allow-host-caps flag at fuse time!" : "// Pure sandbox: 0 host syscalls linked."}

pub const UNION_HOOKS_MASK: u64 = ${hookExpr}
pub const MOD_0_CAPS: u64 = 0x${parsed.mask.toString(16).toUpperCase().padStart(8, "0")}u64
pub const STATE_ARENA_BYTES: u64 = 64u64

pub fn dispatch_hook(hook_bit: u64, hot_slots: [u64; 256]) {
    if hot_slots[0] != 0u64 {
        runtime.call_hot_slot(0u64, hook_bit)
        return
    }
    match hook_bit {
${arms}
        _ => {}
    }
}`;
  }, [parsed, hooks]);

  return (
    <div className="cat-shell">
    <div className="wrap" style={{ paddingBottom: 64 }}>
      <div className="pg-head">
        <h1 className="docs-h1">Manifest &amp; .clot playground</h1>
        <p className="sec-sub">
          Inspect the {CLOT_SECTIONS.length} core aligned sections of a 16-slot packed <span className="mono">.clot</span> image, or edit a{" "}
          <span className="mono">marrow.blood</span> manifest to see its bitmasks update live.
        </p>
      </div>

      <div className="pg-stack">
        <section className="bench">
          <div className="bench-bar">
            <span className="pg-bar-title">
              pack.clot layout <span className="mono pg-bar-meta">(example · {(totalBytes / 1024).toFixed(1)} KiB)</span>
            </span>
            <div className="pg-bar-tags">
              <StatusTag>CLOTIMG1</StatusTag>
              <StatusTag>BLAKE3-256</StatusTag>
              <StatusTag>64 B aligned</StatusTag>
            </div>
          </div>

          <div className="pg-sect-body">
            <div className="clot-map" aria-hidden="true">
              <div className="clot-seg is-header" style={{ width: "2.2%", cursor: "default" }} title="Header 64 B + Directory 256 B" />
              {CLOT_SECTIONS.map((s) => (
                <div
                  key={s.id}
                  className="clot-seg"
                  data-active={sectId === s.id}
                  style={{ flexGrow: Math.max(12, Math.sqrt(s.bytes)) }}
                  title={`${s.name} (${(s.bytes / 1024).toFixed(1)} KiB)`}
                  onClick={() => setSectId(s.id)}
                />
              ))}
            </div>

            <div className="whispers" role="tablist" aria-label=".clot sections">
              {CLOT_SECTIONS.map((s) => (
                <button
                  key={s.id}
                  id={`clot-tab-${s.id}`}
                  type="button"
                  role="tab"
                  className="whisper mono"
                  aria-selected={sectId === s.id}
                  aria-controls={`clot-panel-${s.id}`}
                  data-active={sectId === s.id}
                  onClick={() => setSectId(s.id)}
                >
                  {s.name}
                </button>
              ))}
            </div>

            <div className="tray pg-sect-stack">
              {CLOT_SECTIONS.map((s) => {
                const isCur = s.id === activeSect.id;
                return (
                  <div
                    key={s.id}
                    id={`clot-panel-${s.id}`}
                    role="tabpanel"
                    aria-labelledby={`clot-tab-${s.id}`}
                    className={`pg-sect-detail ${isCur ? "" : "is-hidden"}`}
                    aria-hidden={!isCur || undefined}
                  >
                    <div className="pg-sect-row">
                      <div className="pg-bar-tags">
                        <strong className="mono">SECT_{s.name}</strong>
                        <StatusTag>{s.offsetHex}</StatusTag>
                        <StatusTag>{s.elems}</StatusTag>
                      </div>
                      <span className="mono tnum pg-bar-meta">
                        {s.bytes.toLocaleString("en-US")} B ({((s.bytes / totalBytes) * 100).toFixed(1)}%)
                      </span>
                    </div>
                    <ShareBar pct={(s.bytes / totalBytes) * 100} />
                    <p className="pg-sect-desc">{s.desc}</p>
                    <div className="mono pg-sect-rec">{s.record}</div>
                  </div>
                );
              })}
            </div>
          </div>
        </section>

        <section className="bench">
          <div className="bench-bar">
            <span className="pg-bar-title">Manifest &amp; dispatch preview</span>
            <div className="pg-bar-tags">
              <StatusTag>caps 0x{parsed.mask.toString(16).toUpperCase().padStart(8, "0")}</StatusTag>
              <StatusTag>hooks 0x{hooksMask.toString(16).toUpperCase().padStart(5, "0")}</StatusTag>
              <StatusTag tone={parsed.unknownCaps.length ? "danger" : parsed.hasHost ? "warn" : "ok"}>
                {parsed.unknownCaps.length
                  ? `unknown: ${parsed.unknownCaps.join(", ")}`
                  : parsed.hasHost
                  ? "host grant required"
                  : "pure sandbox"}
              </StatusTag>
            </div>
          </div>

          <div className="pg-editor-grid">
            <div className="pg-editor-left">
              <div className="code-bar">
                <span className="code-lang">marrow.blood</span>
                <button type="button" className="whisper" aria-label="Reset manifest to default" onClick={() => setManifest(INITIAL_MANIFEST)}>
                  Reset
                </button>
              </div>
              <textarea
                className="pg-textarea"
                value={manifest}
                spellCheck={false}
                onChange={(e) => setManifest(e.target.value)}
                aria-label="Editable marrow.blood manifest"
              />
              <div className="pg-hooks">
                <div className="pg-hooks-lbl">Subscribed hooks</div>
                <div className="whispers" role="group" aria-label="Subscribed hooks">
                  {HOOK_DEFS.map((h) => {
                    const isActive = hooks.includes(h.id);
                    return (
                      <button
                        key={h.id}
                        type="button"
                        className="whisper"
                        aria-pressed={isActive}
                        data-active={isActive}
                        onClick={() => toggleHook(h.id)}
                      >
                        {h.label}
                      </button>
                    );
                  })}
                </div>
              </div>
            </div>

            <div className="pg-editor-right">
              <CodeBlock code={generated} lang="blood" label="generated_dispatch.blood" />
            </div>
          </div>
        </section>
      </div>
    </div>
    </div>
  );
}
