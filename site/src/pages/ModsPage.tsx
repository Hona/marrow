import { Fragment, useEffect, useMemo, useState, type CSSProperties } from "react";
import {
  CATALOG_MC_VERSIONS,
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
} from "../data/catalogData";
import { DetailStageVideo } from "../components/DetailStageVideo";
import { IconGitHub } from "../components/Icons";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { PxBook, PxCheck, PxCopy, PxPlay, PxSearch } from "../components/PixelIcons";
import {
  buildModFilterSearch,
  filterMods,
  formatCardMcVersions,
  hasActiveModFilters,
  parseModFilterParams,
  toggleCategory,
  toggleMcVersion,
  type ModFilterState,
} from "../lib/modFilters";
import { Link, useRoute } from "../lib/router";
import { NotFoundPage } from "./NotFoundPage";

export function ModCard({
  mod,
  href,
  eager,
  priority,
}: {
  mod: Pick<CatalogMod, "id" | "name" | "summary" | "cover"> &
    Partial<Pick<CatalogMod, "categoryLabels" | "mcVersions">>;
  href?: string;
  eager?: boolean;
  priority?: boolean;
}) {
  const labels = mod.categoryLabels ?? [];
  const mcBadge = mod.mcVersions ? formatCardMcVersions(mod.mcVersions) : null;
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
        {(labels.length > 0 || mcBadge) && (
          <div className="mod-card-meta">
            {labels.length > 0 && (
              <div className="mod-card-tags">
                {labels.map((label) => (
                  <span key={label} className="mod-card-tag">
                    {label}
                  </span>
                ))}
              </div>
            )}
            {mcBadge && (
              <span className="mod-card-mc tnum" title={mcBadge.title}>
                {mcBadge.label}
              </span>
            )}
          </div>
        )}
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
  const { path, navigate } = useRoute();
  const qIdx = path.indexOf("?");
  const routeSearch = qIdx >= 0 ? path.slice(qIdx) : "";

  const [filters, setFilters] = useState<ModFilterState>(() =>
    parseModFilterParams(routeSearch, CATALOG_MC_VERSIONS)
  );

  useEffect(() => {
    const parsed = parseModFilterParams(routeSearch, CATALOG_MC_VERSIONS);
    setFilters((prev) => {
      const sameQuery = prev.query.trim() === parsed.query.trim();
      const sameCats =
        prev.categories.length === parsed.categories.length &&
        prev.categories.every((c, i) => c === parsed.categories[i]);
      const sameMc =
        prev.mcVersions.length === parsed.mcVersions.length &&
        prev.mcVersions.every((v, i) => v === parsed.mcVersions[i]);
      if (sameQuery && sameCats && sameMc) return prev;
      return {
        query: sameQuery ? prev.query : parsed.query,
        categories: parsed.categories,
        mcVersions: parsed.mcVersions,
      };
    });
  }, [routeSearch]);

  const applyFilters = (next: ModFilterState) => {
    setFilters(next);
    navigate(`/mods/${buildModFilterSearch(next)}`, { replace: true, preserveScroll: true });
  };

  const clearAll = () => {
    applyFilters({ query: "", categories: [], mcVersions: [] });
  };

  const filtered = useMemo(() => filterMods(CATALOG_MODS, filters), [filters]);
  const isFiltered = hasActiveModFilters(filters);
  const hasTagFilters = filters.categories.length > 0 || filters.mcVersions.length > 0;
  const trimmedQuery = filters.query.trim();

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <div className="cat-head">
          <div>
            <h1 className="cat-title">Mods</h1>
            <p className="cat-sub">
              Minecraft {CATALOG_MC_VERSIONS.join(", ")}. Shared across every pack.
            </p>
          </div>
          <Link href="/submit/" className="mc-btn mc-btn-sm">
            Submit
          </Link>
        </div>

        <div className="mc-panel cat-frame">
          <div className="cat-frame-bar">
            <label className="cat-search">
              <PxSearch size={12} />
              <input
                type="search"
                className="mc-input"
                value={filters.query}
                onChange={(e) => applyFilters({ ...filters, query: e.target.value })}
                placeholder="Search mods..."
                aria-label="Search mods"
              />
            </label>
            <div className="cat-frame-status">
              {isFiltered && (
                <>
                  <button type="button" className="mc-link-btn cat-clear-btn" onClick={clearAll}>
                    Clear
                  </button>
                  <span className="cat-status-sep" aria-hidden="true" />
                </>
              )}
              <span className="cat-count tnum" aria-live="polite">
                {isFiltered
                  ? `${filtered.length} of ${CATALOG_MODS.length} ${CATALOG_MODS.length === 1 ? "mod" : "mods"}`
                  : `${filtered.length} ${filtered.length === 1 ? "mod" : "mods"}`}
              </span>
            </div>
          </div>

          <div className="cat-filters">
            <div className="cat-tag-group" role="group" aria-label="Filter by category">
              <button
                type="button"
                className="mc-tag-btn"
                aria-pressed={filters.categories.length === 0}
                onClick={() => applyFilters({ ...filters, categories: [] })}
              >
                All
              </button>
              {MOD_CATEGORIES.map((id) => (
                <button
                  key={id}
                  type="button"
                  className="mc-tag-btn"
                  aria-pressed={filters.categories.includes(id)}
                  onClick={() =>
                    applyFilters({ ...filters, categories: toggleCategory(filters.categories, id) })
                  }
                >
                  {MOD_CATEGORY_LABELS[id]}
                </button>
              ))}
            </div>

            <div className="cat-tag-group cat-mc-group" role="group" aria-label="Filter by Minecraft version">
              <span className="cat-filter-label" aria-hidden="true">
                MC
              </span>
              {CATALOG_MC_VERSIONS.map((ver) => (
                <button
                  key={ver}
                  type="button"
                  className="mc-tag-btn tnum"
                  aria-pressed={filters.mcVersions.includes(ver)}
                  onClick={() =>
                    applyFilters({ ...filters, mcVersions: toggleMcVersion(filters.mcVersions, ver) })
                  }
                >
                  {ver}
                </button>
              ))}
            </div>
          </div>

          {filtered.length === 0 ? (
            <div className="mc-well cat-empty">
              <p style={{ margin: 0 }}>
                {trimmedQuery ? (
                  hasTagFilters ? (
                    <>No mods match &ldquo;{trimmedQuery}&rdquo; with the selected tags.</>
                  ) : (
                    <>No mods match &ldquo;{trimmedQuery}&rdquo;.</>
                  )
                ) : hasTagFilters ? (
                  "No mods match the selected tags."
                ) : (
                  "No mods yet."
                )}
              </p>
              {isFiltered && (
                <button type="button" className="mc-btn mc-btn-sm" onClick={clearAll}>
                  Clear
                </button>
              )}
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
              {mod.categories.includes("library") && <span className="mc-tag">Library</span>}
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
                <dd className="tnum">
                  {mod.mcVersions.map((ver, idx) => (
                    <Fragment key={ver}>
                      {idx > 0 && ", "}
                      <Link href={`/mods/?mc=${encodeURIComponent(ver)}`}>{ver}</Link>
                    </Fragment>
                  ))}
                </dd>
                <dt>{mod.categories.length > 1 ? "Categories" : "Category"}</dt>
                <dd>
                  {mod.categories.map((cat, idx) => (
                    <Fragment key={cat}>
                      {idx > 0 && ", "}
                      <Link href={`/mods/?cat=${encodeURIComponent(cat)}`}>{MOD_CATEGORY_LABELS[cat]}</Link>
                    </Fragment>
                  ))}
                </dd>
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