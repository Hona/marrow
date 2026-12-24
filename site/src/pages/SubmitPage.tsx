import { useEffect, useMemo, useRef, useState, type DragEvent } from "react";
import {
  buildGitHubNewFileUrl,
  CATALOG_MC_VERSION,
  CATALOG_MODS,
  CATALOG_SHADERS,
  clampLookParams,
  DEFAULT_LOOK_PARAMS,
  mediaThumb,
  MOD_BY_ID,
  PACK_BANNERS,
  PACK_BY_ID,
  SHADER_BY_ID,
  slugifyId,
  VANILLA_SHADER_BEFORE,
  type LookParams,
  type LookTonemap,
  type ModCategory,
} from "../data/catalogData";
import { PxBook, PxCheck, PxCopy } from "../components/PixelIcons";
import { SplitCompare } from "../components/SplitCompare";
import { formatBytes, inspectModArchive, type InspectedArchive } from "../lib/blake3";
import { Link, useRoute } from "../lib/router";
import { LookApproxPane, lookParamsToQuery } from "./ShadersPage";

type SubmitMode = "mod" | "pack" | "shader";

function modeFromParam(raw: string | null): SubmitMode {
  if (raw === "pack" || raw === "shader") return raw;
  return "mod";
}

function inferOwnerFromRepo(url: string): string {
  const m = url.trim().match(/^https?:\/\/(?:github\.com|codeberg\.org|gitlab\.com)\/([A-Za-z0-9-]+)\//i);
  return m ? m[1] : "";
}

export function SubmitPage() {
  const { path } = useRoute();
  const params = useMemo(() => {
    const qIdx = path.indexOf("?");
    return new URLSearchParams(qIdx >= 0 ? path.slice(qIdx + 1) : "");
  }, [path]);

  const [mode, setMode] = useState<SubmitMode>(() => modeFromParam(params.get("type")));

  useEffect(() => {
    const t = params.get("type");
    if (t === "mod" || t === "pack" || t === "shader") setMode(t);
  }, [params]);

  const title = mode === "mod" ? "Submit mod" : mode === "pack" ? "New pack" : "New look";
  const sub =
    mode === "mod"
      ? "Keep your files on GitHub. Opens a single-file PR, no account needed."
      : mode === "pack"
        ? "Pick mods to share by link, or publish to Marrow."
        : "Tune a Bloodstream Look. Share by link or publish with zero hosting.";

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <div className="wb-narrow" style={{ marginInline: "auto" }}>
          <div className="cat-head">
            <div>
              <h1 className="cat-title">{title}</h1>
              <p className="cat-sub">{sub}</p>
            </div>
          </div>

          <div className="mc-tabs" role="tablist" aria-label="Type">
            {(["mod", "pack", "shader"] as const).map((m) => (
              <button
                key={m}
                type="button"
                role="tab"
                aria-selected={mode === m}
                className="mc-tab"
                data-active={mode === m || undefined}
                onClick={() => setMode(m)}
              >
                {m === "mod" ? "Mod" : m === "pack" ? "Pack" : "Shader"}
              </button>
            ))}
          </div>

          <div className="mc-panel wb-panel">
            {mode === "mod" && <SubmitModForm />}
            {mode === "pack" && <BuildPackForm params={params} />}
            {mode === "shader" && <BuildShaderForm params={params} />}
          </div>
        </div>
      </div>
    </div>
  );
}

function SubmitModForm() {
  const [name, setName] = useState("");
  const [summary, setSummary] = useState("");
  const [repoUrl, setRepoUrl] = useState("");
  const [downloadUrl, setDownloadUrl] = useState("");
  const [ownerOverride, setOwnerOverride] = useState("");
  const [version, setVersion] = useState("0.0.1");
  const [category, setCategory] = useState<ModCategory>("tech");
  const [license, setLicense] = useState("MIT");
  const [imageUrl, setImageUrl] = useState("");
  const [moreOpen, setMoreOpen] = useState(false);
  const [codeFile, setCodeFile] = useState<{ name: string; info: InspectedArchive } | null>(null);
  const [dragging, setDragging] = useState(false);
  const [showJson, setShowJson] = useState(false);
  const [copied, setCopied] = useState(false);
  const fileRef = useRef<HTMLInputElement | null>(null);

  const handleFile = async (file: File | undefined) => {
    if (!file) return;
    const buf = new Uint8Array(await file.arrayBuffer());
    setCodeFile({ name: file.name, info: inspectModArchive(buf, true) });
  };

  const onDrop = (e: DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setDragging(false);
    void handleFile(e.dataTransfer.files?.[0]);
  };

  const id = slugifyId(name || "my-mod");
  const owner = ownerOverride.trim() || inferOwnerFromRepo(repoUrl) || "your-github-username";
  const filename = `mods/${id}.json`;
  const hasUrl = downloadUrl.trim().length > 0;
  const needsFileCheck = hasUrl && !codeFile?.info.ok;

  const json = useMemo(
    () =>
      JSON.stringify(
        {
          schema: 1,
          id,
          name: name.trim() || "My Mod",
          summary: summary.trim() || "Short description of what this mod does.",
          category,
          owners: [owner],
          author: owner,
          official: false,
          license: license.trim() || "MIT",
          side: "both",
          repo: repoUrl.trim() || `https://github.com/${owner}/${id}`,
          cover: imageUrl.trim() || null,
          permissions: [],
          needs_pc_access: false,
          versions:
            hasUrl && codeFile?.info.ok
              ? [
                  {
                    version: version.trim() || "0.0.1",
                    mc: CATALOG_MC_VERSION,
                    released: new Date().toISOString().slice(0, 10),
                    yanked: false,
                    caps: [],
                    needs_pc_access: false,
                    layers: [
                      {
                        kind: "code",
                        blake3: codeFile.info.blake3,
                        size: codeFile.info.size,
                        urls: [downloadUrl.trim()],
                      },
                    ],
                  },
                ]
              : [],
        },
        null,
        2
      ),
    [id, owner, name, summary, category, license, repoUrl, imageUrl, version, downloadUrl, hasUrl, codeFile]
  );

  const prUrl = buildGitHubNewFileUrl(filename, json, `Add mod: ${name.trim() || id}`);

  const copyJson = async () => {
    try {
      await navigator.clipboard.writeText(json);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1600);
    } catch {
      // Ignore clipboard failure.
    }
  };

  return (
    <>
      <div className="wb-fields">
        <div className="wb-row-2">
          <div className="wb-field">
            <label htmlFor="mod-name">Name</label>
            <input
              id="mod-name"
              className="mc-input"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="Vein"
            />
          </div>
          <div className="wb-field">
            <label htmlFor="mod-cat">Category</label>
            <select
              id="mod-cat"
              className="mc-select"
              value={category}
              onChange={(e) => setCategory(e.target.value as ModCategory)}
            >
              <option value="tech">Tech</option>
              <option value="visuals">Visuals</option>
              <option value="utility">Utility</option>
              <option value="library">Library</option>
            </select>
          </div>
        </div>

        <div className="wb-field">
          <label htmlFor="mod-summary">Summary</label>
          <input
            id="mod-summary"
            className="mc-input"
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="Mine whole ore veins while holding sneak."
            maxLength={120}
          />
        </div>

        <div className="wb-field">
          <label htmlFor="mod-repo">Repo URL</label>
          <input
            id="mod-repo"
            type="url"
            className="mc-input"
            value={repoUrl}
            onChange={(e) => setRepoUrl(e.target.value)}
            placeholder="https://github.com/you/vein"
          />
        </div>

        <div className="wb-field">
          <label htmlFor="mod-dl">Release file (optional)</label>
          <div
            className="mc-drop"
            data-dragging={dragging || undefined}
            data-state={codeFile ? (codeFile.info.ok ? "ok" : "err") : undefined}
            role="button"
            tabIndex={0}
            onClick={() => fileRef.current?.click()}
            onKeyDown={(e) => {
              if (e.key === "Enter" || e.key === " ") {
                e.preventDefault();
                fileRef.current?.click();
              }
            }}
            onDragOver={(e) => {
              e.preventDefault();
              setDragging(true);
            }}
            onDragLeave={() => setDragging(false)}
            onDrop={onDrop}
          >
            <input
              ref={fileRef}
              type="file"
              accept=".marrow,.zip"
              style={{ display: "none" }}
              onChange={(e) => void handleFile(e.target.files?.[0])}
            />
            {!codeFile && (
              <>
                <span className="mc-drop-title">Drop .marrow file to verify</span>
                <span className="wb-hint">Hashed locally, never uploaded</span>
              </>
            )}
            {codeFile && codeFile.info.ok && (
              <>
                <span className="mc-drop-title" style={{ color: "var(--mc-ok)" }}>
                  <PxCheck size={12} /> {codeFile.name}
                </span>
                <span className="wb-hint mono">
                  {formatBytes(codeFile.info.size)} / {codeFile.info.blake3.slice(0, 10)}...
                </span>
              </>
            )}
            {codeFile && !codeFile.info.ok && (
              <span className="mc-drop-title" style={{ color: "var(--mc-danger)" }}>
                {codeFile.info.error}
              </span>
            )}
          </div>
          {(codeFile?.info.ok || hasUrl) && (
            <input
              id="mod-dl"
              type="url"
              className="mc-input"
              value={downloadUrl}
              onChange={(e) => setDownloadUrl(e.target.value)}
              placeholder="https://github.com/you/vein/releases/download/v0.0.1/vein-0.0.1.marrow"
              aria-label="Release download URL"
            />
          )}
        </div>

        <div>
          <button type="button" className="mc-link-btn" onClick={() => setMoreOpen((o) => !o)}>
            {moreOpen ? "- Less options" : "+ More options (version, license, screenshot)"}
          </button>
        </div>

        {moreOpen && (
          <div className="wb-fields">
            <div className="wb-row-3">
              <div className="wb-field">
                <label htmlFor="mod-ver">Version</label>
                <input id="mod-ver" className="mc-input" value={version} onChange={(e) => setVersion(e.target.value)} />
              </div>
              <div className="wb-field">
                <label htmlFor="mod-lic">License</label>
                <input id="mod-lic" className="mc-input" value={license} onChange={(e) => setLicense(e.target.value)} />
              </div>
              <div className="wb-field">
                <label htmlFor="mod-owner">Owner</label>
                <input
                  id="mod-owner"
                  className="mc-input"
                  value={ownerOverride}
                  onChange={(e) => setOwnerOverride(e.target.value)}
                  placeholder={inferOwnerFromRepo(repoUrl) || "github-user"}
                />
              </div>
            </div>
            <div className="wb-field">
              <label htmlFor="mod-img">Screenshot URL</label>
              <input
                id="mod-img"
                type="url"
                className="mc-input"
                value={imageUrl}
                onChange={(e) => setImageUrl(e.target.value)}
                placeholder="https://..."
              />
            </div>
          </div>
        )}
      </div>

      <div className="wb-actions">
        <div className="wb-actions-left">
          {needsFileCheck ? (
            <button type="button" className="mc-btn mc-btn-primary" disabled>
              Drop .marrow to verify
            </button>
          ) : (
            <a href={prUrl} target="_blank" rel="noopener noreferrer" className="mc-btn mc-btn-primary">
              Open PR on GitHub
            </a>
          )}
          <button type="button" className="mc-btn mc-btn-icon" onClick={copyJson} aria-label="Copy JSON" title={copied ? "Copied" : "Copy JSON"}>
            {copied ? <PxCheck size={12} /> : <PxCopy size={13} />}
          </button>
        </div>
        <button type="button" className="mc-link-btn" onClick={() => setShowJson((s) => !s)}>
          {showJson ? "Hide JSON" : filename}
        </button>
      </div>

      {showJson && <pre className="mc-well wb-json">{json}</pre>}
    </>
  );
}

function BuildPackForm({ params }: { params: URLSearchParams }) {
  const fromPack = params.get("from") ? PACK_BY_ID[params.get("from")!] : undefined;
  const fromMods = (params.get("mods") ?? "")
    .split(",")
    .map((s) => s.trim())
    .filter((id) => id in MOD_BY_ID);

  const [name, setName] = useState(fromPack ? `${fromPack.name} Remix` : "");
  const [summary, setSummary] = useState(fromPack ? fromPack.summary : "");
  const [bannerIdx, setBannerIdx] = useState(0);
  const [recShader, setRecShader] = useState(fromPack?.recommendedShader ?? "");
  const [selected, setSelected] = useState<string[]>(() =>
    fromPack ? [...fromPack.modIds] : fromMods.length > 0 ? fromMods : ["vessel", "jei", "bloodstream"]
  );
  const [showJson, setShowJson] = useState(false);
  const [copiedLink, setCopiedLink] = useState(false);

  const toggle = (id: string) => {
    setSelected((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };

  const id = slugifyId(name || "my-pack");
  const banner = PACK_BANNERS[bannerIdx] ?? PACK_BANNERS[0];
  const sharePath = useMemo(() => {
    const q = new URLSearchParams();
    if (name.trim()) q.set("name", name.trim());
    if (summary.trim()) q.set("desc", summary.trim());
    if (bannerIdx > 0) q.set("banner", String(bannerIdx));
    if (recShader) q.set("shader", recShader);
    q.set("mods", selected.join(","));
    return `/packs/shared/?${q.toString()}`;
  }, [name, summary, bannerIdx, recShader, selected]);

  const filename = `packs/${id}.json`;
  const json = useMemo(
    () =>
      JSON.stringify(
        {
          schema: 1,
          id,
          name: name.trim() || "My Pack",
          summary: summary.trim() || "Custom Marrow modpack.",
          owners: ["your-github-username"],
          author: "your-github-username",
          official: false,
          mc: CATALOG_MC_VERSION,
          banner: `https://marrowmc.com${banner.src}`,
          ...(recShader ? { recommended_shader: recShader } : {}),
          versions: [
            {
              version: "0.0.1",
              mc: CATALOG_MC_VERSION,
              released: new Date().toISOString().slice(0, 10),
              yanked: false,
              allow_caps: [],
              mods: selected.map((mid) => ({ id: mid, version: MOD_BY_ID[mid]?.version ?? "0.0.1" })),
            },
          ],
        },
        null,
        2
      ),
    [id, name, summary, banner.src, recShader, selected]
  );

  const prUrl = buildGitHubNewFileUrl(filename, json, `Add pack: ${name.trim() || id}`);

  const copyShareLink = async () => {
    if (typeof window === "undefined") return;
    try {
      await navigator.clipboard.writeText(`${window.location.origin}${sharePath}`);
      setCopiedLink(true);
      window.setTimeout(() => setCopiedLink(false), 1600);
    } catch {
      // Ignore clipboard failure.
    }
  };

  return (
    <>
      <div className="wb-fields">
        <div className="wb-row-2">
          <div className="wb-field">
            <label htmlFor="pack-name">Name</label>
            <input
              id="pack-name"
              className="mc-input"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="Friday Night SMP"
            />
          </div>
          <div className="wb-field">
            <label htmlFor="pack-shader">Shader (optional)</label>
            <select
              id="pack-shader"
              className="mc-select"
              value={recShader}
              onChange={(e) => setRecShader(e.target.value)}
            >
              <option value="">None</option>
              {CATALOG_SHADERS.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.name}
                </option>
              ))}
            </select>
          </div>
        </div>

        <div className="wb-field">
          <label htmlFor="pack-summary">Summary</label>
          <input
            id="pack-summary"
            className="mc-input"
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="Light tech and shaders for our server."
            maxLength={140}
          />
        </div>

        <div className="wb-field">
          <label>Banner</label>
          <div className="banner-slots">
            {PACK_BANNERS.map((b, i) => (
              <button
                key={b.src}
                type="button"
                className="banner-slot"
                data-active={i === bannerIdx || undefined}
                onClick={() => setBannerIdx(i)}
                aria-label={`Banner ${i + 1}`}
              >
                <img
                  src={mediaThumb(b.src)}
                  alt=""
                  width={640}
                  height={360}
                  style={{
                    objectPosition: b.focus ?? "50% 50%",
                    ["--card-zoom" as string]: String(b.zoom ?? 1),
                  }}
                />
              </button>
            ))}
          </div>
        </div>

        <div className="wb-field">
          <label>Mods ({selected.length})</label>
          <div className="mc-well">
            {CATALOG_MODS.map((mod) => {
              const checked = selected.includes(mod.id);
              return (
                <button
                  key={mod.id}
                  type="button"
                  className="mc-row"
                  aria-pressed={checked}
                  onClick={() => toggle(mod.id)}
                >
                  <span className="mc-check" data-checked={checked || undefined}>
                    {checked && <PxCheck size={10} />}
                  </span>
                  <div className="mc-row-thumb">
                    {mod.cover ? <img src={mediaThumb(mod.cover.src)} alt="" width={640} height={360} loading="lazy" decoding="async" /> : <PxBook size={20} />}
                  </div>
                  <div className="mc-row-copy">
                    <div className="mc-row-name">{mod.name}</div>
                    <div className="mc-row-sub">{mod.summary}</div>
                  </div>
                </button>
              );
            })}
          </div>
        </div>
      </div>

      <div className="wb-actions">
        <div className="wb-actions-left">
          <button
            type="button"
            className="mc-btn mc-btn-primary"
            disabled={selected.length === 0}
            onClick={copyShareLink}
          >
            {copiedLink ? "Link copied" : "Copy share link"}
          </button>
          {selected.length > 0 && (
            <Link href={sharePath} className="mc-btn">
              Open
            </Link>
          )}
          <a href={prUrl} target="_blank" rel="noopener noreferrer" className="mc-btn">
            Publish PR
          </a>
        </div>
        <button type="button" className="mc-link-btn" onClick={() => setShowJson((s) => !s)}>
          {showJson ? "Hide JSON" : "JSON"}
        </button>
      </div>

      {showJson && <pre className="mc-well wb-json">{json}</pre>}
    </>
  );
}

const SLIDERS: readonly {
  key: Exclude<keyof LookParams, "tonemap">;
  label: string;
  min: number;
  max: number;
  step: number;
  signed?: boolean;
}[] = [
  { key: "warmth", label: "Warmth", min: -0.8, max: 0.8, step: 0.02, signed: true },
  { key: "exposure", label: "Exposure", min: 0.5, max: 2.0, step: 0.02 },
  { key: "bloom", label: "Bloom", min: 0.0, max: 1.5, step: 0.02 },
  { key: "contrast", label: "Contrast", min: 0.7, max: 1.5, step: 0.02 },
  { key: "saturation", label: "Saturation", min: 0.0, max: 1.8, step: 0.02 },
  { key: "fog", label: "Fog", min: 0.0, max: 1.5, step: 0.02 },
  { key: "vignette", label: "Vignette", min: 0.0, max: 1.0, step: 0.02 },
];

const TONEMAPS: readonly LookTonemap[] = ["aces", "agx", "neutral"];

function McSlider({
  label,
  value,
  min,
  max,
  step,
  signed,
  onChange,
}: {
  label: string;
  value: number;
  min: number;
  max: number;
  step: number;
  signed?: boolean;
  onChange: (v: number) => void;
}) {
  const pct = Math.max(0, Math.min(1, (value - min) / (max - min)));
  const formatted = signed && value > 0 ? `+${value.toFixed(2)}` : value.toFixed(2);
  return (
    <div className="mc-slider">
      <div className="mc-slider-thumb" style={{ left: `calc(${(pct * 100).toFixed(2)}% - ${(pct * 16).toFixed(2)}px)` }} />
      <span className="mc-slider-label">
        {label}: {formatted}
      </span>
      <input
        type="range"
        aria-label={label}
        min={min}
        max={max}
        step={step}
        value={value}
        onChange={(e) => onChange(Number(e.target.value))}
      />
    </div>
  );
}

function BuildShaderForm({ params }: { params: URLSearchParams }) {
  const fromShader = params.get("from") ? SHADER_BY_ID[params.get("from")!] : undefined;
  const [name, setName] = useState(fromShader ? `${fromShader.name} Remix` : params.get("name") ?? "");
  const [summary, setSummary] = useState(fromShader ? fromShader.summary : params.get("desc") ?? "");
  const [look, setLook] = useState<LookParams>(() =>
    fromShader
      ? { ...fromShader.params }
      : params.has("warmth") || params.has("exposure")
        ? clampLookParams({
            warmth: params.get("warmth"),
            exposure: params.get("exposure"),
            bloom: params.get("bloom"),
            contrast: params.get("contrast"),
            saturation: params.get("saturation"),
            fog: params.get("fog"),
            vignette: params.get("vignette"),
            tonemap: params.get("tonemap"),
          })
        : { ...DEFAULT_LOOK_PARAMS }
  );
  const [showJson, setShowJson] = useState(false);
  const [copiedLink, setCopiedLink] = useState(false);

  const cycleTonemap = () => {
    const next = TONEMAPS[(TONEMAPS.indexOf(look.tonemap) + 1) % TONEMAPS.length];
    setLook((prev) => ({ ...prev, tonemap: next }));
  };

  const id = slugifyId(name || "my-look");
  const filename = `shaders/${id}.json`;
  const sharePath = `/shaders/shared/?${lookParamsToQuery(name, summary, look)}`;

  const json = useMemo(
    () =>
      JSON.stringify(
        {
          schema: 1,
          id,
          name: name.trim() || "My Look",
          summary: summary.trim() || "Custom native Bloodstream Look.",
          kind: "look",
          owners: ["your-github-username"],
          author: "your-github-username",
          official: false,
          license: "MIT",
          requires: "bloodstream",
          before: `https://marrowmc.com${VANILLA_SHADER_BEFORE}`,
          after: null,
          versions: [
            {
              version: "0.0.1",
              mc: CATALOG_MC_VERSION,
              released: new Date().toISOString().slice(0, 10),
              yanked: false,
              params: look,
            },
          ],
        },
        null,
        2
      ),
    [id, name, summary, look]
  );

  const prUrl = buildGitHubNewFileUrl(filename, json, `Add shader look: ${name.trim() || id}`);

  const copyShareLink = async () => {
    if (typeof window === "undefined") return;
    try {
      await navigator.clipboard.writeText(`${window.location.origin}${sharePath}`);
      setCopiedLink(true);
      window.setTimeout(() => setCopiedLink(false), 1600);
    } catch {
      // Ignore clipboard failure.
    }
  };

  return (
    <>
      <div>
        <div className="shader-card-stage">
          <SplitCompare
            left={{ src: VANILLA_SHADER_BEFORE, alt: "Vanilla Minecraft sunset" }}
            right={<LookApproxPane src={VANILLA_SHADER_BEFORE} params={look} alt="Custom Look preview" />}
            leftLabel="Vanilla"
            rightLabel={name.trim() || "Preview"}
            defaultSplit={45}
            ariaLabel="Preview your custom Look"
          />
        </div>
        <div className="wb-hint" style={{ marginTop: 6, textAlign: "right" }}>
          Approximate browser preview
        </div>
      </div>

      <div className="mc-slider-grid">
        {SLIDERS.map((s) => (
          <McSlider
            key={s.key}
            label={s.label}
            value={look[s.key]}
            min={s.min}
            max={s.max}
            step={s.step}
            signed={s.signed}
            onChange={(v) => setLook((prev) => ({ ...prev, [s.key]: v }))}
          />
        ))}
        <button type="button" className="mc-btn" style={{ fontSize: 14 }} onClick={cycleTonemap}>
          Tonemap: {look.tonemap.toUpperCase()}
        </button>
      </div>

      <div className="wb-row-2">
        <div className="wb-field">
          <label htmlFor="sh-name">Name</label>
          <input
            id="sh-name"
            className="mc-input"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Cold Morning"
          />
        </div>
        <div className="wb-field">
          <label htmlFor="sh-summary">Summary</label>
          <input
            id="sh-summary"
            className="mc-input"
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="Crisp pale sky, soft fog."
            maxLength={140}
          />
        </div>
      </div>

      <div className="wb-actions">
        <div className="wb-actions-left">
          <button type="button" className="mc-btn mc-btn-primary" onClick={copyShareLink}>
            {copiedLink ? "Link copied" : "Copy share link"}
          </button>
          <Link href={sharePath} className="mc-btn">
            Open
          </Link>
          <a href={prUrl} target="_blank" rel="noopener noreferrer" className="mc-btn">
            Publish PR
          </a>
        </div>
        <button type="button" className="mc-link-btn" onClick={() => setShowJson((s) => !s)}>
          {showJson ? "Hide JSON" : "JSON"}
        </button>
      </div>

      {showJson && <pre className="mc-well wb-json">{json}</pre>}
    </>
  );
}