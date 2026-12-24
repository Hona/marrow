import { useEffect, useMemo, useState } from "react";
import {
  buildGitHubNewFileUrl,
  CATALOG_MC_VERSION,
  CATALOG_MODS,
  MOD_BY_ID,
  PACK_BANNERS,
  PACK_BY_ID,
  slugifyId,
  type ModCategory,
} from "../data/catalogData";
import { IconArrowRight, IconCheck, IconCopy } from "../components/Icons";
import { Link, useRoute } from "../lib/router";
import { ModCard } from "./ModsPage";

const CATEGORY_LABELS: Record<ModCategory, string> = {
  tech: "Tech",
  visuals: "Visuals",
  utility: "Utility",
  library: "Library",
};

export function SubmitPage() {
  const { path } = useRoute();
  const params = useMemo(() => {
    const qIdx = path.indexOf("?");
    return new URLSearchParams(qIdx >= 0 ? path.slice(qIdx + 1) : "");
  }, [path]);

  const [mode, setMode] = useState<"mod" | "pack">(params.get("type") === "pack" ? "pack" : "mod");

  useEffect(() => {
    if (params.get("type") === "pack") setMode("pack");
    else if (params.get("type") === "mod") setMode("mod");
  }, [params]);

  return (
    <div className="wrap cat-page">
      <div className="cat-head">
        <div>
          <h1 className="cat-title">{mode === "mod" ? "Submit a mod" : "Make a pack"}</h1>
          <p className="cat-sub">
            {mode === "mod"
              ? "No account or upload needed. Keep your files on GitHub and open a one-file PR."
              : "Pick your mods, share a link with friends, or publish it to Marrow."}
          </p>
        </div>
        <div className="tabs" role="tablist" aria-label="Submission type">
          <button
            type="button"
            role="tab"
            aria-selected={mode === "mod"}
            className="tab"
            data-active={mode === "mod" || undefined}
            onClick={() => setMode("mod")}
          >
            Mod
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={mode === "pack"}
            className="tab"
            data-active={mode === "pack" || undefined}
            onClick={() => setMode("pack")}
          >
            Pack
          </button>
        </div>
      </div>

      {mode === "mod" ? <SubmitModForm /> : <BuildPackForm params={params} />}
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
  const [showJson, setShowJson] = useState(false);
  const [copied, setCopied] = useState(false);

  const id = slugifyId(name || "my-mod");
  const filename = `mods/${id}.json`;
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
          versions: downloadUrl.trim()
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
                      blake3: "<paste blake3 from marrow pack>",
                      size: 0,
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
    [id, owner, name, summary, category, license, repoUrl, imageUrl, version, downloadUrl]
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
          <label htmlFor="mod-dl">Download link</label>
          <input
            id="mod-dl"
            type="url"
            className="cat-input"
            value={downloadUrl}
            onChange={(e) => setDownloadUrl(e.target.value)}
            placeholder="https://github.com/you/vein/releases/download/v0.0.1/vein.marrow"
          />
          <span className="field-hint">
            Direct link from GitHub Releases, Codeberg, or GitLab. We verify and pin it on your PR.
          </span>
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
          <span className="field-hint">Your README becomes the mod page automatically.</span>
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
          <a href={prUrl} target="_blank" rel="noopener noreferrer" className="btn btn-primary">
            Open PR on GitHub
            <IconArrowRight size={14} />
          </a>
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
  const [summary, setSummary] = useState(fromPack ? fromPack.summary : "");
  const [bannerIdx, setBannerIdx] = useState(0);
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
    q.set("mods", selected.join(","));
    return `/packs/shared/?${q.toString()}`;
  }, [name, summary, bannerIdx, selected]);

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
    [id, name, summary, banner.src, selected]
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