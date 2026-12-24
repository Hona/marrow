import { useEffect, useMemo, useState, type CSSProperties } from "react";
import {
  CATALOG_MC_VERSION,
  CATALOG_MODS,
  CATALOG_PACKS,
  DETAIL_MEDIA_SIZES,
  mediaMiniThumb,
  mediaSrcSet,
  mediaThumb,
  MOD_BY_ID,
  MOD_CATEGORIES,
  MOD_CATEGORY_LABELS,
  type CatalogMod,
  type ModCategory,
} from "../data/catalogData";
import { DetailStageVideo } from "../components/DetailStageVideo";
import { IconGitHub } from "../components/Icons";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { PxBook, PxCheck, PxCopy, PxPlay, PxSearch } from "../components/PixelIcons";
import { Link } from "../lib/router";
import { NotFoundPage } from "./NotFoundPage";

const FILTERS: readonly { id: "all" | ModCategory; label: string }[] = [
  { id: "all", label: "All" },
  ...MOD_CATEGORIES.map((id) => ({
    id,
    label: id === "library" ? "Libraries" : MOD_CATEGORY_LABELS[id],
  })),
];

export function ModCard({
  mod,
  href,
  eager,
  priority,
}: {
  mod: Pick<CatalogMod, "id" | "name" | "summary" | "cover">;
  href?: string;
  eager?: boolean;
  priority?: boolean;
}) {
  const inner = (
    <>
      <div className="mod-card-slot">
        {mod.cover ? (
          <img
            src={mediaThumb(mod.cover.src)}
            srcSet={mediaSrcSet(mod.cover.src)}
            sizes="(min-width: 1001px) 240px, (min-width: 501px) 44vw, calc(100vw - 80px)"
            alt={mod.cover.alt}
            width={640}
            height={360}
            loading={eager ? "eager" : "lazy"}
            fetchPriority={priority ? "high" : "low"}
            decoding={eager ? "sync" : "async"}
            style={
              {
                objectPosition: mod.cover.focus ?? "50% 50%",
                "--card-origin": mod.cover.focus ?? "50% 50%",
                "--card-zoom": String(mod.cover.zoom ?? 1),
              } as CSSProperties
            }
          />
        ) : (
          <div className="mod-card-blank">
            <PxBook size={64} />
          </div>
        )}
      </div>
      <div className="mod-card-body">
        <h2 className="mod-card-name">{mod.name || "Untitled"}</h2>
        <p className="mod-card-desc">{mod.summary}</p>
      </div>
    </>
  );

  if (!href) return <div className="mod-card">{inner}</div>;
  return (
    <Link href={href} className="mod-card">
      {inner}
    </Link>
  );
}

export function ModsPage({ slug }: { slug?: string }) {
  if (slug) {
    const mod = MOD_BY_ID[slug];
    if (!mod) return <NotFoundPage />;
    return <ModDetail key={mod.id} mod={mod} />;
  }
  return <ModsCatalog />;
}

function ModsCatalog() {
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<"all" | ModCategory>("all");

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return CATALOG_MODS.filter((m) => {
      if (filter !== "all" && m.category !== filter) return false;
      if (!q) return true;
      return (
        m.name.toLowerCase().includes(q) ||
        m.summary.toLowerCase().includes(q) ||
        m.categoryLabel.toLowerCase().includes(q)
      );
    });
  }, [query, filter]);

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <div className="cat-head">
          <div>
            <h1 className="cat-title">Mods</h1>
            <p className="cat-sub">Minecraft {CATALOG_MC_VERSION}. Shared across every pack.</p>
          </div>
          <Link href="/submit/" className="mc-btn mc-btn-sm">
            Submit
          </Link>
        </div>

        <div className="mc-tabs" role="tablist" aria-label="Category">
          {FILTERS.map((f) => (
            <button
              key={f.id}
              type="button"
              role="tab"
              aria-selected={filter === f.id}
              className="mc-tab"
              data-active={filter === f.id || undefined}
              onClick={() => setFilter(f.id)}
            >
              {f.label}
            </button>
          ))}
        </div>

        <div className="mc-panel cat-frame">
          <div className="cat-frame-bar">
            <label className="cat-search">
              <PxSearch size={12} />
              <input
                type="search"
                className="mc-input"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Search mods..."
                aria-label="Search mods"
              />
            </label>
            <span className="cat-count">
              {filtered.length} {filtered.length === 1 ? "mod" : "mods"}
            </span>
          </div>

          {filtered.length === 0 ? (
            <div className="mc-well cat-empty">
              <p style={{ margin: 0 }}>
                {query.trim()
                  ? <>No mods match &ldquo;{query}&rdquo;.</>
                  : filter !== "all"
                    ? `No ${MOD_CATEGORY_LABELS[filter].toLowerCase()} mods yet.`
                    : "No mods yet."}
              </p>
              <button
                type="button"
                className="mc-btn mc-btn-sm"
                onClick={() => {
                  setQuery("");
                  setFilter("all");
                }}
              >
                Clear
              </button>
            </div>
          ) : (
            <div className="mod-grid">
              {filtered.map((mod, i) => (
                <ModCard key={mod.id} mod={mod} href={`/mods/${mod.id}/`} eager={i === 0} priority={i === 0} />
              ))}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

function ModDetail({ mod }: { mod: CatalogMod }) {
  const [mediaIdx, setMediaIdx] = useState(0);
  const [tab, setTab] = useState<"overview" | "versions">("overview");
  const [showParts, setShowParts] = useState(false);
  const [copied, setCopied] = useState(false);
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);

  useEffect(() => {
    setMediaIdx(0);
    setTab("overview");
  }, [mod.id]);

  const activeMedia = mod.gallery[mediaIdx] ?? mod.cover;
  const inPacks = CATALOG_PACKS.filter((p) => p.modIds.includes(mod.id));
  const cliCommand = `marrow add ${mod.id}`;

  const copyCommand = async () => {
    try {
      await navigator.clipboard.writeText(cliCommand);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1600);
    } catch {
      // Ignore clipboard failure.
    }
  };

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <Link href="/mods/" className="cat-crumb">
          &lt; Mods
        </Link>

        <div className="detail-head">
          <div className="detail-head-copy">
            <div className="detail-title-row">
              <h1 className="detail-title">{mod.name}</h1>
              {mod.upstream && <span className="mc-tag">Unofficial port</span>}
              {mod.category === "library" && <span className="mc-tag">Library</span>}
            </div>
            <p className="detail-sub">{mod.summary}</p>
          </div>

          <div className="detail-actions">
            <button
              type="button"
              className="mc-btn mc-btn-primary"
              onClick={() =>
                setModalTarget({
                  kind: "mod",
                  id: mod.id,
                  name: mod.name,
                  modIds: [mod.id],
                  cliCommand,
                  deepLink: `marrow://install/mod/${mod.id}`,
                })
              }
            >
              Install
            </button>
            <button
              type="button"
              className="mc-btn mc-btn-icon"
              onClick={copyCommand}
              aria-label={`Copy ${cliCommand}`}
              title={copied ? "Copied" : `Copy "${cliCommand}"`}
            >
              {copied ? <PxCheck size={12} /> : <PxCopy size={14} />}
            </button>
          </div>
        </div>

        {activeMedia && (
          <div className="mc-panel detail-media-panel">
            <div className="detail-stage">
              {activeMedia.videoWebm || activeMedia.videoMp4 ? (
                <DetailStageVideo
                  key={activeMedia.src}
                  poster={activeMedia.src}
                  alt={activeMedia.alt}
                  videoWebm={activeMedia.videoWebm}
                  videoMp4={activeMedia.videoMp4}
                  priority={mediaIdx === 0}
                />
              ) : (
                <img
                  src={mediaThumb(activeMedia.src)}
                  srcSet={mediaSrcSet(activeMedia.src)}
                  sizes={DETAIL_MEDIA_SIZES}
                  alt={activeMedia.alt}
                  width={1280}
                  height={720}
                  loading="eager"
                  decoding="sync"
                  fetchPriority="high"
                />
              )}
            </div>
            {(mod.gallery.length > 1 || activeMedia.caption) && (
              <div className="detail-media-bar">
                {mod.gallery.length > 1 && (
                  <div className="detail-thumbs" role="group" aria-label="Screenshots">
                    {mod.gallery.map((item, i) => (
                      <button
                        key={item.src}
                        type="button"
                        className="detail-thumb"
                        data-active={i === mediaIdx || undefined}
                        onClick={() => setMediaIdx(i)}
                        aria-label={`View ${i + 1}: ${item.alt}`}
                      >
                        <img src={mediaMiniThumb(item.src)} alt="" width={240} height={135} loading="lazy" fetchPriority="low" decoding="async" />
                        {(item.videoWebm || item.videoMp4) && (
                          <span className="detail-thumb-play" aria-hidden="true">
                            <PxPlay size={12} />
                          </span>
                        )}
                      </button>
                    ))}
                  </div>
                )}
                {activeMedia.caption && <span className="detail-caption">{activeMedia.caption}</span>}
              </div>
            )}
          </div>
        )}

        <div className="detail-body">
          <div style={{ minWidth: 0 }}>
            <div className="mc-tabs" role="tablist">
              <button
                type="button"
                role="tab"
                aria-selected={tab === "overview"}
                className="mc-tab"
                data-active={tab === "overview" || undefined}
                onClick={() => setTab("overview")}
              >
                Overview
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "versions"}
                className="mc-tab"
                data-active={tab === "versions" || undefined}
                onClick={() => setTab("versions")}
              >
                Versions
              </button>
            </div>

            <div className="mc-panel detail-main-panel">
              {tab === "overview" ? (
                <>
                  <div className="detail-prose">
                    {mod.overview.map((p, i) => (
                      <p key={i}>{p}</p>
                    ))}
                    {mod.highlights.length > 0 && (
                      <ul className="detail-list">
                        {mod.highlights.map((h) => (
                          <li key={h}>{h}</li>
                        ))}
                      </ul>
                    )}
                  </div>

                  {inPacks.length > 0 && (
                    <>
                      <h2 className="mc-sec-label">In packs</h2>
                      <div className="mc-well">
                        {inPacks.map((pack) => (
                          <Link key={pack.id} href={`/packs/${pack.id}/`} className="mc-row">
                            <div className="mc-row-thumb">
                              <img src={mediaMiniThumb(pack.banner.src)} alt="" width={240} height={135} loading="lazy" fetchPriority="low" decoding="async" />
                            </div>
                            <div className="mc-row-copy">
                              <div className="mc-row-name">{pack.name}</div>
                              <div className="mc-row-sub">{pack.summary}</div>
                            </div>
                            <span className="mc-row-end">{pack.modIds.length} mods</span>
                          </Link>
                        ))}
                      </div>
                    </>
                  )}
                </>
              ) : (
                <div className="mc-well">
                  {mod.versions.map((v) => (
                    <div key={v.version} className="ver-row">
                      <div className="ver-top">
                        <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                          <span className="ver-num">v{v.version}</span>
                          <span className="mc-tag">MC {v.mc}</span>
                          <span style={{ fontSize: 12, color: "var(--mc-ink-3)" }}>{v.released}</span>
                        </div>
                        <div style={{ display: "flex", alignItems: "center", gap: 12 }}>
                          <button
                            type="button"
                            className="mc-link-btn"
                            onClick={() => setShowParts((s) => !s)}
                          >
                            {showParts ? "Hide files" : "Files"}
                          </button>
                          <a href={v.sourceUrl} target="_blank" rel="noopener noreferrer" className="mc-link-btn">
                            <IconGitHub size={12} />
                            <span>GitHub</span>
                          </a>
                        </div>
                      </div>
                      {v.notes && <p className="ver-notes">{v.notes}</p>}
                      {showParts && (
                        <div className="ver-parts">
                          {v.parts.map((part, idx) => (
                            <div key={`${part.label}-${idx}`} className="ver-part-row">
                              <span style={{ color: "var(--mc-ink)" }}>{part.label}</span>
                              <span style={{ color: "var(--mc-ink-3)" }}>{part.note}</span>
                            </div>
                          ))}
                        </div>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </div>
          </div>

          <aside className="mc-panel detail-rail has-tabs-offset">
            <div className="rail-block">
              <h2 className="rail-title">Permissions</h2>
              <div className="rail-safe">
                <span className="mc-dot" data-tone={mod.needsPcAccess ? "warn" : undefined} />
                <span>{mod.needsPcAccess ? "Asks for PC access" : "Stays inside Minecraft"}</span>
              </div>
              <ul className="rail-perms">
                {mod.permissions.map((perm) => (
                  <li key={perm}>{perm}</li>
                ))}
              </ul>
            </div>

            <div className="rail-block">
              <h2 className="rail-title">Details</h2>
              <dl className="rail-dl">
                <dt>Version</dt>
                <dd className="tnum">{mod.version}</dd>
                <dt>Minecraft</dt>
                <dd className="tnum">{mod.mc}</dd>
                <dt>Category</dt>
                <dd>{mod.categoryLabel}</dd>
                <dt>Runs on</dt>
                <dd>{mod.side}</dd>
                <dt>Author</dt>
                <dd>{mod.author}</dd>
                <dt>License</dt>
                <dd>{mod.license}</dd>
                {mod.upstream && (
                  <>
                    <dt>Original</dt>
                    <dd>
                      <a href={mod.upstream.url} target="_blank" rel="noopener noreferrer">
                        {mod.upstream.repo}
                      </a>
                    </dd>
                  </>
                )}
                <dt>Source</dt>
                <dd>
                  <a href={mod.repoUrl} target="_blank" rel="noopener noreferrer" className="rail-icon-link">
                    <IconGitHub size={13} />
                    <span>GitHub</span>
                  </a>
                </dd>
              </dl>
            </div>
          </aside>
        </div>

        {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
      </div>
    </div>
  );
}