import { useEffect, useMemo, useRef, useState, type DragEvent } from "react";
import {
  buildGitHubNewFileUrl,
  capPermissionLabel,
  CATALOG_MC_VERSION,
  CATALOG_MODS,
  CATALOG_SHADERS,
  clampLookParams,
  DEFAULT_LOOK_PARAMS,
  derivePermissionsFromCaps,
  LOOK_TONEMAP_LABELS,
  LOOK_TONEMAPS,
  MAX_MOD_CATEGORIES,
  mediaMiniThumb,
  mediaThumb,
  MOD_BY_ID,
  MOD_CATEGORIES,
  MOD_CATEGORY_LABELS,
  MOD_SIDE_LABELS,
  PACK_BANNERS,
  PACK_BY_ID,
  SHADER_BY_ID,
  slugifyId,
  sortCapsForDisplay,
  VANILLA_SHADER_BEFORE,
  type LookCoreNumericKey,
  type LookParams,
  type ModCategory,
  type RegistryModSide,
} from "../data/catalogData";
import { PxBook, PxCheck, PxCopy } from "../components/PixelIcons";
import { SplitCompare } from "../components/SplitCompare";
import { formatBytes } from "../lib/blake3";
import { ALLOWED_LICENSES, getLicenseWarning, isAllowedLicense } from "../lib/licenses";
import {
  getModFirstVersionBlocker,
  inspectMarrowArchive,
  isAllowedReleaseUrl,
  MAX_ARCHIVE_BYTES,
  REGISTRY_ID_RE,
  type InspectedMarrowArchive,
} from "../lib/marrowArchive";
import { Link, useRoute } from "../lib/router";
import { LookApproxPane, lookParamsToQuery } from "./ShadersPage";

/** Replaced on the client by vite.config.ts to preload the lazy chunk. */
export function preloadSubmitPage(): void {}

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
      ? "No Marrow account needed. You only need a GitHub account to open the PR."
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

const SUMMARY_MIN = 8;
const SUMMARY_MAX = 160;
const REGISTRY_SIDES: readonly RegistryModSide[] = ["both", "client", "server"];
const EMPTY_CAPS: readonly string[] = [];

function pickDefaultMc(versions: readonly string[]): string {
  if (versions.includes(CATALOG_MC_VERSION)) return CATALOG_MC_VERSION;
  const first = versions.find((v) => v.trim().length > 0);
  return first ? first.trim() : CATALOG_MC_VERSION;
}

function SubmitModForm() {
  const [name, setName] = useState("");
  const [idInput, setIdInput] = useState("");
  const [idTouched, setIdTouched] = useState(false);
  const [summary, setSummary] = useState("");
  const [repoUrl, setRepoUrl] = useState("");
  const [downloadUrl, setDownloadUrl] = useState("");
  const [notes, setNotes] = useState("");
  const [ownerOverride, setOwnerOverride] = useState("");
  const [version, setVersion] = useState("0.0.1");
  const [mc, setMc] = useState(CATALOG_MC_VERSION);
  const [side, setSide] = useState<RegistryModSide>("both");
  const [category, setCategory] = useState<ModCategory>("tech");
  const [extraCategories, setExtraCategories] = useState<ModCategory[]>([]);
  const [license, setLicense] = useState("MIT");
  const [imageUrl, setImageUrl] = useState("");
  const [moreOpen, setMoreOpen] = useState(false);
  const [codeFile, setCodeFile] = useState<{ name: string; info: InspectedMarrowArchive } | null>(null);
  const [readingFile, setReadingFile] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [showJson, setShowJson] = useState(false);
  const [copied, setCopied] = useState(false);
  const fileRef = useRef<HTMLInputElement | null>(null);
  const dropSeqRef = useRef(0);

  const handleFile = async (file: File | undefined) => {
    if (!file) return;
    const seq = ++dropSeqRef.current;
    setReadingFile(true);
    if (file.size > MAX_ARCHIVE_BYTES) {
      setReadingFile(false);
      setCodeFile({
        name: file.name,
        info: {
          ok: false,
          error: "Archive exceeds the 64 MiB code layer limit.",
          blake3: "",
          size: file.size,
          entries: 0,
        },
      });
      return;
    }
    try {
      const buf = new Uint8Array(await file.arrayBuffer());
      const info = await inspectMarrowArchive(buf);
      if (seq !== dropSeqRef.current) return;
      setCodeFile({ name: file.name, info });
      if (info.ok) {
        const m = info.manifest;
        setIdInput(m.id);
        setIdTouched(true);
        setName(m.name);
        setVersion(m.version);
        setSide(m.side);
        setMc(pickDefaultMc(m.mc));
        const manifestLicense = m.license.trim();
        if (manifestLicense) {
          setLicense(manifestLicense);
          if (!isAllowedLicense(manifestLicense)) setMoreOpen(true);
        }
        if (m.repo.trim()) {
          setRepoUrl((prev) => (prev.trim() ? prev : m.repo.trim()));
        }
        if (m.kind === "Library") {
          setCategory("library");
          setExtraCategories((prev) => prev.filter((c) => c !== "library"));
        }
      }
    } catch {
      if (seq !== dropSeqRef.current) return;
      setCodeFile({
        name: file.name,
        info: {
          ok: false,
          error: "Could not read this file. Try dropping the .marrow archive again.",
          blake3: "",
          size: file.size,
          entries: 0,
        },
      });
    } finally {
      if (seq === dropSeqRef.current) setReadingFile(false);
    }
  };

  const clearFile = () => {
    dropSeqRef.current++;
    setReadingFile(false);
    setCodeFile(null);
    if (fileRef.current) fileRef.current.value = "";
  };

  const onDrop = (e: DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setDragging(false);
    void handleFile(e.dataTransfer.files?.[0]);
  };

  const validInfo = codeFile?.info.ok ? codeFile.info : null;
  const manifest = validInfo?.manifest ?? null;
  const id = idTouched ? idInput.trim() : slugifyId(name || "my-mod");
  const effectiveId = id || "my-mod";
  const owner = ownerOverride.trim() || inferOwnerFromRepo(repoUrl) || "your-github-username";
  const filename = `mods/${effectiveId}.json`;
  const trimmedDownloadUrl = downloadUrl.trim();
  const hasUrl = trimmedDownloadUrl.length > 0;
  const hasValidUrl = isAllowedReleaseUrl(trimmedDownloadUrl);
  const hasBadFile = Boolean(codeFile && !codeFile.info.ok);
  const submitBlock = getModFirstVersionBlocker({
    readingFile,
    hasBadFile,
    hasValidArchive: Boolean(validInfo),
    downloadUrl: trimmedDownloadUrl,
    version,
  });
  const hasFirstVersion = submitBlock === null;
  const showReleaseFields = Boolean(validInfo || hasUrl);

  const caps = manifest ? manifest.caps : EMPTY_CAPS;
  const displayCaps = useMemo(() => sortCapsForDisplay(caps), [caps]);
  const permissions = useMemo(() => derivePermissionsFromCaps(caps), [caps]);
  const needsPcAccess = validInfo ? validInfo.needsPcAccess : false;
  const hasPkgBloodPcReason = Boolean(
    validInfo?.pcAccessReasons.some((r) => r.includes("package.blood"))
  );

  const mismatches = useMemo(() => {
    if (!manifest) return [];
    const out: string[] = [];
    if (id !== manifest.id) {
      out.push(`ID "${id || "(empty)"}" does not match marrow.blood ("${manifest.id}").`);
    }
    const verTrim = version.trim();
    if (verTrim !== manifest.version) {
      out.push(`Version "${verTrim || "(empty)"}" does not match marrow.blood ("${manifest.version}").`);
    }
    if (side !== manifest.side) {
      out.push(
        `Runs on "${MOD_SIDE_LABELS[side]}" (${side}) does not match marrow.blood ("${MOD_SIDE_LABELS[manifest.side]}", ${manifest.side}).`
      );
    }
    const mcTrim = mc.trim();
    if (manifest.mc.length > 0 && !manifest.mc.includes(mcTrim)) {
      out.push(
        `Minecraft "${mcTrim || "(empty)"}" is not listed in marrow.blood (${manifest.mc.join(", ")}).`
      );
    }
    return out;
  }, [manifest, id, version, side, mc]);

  const resetToManifest = () => {
    if (!manifest) return;
    setIdInput(manifest.id);
    setIdTouched(true);
    setVersion(manifest.version);
    setSide(manifest.side);
    setMc(pickDefaultMc(manifest.mc));
  };

  const summaryTooShort = summary.trim().length > 0 && summary.trim().length < SUMMARY_MIN;
  const idInvalid = idTouched && !REGISTRY_ID_RE.test(id);
  const effectiveRepo = repoUrl.trim() || `https://github.com/${owner}/${effectiveId}`;
  const licenseWarning = getLicenseWarning(license, { repo: effectiveRepo });

  const json = useMemo(() => {
    const trimmedNotes = notes.trim();
    return JSON.stringify(
      {
        schema: 1,
        id: effectiveId,
        name: name.trim() || "My Mod",
        summary: summary.trim() || "Short description of what this mod does.",
        category,
        ...(extraCategories.length > 0 ? { categories: [category, ...extraCategories] } : {}),
        owners: [owner],
        author: owner,
        official: false,
        license: license.trim() || "MIT",
        side,
        repo: repoUrl.trim() || `https://github.com/${owner}/${effectiveId}`,
        cover: imageUrl.trim() || null,
        permissions,
        needs_pc_access: needsPcAccess,
        versions:
          hasValidUrl && validInfo
            ? [
                {
                  version: version.trim() || "0.0.1",
                  mc: mc.trim() || CATALOG_MC_VERSION,
                  released: new Date().toISOString().slice(0, 10),
                  ...(trimmedNotes ? { notes: trimmedNotes } : {}),
                  yanked: false,
                  caps: [...caps],
                  needs_pc_access: needsPcAccess,
                  layers: [
                    {
                      kind: "code",
                      blake3: validInfo.blake3,
                      size: validInfo.size,
                      urls: [trimmedDownloadUrl],
                    },
                  ],
                },
              ]
            : [],
      },
      null,
      2
    );
  }, [
    effectiveId,
    owner,
    name,
    summary,
    category,
    extraCategories,
    license,
    side,
    repoUrl,
    imageUrl,
    permissions,
    needsPcAccess,
    version,
    mc,
    notes,
    caps,
    trimmedDownloadUrl,
    hasValidUrl,
    validInfo,
  ]);

  const prUrl = buildGitHubNewFileUrl(filename, json, `Add mod: ${name.trim() || effectiveId}`);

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
        <div className="wb-field">
          <div className="wb-label-row">
            <label htmlFor="mod-file">Release file</label>
            {codeFile && (
              <button type="button" className="mc-link-btn" onClick={clearFile}>
                Clear
              </button>
            )}
          </div>
          <div
            className="mc-drop"
            data-dragging={dragging || undefined}
            data-state={codeFile && !readingFile ? (codeFile.info.ok ? "ok" : "err") : undefined}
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
              id="mod-file"
              ref={fileRef}
              type="file"
              accept=".marrow,.zip"
              style={{ display: "none" }}
              onChange={(e) => {
                const file = e.target.files?.[0];
                e.target.value = "";
                void handleFile(file);
              }}
            />
            {readingFile && (
              <>
                <span className="mc-drop-title">Reading archive...</span>
                <span className="wb-hint">Checking marrow.blood locally</span>
              </>
            )}
            {!readingFile && !codeFile && (
              <>
                <span className="mc-drop-title">Drop .marrow file to fill &amp; verify</span>
                <span className="wb-hint">Required for the first version. Read locally, never uploaded.</span>
              </>
            )}
            {!readingFile && codeFile && codeFile.info.ok && (
              <>
                <span className="mc-drop-title" style={{ color: "var(--mc-ok)" }}>
                  <PxCheck size={12} /> {codeFile.name}
                </span>
                <span className="wb-hint mono">
                  {formatBytes(codeFile.info.size)} &middot; {codeFile.info.blake3.slice(0, 10)}...
                </span>
              </>
            )}
            {!readingFile && codeFile && !codeFile.info.ok && (
              <span className="mc-drop-title" role="alert" style={{ color: "var(--mc-danger)" }}>
                {codeFile.info.error}
              </span>
            )}
          </div>

          {validInfo && manifest && (
            <>
              <div className="wb-hint mono">
                {[
                  manifest.id,
                  `v${manifest.version}`,
                  manifest.mc.length > 0 ? `MC ${manifest.mc.join(", ")}` : "MC unset",
                  MOD_SIDE_LABELS[manifest.side],
                  ...(manifest.sdk ? [`SDK ${manifest.sdk}`] : []),
                ].join(" · ")}
              </div>

              <div className="mc-well wb-manifest" role="group" aria-label="Permissions from marrow.blood">
                <div className="wb-label-row">
                  <span className="rail-safe" style={{ marginBottom: 0 }}>
                    <span className="mc-dot" data-tone={needsPcAccess ? "warn" : undefined} />
                    <span>{needsPcAccess ? "Asks for PC access" : "Stays inside Minecraft"}</span>
                  </span>
                  <span className="wb-hint">From marrow.blood (read-only)</span>
                </div>
                {displayCaps.length === 0 ? (
                  <p className="wb-hint" style={{ margin: 0 }}>
                    No extra permissions (caps: []).
                  </p>
                ) : (
                  <ul className="wb-perm-list">
                    {displayCaps.map((cap) => (
                      <li key={cap} className="wb-perm-row">
                        <span>{capPermissionLabel(cap)}</span>
                        <code className="wb-perm-cap">{cap}</code>
                      </li>
                    ))}
                  </ul>
                )}
              </div>

              {validInfo.pcAccessReasons.length > 0 && (
                <div className="wb-notice" data-tone="warn" role="status">
                  <div className="wb-notice-title">PC access detected (needs_pc_access: true)</div>
                  <ul>
                    {validInfo.pcAccessReasons.map((reason) => (
                      <li key={reason}>{reason}</li>
                    ))}
                  </ul>
                  <p className="wb-hint" style={{ margin: 0 }}>
                    {hasPkgBloodPcReason
                      ? "marrow pack blocks ffi and non-empty package.blood caps. Remove them or expect manual review."
                      : "Host capabilities require manual review before merging."}
                  </p>
                </div>
              )}

              {validInfo.warnings.length > 0 && (
                <div className="wb-notice" data-tone="warn" role="status">
                  <ul>
                    {validInfo.warnings.map((warn) => (
                      <li key={warn}>{warn}</li>
                    ))}
                  </ul>
                </div>
              )}
            </>
          )}
        </div>

        <div className="wb-field">
          <label htmlFor="mod-name">Name</label>
          <input
            id="mod-name"
            className="mc-input"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Vein"
            maxLength={64}
          />
        </div>

        <div className="wb-row-2">
          <div className="wb-field">
            <label htmlFor="mod-cat">Category</label>
            <select
              id="mod-cat"
              className="mc-select"
              value={category}
              onChange={(e) => {
                const next = e.target.value as ModCategory;
                setCategory(next);
                setExtraCategories((prev) => prev.filter((c) => c !== next));
              }}
            >
              {MOD_CATEGORIES.map((cat) => (
                <option key={cat} value={cat}>
                  {MOD_CATEGORY_LABELS[cat]}
                </option>
              ))}
            </select>
          </div>
          <div className="wb-field">
            <label htmlFor="mod-side">Runs on</label>
            <select
              id="mod-side"
              className="mc-select"
              value={side}
              onChange={(e) => setSide(e.target.value as RegistryModSide)}
            >
              {REGISTRY_SIDES.map((s) => (
                <option key={s} value={s}>
                  {MOD_SIDE_LABELS[s]}
                </option>
              ))}
            </select>
          </div>
        </div>

        <div className="wb-field">
          <div className="wb-label-row">
            <span className="wb-label">Extra categories (optional)</span>
            <span className="wb-hint tnum">
              {extraCategories.length}/{MAX_MOD_CATEGORIES - 1}
            </span>
          </div>
          <div className="cat-tag-group" role="group" aria-label="Extra categories">
            {MOD_CATEGORIES.filter((cat) => cat !== category).map((cat) => {
              const selected = extraCategories.includes(cat);
              const atLimit = !selected && extraCategories.length >= MAX_MOD_CATEGORIES - 1;
              return (
                <button
                  key={cat}
                  type="button"
                  className="mc-tag-btn"
                  aria-pressed={selected}
                  disabled={atLimit}
                  onClick={() =>
                    setExtraCategories((prev) => {
                      if (prev.includes(cat)) return prev.filter((c) => c !== cat);
                      if (prev.length >= MAX_MOD_CATEGORIES - 1) return prev;
                      const next = new Set([...prev, cat]);
                      return MOD_CATEGORIES.filter((c) => c !== category && next.has(c));
                    })
                  }
                >
                  {MOD_CATEGORY_LABELS[cat]}
                </button>
              );
            })}
          </div>
        </div>

        <div className="wb-field">
          <div className="wb-label-row">
            <label htmlFor="mod-summary">Summary</label>
            <span className="wb-hint tnum">
              {summary.length}/{SUMMARY_MAX}
            </span>
          </div>
          <input
            id="mod-summary"
            className="mc-input"
            value={summary}
            onChange={(e) => setSummary(e.target.value)}
            placeholder="Mine whole ore veins while holding sneak."
            maxLength={SUMMARY_MAX}
          />
          {summaryTooShort && (
            <span className="wb-hint" style={{ color: "var(--mc-warn)" }}>
              Use at least {SUMMARY_MIN} characters (registry allows {SUMMARY_MIN} to {SUMMARY_MAX}).
            </span>
          )}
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

        {showReleaseFields && (
          <>
            <div className="wb-field">
              <label htmlFor="mod-dl">Release download URL</label>
              <input
                id="mod-dl"
                type="url"
                className="mc-input"
                value={downloadUrl}
                onChange={(e) => setDownloadUrl(e.target.value)}
                placeholder="https://github.com/you/vein/releases/download/v0.0.1/vein-0.0.1.marrow"
              />
              {validInfo && !hasUrl && (
                <span className="wb-hint" style={{ color: "var(--mc-warn)" }}>
                  Required. Paste the release download URL to include v{version.trim() || "0.0.1"}.
                </span>
              )}
              {hasUrl && !hasValidUrl && (
                <span className="wb-hint" style={{ color: "var(--mc-warn)" }}>
                  Use an HTTPS release URL on github.com, codeberg.org, or gitlab.com.
                </span>
              )}
            </div>

            <div className="wb-field">
              <label htmlFor="mod-notes">Release notes (optional)</label>
              <textarea
                id="mod-notes"
                className="mc-input mc-textarea"
                rows={2}
                value={notes}
                onChange={(e) => setNotes(e.target.value)}
                placeholder="What is new in this release."
              />
            </div>
          </>
        )}

        <div>
          <button type="button" className="mc-link-btn" onClick={() => setMoreOpen((o) => !o)}>
            {moreOpen ? "- Less options" : "+ More options (ID, version, Minecraft, license, screenshot)"}
          </button>
        </div>

        {moreOpen && (
          <div className="wb-fields">
            <div className="wb-row-3">
              <div className="wb-field">
                <label htmlFor="mod-id">Mod ID</label>
                <input
                  id="mod-id"
                  className="mc-input"
                  value={idTouched ? idInput : id}
                  onChange={(e) => {
                    setIdInput(e.target.value);
                    setIdTouched(true);
                  }}
                  placeholder="vein"
                  maxLength={63}
                />
                {idInvalid && (
                  <span className="wb-hint" style={{ color: "var(--mc-warn)" }}>
                    Use 2 to 63 lowercase letters, digits, or hyphens, starting with a letter.
                  </span>
                )}
              </div>
              <div className="wb-field">
                <label htmlFor="mod-ver">Version</label>
                <input id="mod-ver" className="mc-input" value={version} onChange={(e) => setVersion(e.target.value)} />
              </div>
              <div className="wb-field">
                <label htmlFor="mod-mc">Minecraft</label>
                <input id="mod-mc" className="mc-input" value={mc} onChange={(e) => setMc(e.target.value)} />
              </div>
            </div>
            <div className="wb-row-2">
              <div className="wb-field">
                <div className="wb-label-row">
                  <label htmlFor="mod-lic">License</label>
                  <Link href="/docs/sharing-and-kits/#licenses" className="mc-link-btn" style={{ padding: 0 }}>
                    Allowed IDs
                  </Link>
                </div>
                <input
                  id="mod-lic"
                  className="mc-input"
                  list="mod-lic-options"
                  value={license}
                  onChange={(e) => setLicense(e.target.value)}
                  placeholder="MIT"
                  aria-invalid={licenseWarning ? true : undefined}
                  aria-describedby="mod-lic-hint"
                />
                <datalist id="mod-lic-options">
                  {ALLOWED_LICENSES.map((spdx) => (
                    <option key={spdx} value={spdx} />
                  ))}
                </datalist>
                {licenseWarning ? (
                  <span id="mod-lic-hint" className="wb-hint" style={{ color: "var(--mc-warn)" }}>
                    {licenseWarning}
                  </span>
                ) : (
                  <span id="mod-lic-hint" className="wb-hint">
                    Exact SPDX ID (permissive, copyleft, or community-only{" "}
                    <span style={{ whiteSpace: "nowrap" }}>CC-BY-NC-SA-4.0</span>). Use{" "}
                    <span style={{ whiteSpace: "nowrap" }}>-only</span> or{" "}
                    <span style={{ whiteSpace: "nowrap" }}>-or-later</span> for LGPL-3.0 and GPL-3.0.
                  </span>
                )}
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
            {!showReleaseFields && (
              <div className="wb-field">
                <label htmlFor="mod-notes">Release notes (optional)</label>
                <textarea
                  id="mod-notes"
                  className="mc-input mc-textarea"
                  rows={2}
                  value={notes}
                  onChange={(e) => setNotes(e.target.value)}
                  placeholder="What is new in this release."
                />
                <span className="wb-hint">Included in the release entry after you drop a .marrow file and add its URL.</span>
              </div>
            )}
          </div>
        )}

        {!moreOpen && licenseWarning && (
          <div className="wb-notice" data-tone="warn" role="status">
            <div className="wb-label-row">
              <span className="wb-notice-title">Unsupported license</span>
              <button type="button" className="mc-link-btn" onClick={() => setMoreOpen(true)}>
                Edit license
              </button>
            </div>
            <p className="wb-hint" style={{ margin: 0 }}>
              {licenseWarning}
            </p>
          </div>
        )}

        {mismatches.length > 0 && (
          <div className="wb-notice" data-tone="warn" role="status">
            <div className="wb-label-row">
              <span className="wb-notice-title">Differs from marrow.blood</span>
              <button type="button" className="mc-link-btn" onClick={resetToManifest}>
                Reset to manifest
              </button>
            </div>
            <ul>
              {mismatches.map((msg) => (
                <li key={msg}>{msg}</li>
              ))}
            </ul>
            <p className="wb-hint" style={{ margin: 0 }}>
              Registry checks reject entries whose ID, version, side, or Minecraft version disagree with marrow.blood.
            </p>
          </div>
        )}
      </div>

      <div className="wb-actions">
        <div className="wb-actions-left">
          {submitBlock ? (
            <button type="button" className="mc-btn mc-btn-primary" disabled title={submitBlock.hint}>
              {submitBlock.label}
            </button>
          ) : (
            <a href={prUrl} target="_blank" rel="noopener noreferrer" className="mc-btn mc-btn-primary">
              Open PR on GitHub
            </a>
          )}
          <button
            type="button"
            className="mc-btn mc-btn-icon"
            onClick={copyJson}
            disabled={!hasFirstVersion}
            aria-label="Copy JSON"
            title={submitBlock ? submitBlock.hint : copied ? "Copied" : "Copy JSON"}
          >
            {copied ? <PxCheck size={12} /> : <PxCopy size={13} />}
          </button>
        </div>
        <button type="button" className="mc-link-btn" onClick={() => setShowJson((s) => !s)}>
          {showJson ? "Hide JSON" : filename}
        </button>
      </div>

      {submitBlock && !readingFile && (
        <p className="wb-hint" role="status" style={{ margin: 0 }}>
          {submitBlock.hint}
        </p>
      )}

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
            maxLength={SUMMARY_MAX}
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
                    {mod.cover ? <img src={mediaMiniThumb(mod.cover.src)} alt="" width={240} height={135} loading="lazy" fetchPriority="low" decoding="async" /> : <PxBook size={20} />}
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
  key: LookCoreNumericKey;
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

const TONEMAPS = LOOK_TONEMAPS;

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
          Tonemap: {LOOK_TONEMAP_LABELS[look.tonemap]}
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
            maxLength={SUMMARY_MAX}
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