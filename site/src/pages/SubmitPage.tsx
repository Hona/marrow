import { useEffect, useMemo, useRef, useState, type DragEvent } from "react";
import {
  buildGitHubNewFileUrl,
  CATALOG_MC_VERSION,
  CATALOG_MODS,
  CATALOG_SHADERS,
  clampLookParams,
  DEFAULT_LOOK_PARAMS,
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
import { IconArrowRight, IconCheck, IconCopy } from "../components/Icons";
import { SplitCompare } from "../components/SplitCompare";
import { formatBytes, inspectModArchive, type InspectedArchive } from "../lib/blake3";
import { Link, useRoute } from "../lib/router";
import { ModCard } from "./ModsPage";
import { LookApproxPane, lookParamsToQuery } from "./ShadersPage";

type SubmitMode = "mod" | "pack" | "shader";

const CATEGORY_LABELS: Record<ModCategory, string> = {
  tech: "Tech",
  visuals: "Visuals",
  utility: "Utility",
  library: "Library",
};

function modeFromParam(raw: string | null): SubmitMode {
  if (raw === "pack" || raw === "shader") return raw;
  return "mod";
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

  const title = mode === "mod" ? "Submit a mod" : mode === "pack" ? "Make a pack" : "Make a look";
  const sub =
    mode === "mod"
      ? "No account or upload needed. Keep your files on GitHub and open a one-file PR."
      : mode === "pack"
        ? "Pick your mods, share a link with friends, or publish it to Marrow."
        : "Tune a native Bloodstream Look. Share a link instantly or publish with zero file hosting.";

  return (
    <div className="wrap cat-page">
      <div className="cat-head">
        <div>
          <h1 className="cat-title">{title}</h1>
          <p className="cat-sub">{sub}</p>
        </div>
        <div className="tabs" role="tablist" aria-label="Submission type">
          {(["mod", "pack", "shader"] as const).map((m) => (
            <button
              key={m}
              type="button"
              role="tab"
              aria-selected={mode === m}
              className="tab"
              data-active={mode === m || undefined}
              onClick={() => setMode(m)}
            >
              {m === "mod" ? "Mod" : m === "pack" ? "Pack" : "Shader"}
            </button>
          ))}
        </div>
      </div>

      {mode === "mod" && <SubmitModForm />}
      {mode === "pack" && <BuildPackForm params={params} />}
      {mode === "shader" && <BuildShaderForm params={params} />}
    </div>
  );
}

function SubmitModForm() {
  const [name, setName] = useState("");
  const [owner, setOwner] = useState("");
  const [summary, setSummary] = useState("");
  const [repoUrl, setRepoUrl] = useState("");
  const [downloadUrl, setDownloadUrl] = useState("");
  const [version, setVersion] = useState("0.0.1");
  const [category, setCategory] = useState<ModCategory>("tech");
  const [license, setLicense] = useState("MIT");
  const [imageUrl, setImageUrl] = useState("");
  const [codeFile, setCodeFile] = useState<{ name: string; info: InspectedArchive } | null>(null);
  const [dragging, setDragging] = useState(false);
  const [showJson, setShowJson] = useState(false);
  const [copied, setCopied] = useState(false);
  const fileRef = useRef<HTMLInputElement | null>(null);

  const handleFile = async (file: File | undefined) => {
    if (!file) return;
    const buf = new Uint8Array(await file.arrayBuffer());
    const info = inspectModArchive(buf, true);
    setCodeFile({ name: file.name, info });
  };

  const onDrop = (e: DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setDragging(false);
    void handleFile(e.dataTransfer.files?.[0]);
  };

  const id = slugifyId(name || "my-mod");
  const filename = `mods/${id}.json`;
  const hasUrl = downloadUrl.trim().length > 0;
  const hasVerifiedFile = Boolean(codeFile?.info.ok);
  const needsFileCheck = hasUrl && !hasVerifiedFile;

  const json = useMemo(
    () =>
      JSON.stringify(
        {
          schema: 1,
          id,
          name: name.trim() || "My Mod",
          summary: summary.trim() || "Short description of what this mod does.",
          category,
          owners: [owner.trim() || "your-github-username"],
          author: owner.trim() || "your-github-username",
          official: false,
          license: license.trim() || "MIT",
          side: "both",
          repo: repoUrl.trim() || `https://github.com/${owner.trim() || "you"}/${id}`,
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
  const safeCover = /^https:\/\//i.test(imageUrl.trim())
    ? { src: imageUrl.trim(), alt: name.trim() || "Mod preview" }
    : null;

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
    <div className="submit-grid">
      <div>
        <div className="field-row">
          <div className="field">
            <label htmlFor="mod-name">Name</label>
            <input
              id="mod-name"
              className="cat-input"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="Vein"
            />
          </div>
          <div className="field">
            <label htmlFor="mod-owner">GitHub username</label>
            <input
              id="mod-owner"
              className="cat-input"
              value={owner}
              onChange={(e) => setOwner(e.target.value)}
              placeholder="yourname"
            />
          </div>
        </div>

        <div className="field">
          <label htmlFor="mod-summary">One-line description</label>
          <input
            id="mod-summary"
            className="cat-input"
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="Mine whole ore veins while holding sneak."
            maxLength={120}
          />
        </div>

        <div className="field">
          <label htmlFor="mod-repo">Source repo</label>
          <input
            id="mod-repo"
            type="url"
            className="cat-input"
            value={repoUrl}
            onChange={(e) => setRepoUrl(e.target.value)}
            placeholder="https://github.com/you/vein"
          />
        </div>

        <div className="field">
          <label htmlFor="mod-dl">Release download link (optional for listing)</label>
          <input
            id="mod-dl"
            type="url"
            className="cat-input"
            value={downloadUrl}
            onChange={(e) => setDownloadUrl(e.target.value)}
            placeholder="https://github.com/you/vein/releases/download/v0.0.1/vein-0.0.1.marrow"
          />
          <span className="field-hint">
            GitHub Releases, Codeberg, or GitLab over HTTPS.
          </span>
        </div>

        <div className="field">
          <label>Verify your .marrow file</label>
          <div
            className="drop-zone"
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
                <span className="drop-title">Drop your .marrow file here, or click to choose</span>
                <span className="field-hint">
                  Computes BLAKE3 and size in your browser and checks for blocked binaries. Nothing is uploaded.
                </span>
              </>
            )}
            {codeFile && codeFile.info.ok && (
              <>
                <span className="drop-title" style={{ color: "var(--ok)" }}>
                  <IconCheck size={13} /> {codeFile.name} &middot; {formatBytes(codeFile.info.size)} &middot; {codeFile.info.entries} files
                </span>
                <span className="field-hint mono">
                  blake3: {codeFile.info.blake3.slice(0, 16)}...{codeFile.info.blake3.slice(-8)}
                </span>
              </>
            )}
            {codeFile && !codeFile.info.ok && (
              <>
                <span className="drop-title" style={{ color: "var(--danger)" }}>
                  {codeFile.info.error}
                </span>
                <span className="field-hint">Click to choose a different file.</span>
              </>
            )}
          </div>
        </div>

        <div className="field-row">
          <div className="field">
            <label htmlFor="mod-cat">Category</label>
            <select
              id="mod-cat"
              className="cat-select"
              value={category}
              onChange={(e) => setCategory(e.target.value as ModCategory)}
            >
              <option value="tech">Tech</option>
              <option value="visuals">Visuals</option>
              <option value="utility">Utility</option>
              <option value="library">Library</option>
            </select>
          </div>
          <div className="field">
            <label htmlFor="mod-ver">Version</label>
            <input
              id="mod-ver"
              className="cat-input"
              value={version}
              onChange={(e) => setVersion(e.target.value)}
              placeholder="0.0.1"
            />
          </div>
        </div>

        <div className="field-row">
          <div className="field">
            <label htmlFor="mod-lic">License</label>
            <input
              id="mod-lic"
              className="cat-input"
              value={license}
              onChange={(e) => setLicense(e.target.value)}
              placeholder="MIT"
            />
          </div>
          <div className="field">
            <label htmlFor="mod-img">Screenshot URL (optional)</label>
            <input
              id="mod-img"
              type="url"
              className="cat-input"
              value={imageUrl}
              onChange={(e) => setImageUrl(e.target.value)}
              placeholder="https://..."
            />
          </div>
        </div>
      </div>

      <div className="submit-preview-col">
        <div className="rail-title" style={{ margin: 0 }}>
          Preview
        </div>
        <ModCard
          mod={{
            id,
            name: name.trim(),
            summary: summary.trim(),
            categoryLabel: CATEGORY_LABELS[category],
            cover: safeCover,
          }}
        />

        <div className="submit-actions">
          {needsFileCheck ? (
            <button type="button" className="btn btn-primary" disabled style={{ opacity: 0.5, cursor: "not-allowed" }}>
              Drop your .marrow file to verify
            </button>
          ) : (
            <a href={prUrl} target="_blank" rel="noopener noreferrer" className="btn btn-primary">
              Open PR on GitHub
              <IconArrowRight size={14} />
            </a>
          )}
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <button type="button" className="whisper" onClick={() => setShowJson((s) => !s)}>
              {showJson ? "Hide file" : `View ${filename}`}
            </button>
            <button type="button" className="whisper" onClick={copyJson}>
              {copied ? <IconCheck size={12} /> : <IconCopy size={12} />}
              <span style={{ marginLeft: 5 }}>{copied ? "Copied" : "Copy"}</span>
            </button>
          </div>
        </div>

        {showJson && <pre className="submit-json">{json}</pre>}
      </div>
    </div>
  );
}

function BuildPackForm({ params }: { params: URLSearchParams }) {
  const fromPack = params.get("from") ? PACK_BY_ID[params.get("from")!] : undefined;
  const fromMods = (params.get("mods") ?? "")
    .split(",")
    .map((s) => s.trim())
    .filter((id) => id in MOD_BY_ID);

  const [name, setName] = useState(fromPack ? `${fromPack.name} Remix` : "");
  const [owner, setOwner] = useState("");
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
          owners: [owner.trim() || "your-github-username"],
          author: owner.trim() || "your-github-username",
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
    [id, owner, name, summary, banner.src, recShader, selected]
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
    <div className="submit-grid">
      <div>
        <div className="field-row">
          <div className="field">
            <label htmlFor="pack-name">Pack name</label>
            <input
              id="pack-name"
              className="cat-input"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="Friday Night SMP"
            />
          </div>
          <div className="field">
            <label htmlFor="pack-owner">GitHub username (for PR)</label>
            <input
              id="pack-owner"
              className="cat-input"
              value={owner}
              onChange={(e) => setOwner(e.target.value)}
              placeholder="yourname"
            />
          </div>
        </div>

        <div className="field">
          <label htmlFor="pack-summary">One-line description</label>
          <input
            id="pack-summary"
            className="cat-input"
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="Light tech and shaders for our server."
            maxLength={140}
          />
        </div>

        <div className="field">
          <label>Banner</label>
          <div className="banner-picks">
            {PACK_BANNERS.map((b, i) => (
              <button
                key={b.src}
                type="button"
                className="banner-pick"
                data-active={i === bannerIdx || undefined}
                onClick={() => setBannerIdx(i)}
                aria-label={`Choose banner ${i + 1}`}
              >
                <img src={b.src} alt="" />
              </button>
            ))}
          </div>
        </div>

        <div className="field">
          <label htmlFor="pack-shader">Recommended shader (optional)</label>
          <select
            id="pack-shader"
            className="cat-select"
            value={recShader}
            onChange={(e) => setRecShader(e.target.value)}
          >
            <option value="">None (vanilla look by default)</option>
            {CATALOG_SHADERS.map((s) => (
              <option key={s.id} value={s.id}>
                {s.name}
              </option>
            ))}
          </select>
          <span className="field-hint">Never forced. Players on weaker laptops can leave it off.</span>
        </div>

        <div className="field">
          <label>Mods ({selected.length} selected)</label>
          <div className="row-panel">
            {CATALOG_MODS.map((mod) => {
              const checked = selected.includes(mod.id);
              return (
                <button
                  key={mod.id}
                  type="button"
                  className="mod-row"
                  style={{ width: "100%" }}
                  aria-pressed={checked}
                  onClick={() => toggle(mod.id)}
                >
                  <span className="check-box" data-checked={checked || undefined}>
                    {checked && <IconCheck size={11} />}
                  </span>
                  <div className="mod-row-thumb">
                    {mod.cover ? (
                      <img src={mod.cover.src} alt="" loading="lazy" />
                    ) : (
                      <span>{mod.name.slice(0, 2)}</span>
                    )}
                  </div>
                  <div className="mod-row-copy">
                    <div className="mod-row-name">{mod.name}</div>
                    <div className="mod-row-sub">{mod.summary}</div>
                  </div>
                </button>
              );
            })}
          </div>
        </div>
      </div>

      <div className="submit-preview-col">
        <div className="rail-title" style={{ margin: 0 }}>
          Preview
        </div>
        <div className="pack-card">
          <div className="pack-card-banner">
            <img
              src={banner.src}
              alt={banner.alt}
              style={{
                objectPosition: banner.focus ?? "50% 50%",
                ["--card-zoom" as string]: String(banner.zoom ?? 1),
              }}
            />
            <div className="pack-card-scrim" />
            <div className="pack-card-overlay">
              <h2 className="pack-card-name">{name.trim() || "Untitled pack"}</h2>
              <p className="pack-card-desc">
                {summary.trim() || "Short description for your friends or the catalog."}
              </p>
            </div>
          </div>
          <div className="pack-card-foot">
            <span className="tnum">{selected.length} mods</span>
            <span>MC {CATALOG_MC_VERSION}</span>
          </div>
        </div>

        <div className="submit-actions">
          <div style={{ display: "flex", gap: 8 }}>
            <button
              type="button"
              className="btn btn-primary"
              style={{ flex: 1 }}
              disabled={selected.length === 0}
              onClick={copyShareLink}
            >
              {copiedLink ? <IconCheck size={14} /> : <IconCopy size={14} />}
              {copiedLink ? "Link copied" : "Copy share link"}
            </button>
            {selected.length > 0 && (
              <Link href={sharePath} className="btn">
                Open
              </Link>
            )}
          </div>
          <a href={prUrl} target="_blank" rel="noopener noreferrer" className="btn">
            Publish via GitHub PR
            <IconArrowRight size={14} />
          </a>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <span className="field-hint">Share links work right away. No PR needed.</span>
            <button type="button" className="whisper" onClick={() => setShowJson((s) => !s)}>
              {showJson ? "Hide file" : "View file"}
            </button>
          </div>
        </div>

        {showJson && <pre className="submit-json">{json}</pre>}
      </div>
    </div>
  );
}

const SLIDERS: readonly { key: Exclude<keyof LookParams, "tonemap">; label: string; min: number; max: number; step: number }[] = [
  { key: "warmth", label: "Warmth", min: -0.8, max: 0.8, step: 0.02 },
  { key: "exposure", label: "Exposure", min: 0.5, max: 2.0, step: 0.02 },
  { key: "bloom", label: "Bloom", min: 0.0, max: 1.5, step: 0.02 },
  { key: "contrast", label: "Contrast", min: 0.7, max: 1.5, step: 0.02 },
  { key: "saturation", label: "Saturation", min: 0.0, max: 1.8, step: 0.02 },
  { key: "fog", label: "Fog", min: 0.0, max: 1.5, step: 0.02 },
  { key: "vignette", label: "Vignette", min: 0.0, max: 1.0, step: 0.02 },
];

function BuildShaderForm({ params }: { params: URLSearchParams }) {
  const fromShader = params.get("from") ? SHADER_BY_ID[params.get("from")!] : undefined;
  const [name, setName] = useState(fromShader ? `${fromShader.name} Remix` : params.get("name") ?? "");
  const [owner, setOwner] = useState("");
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
          owners: [owner.trim() || "your-github-username"],
          author: owner.trim() || "your-github-username",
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
    [id, owner, name, summary, look]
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
    <div className="submit-grid">
      <div>
        <div className="field-row">
          <div className="field">
            <label htmlFor="sh-name">Look name</label>
            <input
              id="sh-name"
              className="cat-input"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="Cold Morning"
            />
          </div>
          <div className="field">
            <label htmlFor="sh-owner">GitHub username (for PR)</label>
            <input
              id="sh-owner"
              className="cat-input"
              value={owner}
              onChange={(e) => setOwner(e.target.value)}
              placeholder="yourname"
            />
          </div>
        </div>

        <div className="field">
          <label htmlFor="sh-summary">One-line description</label>
          <input
            id="sh-summary"
            className="cat-input"
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="Crisp pale sky with subtle bloom and soft fog."
            maxLength={140}
          />
        </div>

        <div className="slider-panel">
          {SLIDERS.map((s) => (
            <label key={s.key} className="slider-row">
              <span>{s.label}</span>
              <input
                type="range"
                min={s.min}
                max={s.max}
                step={s.step}
                value={look[s.key]}
                onChange={(e) => setLook((prev) => ({ ...prev, [s.key]: Number(e.target.value) }))}
              />
              <span className="tnum slider-val">{look[s.key].toFixed(2)}</span>
            </label>
          ))}
          <div className="slider-row">
            <span>Tonemap</span>
            <select
              className="cat-select"
              style={{ gridColumn: "2 / 4", height: 32, padding: "4px 10px" }}
              value={look.tonemap}
              onChange={(e) => setLook((prev) => ({ ...prev, tonemap: e.target.value as LookTonemap }))}
              aria-label="Tonemap"
            >
              <option value="aces">ACES</option>
              <option value="agx">AgX</option>
              <option value="neutral">Neutral</option>
            </select>
          </div>
        </div>

        <p className="field-hint" style={{ marginTop: 12 }}>
          Full custom shader packs (custom passes and textures) open once the native Vulkan and Metal format lands.
        </p>
      </div>

      <div className="submit-preview-col">
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "baseline" }}>
          <span className="rail-title" style={{ margin: 0 }}>Preview</span>
          <span className="field-hint">Approximate in browser</span>
        </div>

        <div className="shader-card">
          <div className="shader-card-stage">
            <SplitCompare
              left={{ src: VANILLA_SHADER_BEFORE, alt: "Vanilla Minecraft sunset" }}
              right={<LookApproxPane src={VANILLA_SHADER_BEFORE} params={look} alt="Custom Look preview" />}
              leftLabel="Vanilla"
              rightLabel={name.trim() || "Your look"}
              defaultSplit={45}
              ariaLabel="Preview your custom Look"
            />
          </div>
          <div className="mod-card-body">
            <div className="mod-card-top">
              <h2 className="mod-card-name">{name.trim() || "Untitled look"}</h2>
              <span className="mod-card-meta">Look</span>
            </div>
            <p className="mod-card-desc">
              {summary.trim() || "Short description of your lighting and color feel."}
            </p>
          </div>
        </div>

        <div className="submit-actions">
          <div style={{ display: "flex", gap: 8 }}>
            <button type="button" className="btn btn-primary" style={{ flex: 1 }} onClick={copyShareLink}>
              {copiedLink ? <IconCheck size={14} /> : <IconCopy size={14} />}
              {copiedLink ? "Link copied" : "Copy share link"}
            </button>
            <Link href={sharePath} className="btn">
              Open
            </Link>
          </div>
          <a href={prUrl} target="_blank" rel="noopener noreferrer" className="btn">
            Publish via GitHub PR
            <IconArrowRight size={14} />
          </a>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <span className="field-hint">Stored inline (under 1 KB). Zero link rot.</span>
            <button type="button" className="whisper" onClick={() => setShowJson((s) => !s)}>
              {showJson ? "Hide file" : "View file"}
            </button>
          </div>
        </div>

        {showJson && <pre className="submit-json">{json}</pre>}
      </div>
    </div>
  );
}