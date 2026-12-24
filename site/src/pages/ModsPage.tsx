import { useEffect, useMemo, useState, type CSSProperties } from "react";
import {
  CATALOG_MC_VERSION,
  CATALOG_MODS,
  CATALOG_PACKS,
  MOD_BY_ID,
  type CatalogMod,
  type ModCategory,
} from "../data/catalogData";
import { IconCheck, IconChevron, IconCopy, IconPlay, IconSearch } from "../components/Icons";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { Link } from "../lib/router";
import { NotFoundPage } from "./NotFoundPage";

const FILTERS: readonly { id: "all" | ModCategory; label: string }[] = [
  { id: "all", label: "All" },
  { id: "tech", label: "Tech" },
  { id: "visuals", label: "Visuals" },
  { id: "utility", label: "Utility" },
  { id: "library", label: "Libraries" },
];

export function ModCard({
  mod,
  installed,
  href,
}: {
  mod: Pick<CatalogMod, "id" | "name" | "summary" | "categoryLabel" | "cover">;
  installed?: boolean;
  href?: string;
}) {
  const inner = (
    <>
      <div className="mod-card-media">
        {mod.cover ? (
          <img
            src={mod.cover.src}
            alt={mod.cover.alt}
            loading="lazy"
            style={
              {
                objectPosition: mod.cover.focus ?? "50% 50%",
                "--card-zoom": String(mod.cover.zoom ?? 1),
              } as CSSProperties
            }
          />
        ) : (
          <div className="mod-card-blank">
            <span className="mod-card-blank-mark">{mod.name || "Untitled"}</span>
            <span className="mod-card-blank-sub">{mod.categoryLabel}</span>
          </div>
        )}
      </div>
      <div className="mod-card-body">
        <div className="mod-card-top">
          <h2 className="mod-card-name">{mod.name || "Untitled mod"}</h2>
          <span className="mod-card-meta" data-installed={installed || undefined}>
            {installed ? (
              <>
                <IconCheck size={12} />
                Installed
              </>
            ) : (
              mod.categoryLabel
            )}
          </span>
        </div>
        <p className="mod-card-desc">
          {mod.summary || "Short one-line description of what your mod does."}
        </p>
      </div>
    </>
  );

  if (!href) {
    return <div className="mod-card">{inner}</div>;
  }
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
    <div className="wrap cat-page">
      <div className="cat-head">
        <div>
          <h1 className="cat-title">Mods</h1>
          <p className="cat-sub">
            Built for Minecraft {CATALOG_MC_VERSION}. Downloaded once, shared across every pack.
          </p>
        </div>
        <div className="cat-head-actions">
          <Link href="/submit/" className="btn btn-sm">
            Submit
          </Link>
        </div>
      </div>

      <div className="cat-toolbar">
        <div className="tabs" role="tablist" aria-label="Category">
          {FILTERS.map((f) => (
            <button
              key={f.id}
              type="button"
              role="tab"
              aria-selected={filter === f.id}
              className="tab"
              data-active={filter === f.id || undefined}
              onClick={() => setFilter(f.id)}
            >
              {f.label}
            </button>
          ))}
        </div>

        <label className="cat-search">
          <IconSearch size={14} />
          <input
            type="search"
            className="cat-input"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search mods"
            aria-label="Search mods"
          />
        </label>
      </div>

      {filtered.length === 0 ? (
        <div className="cat-empty">
          <p style={{ margin: 0 }}>No mods match &ldquo;{query}&rdquo;.</p>
          <button
            type="button"
            className="btn btn-sm"
            onClick={() => {
              setQuery("");
              setFilter("all");
            }}
          >
            Clear filters
          </button>
        </div>
      ) : (
        <div className="mod-grid">
          {filtered.map((mod) => (
            <ModCard
              key={mod.id}
              mod={mod}
              href={`/mods/${mod.id}/`}
            />
          ))}
        </div>
      )}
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
      // Ignore clipboard failure in restricted contexts.
    }
  };

  return (
    <div className="wrap cat-page">
      <nav className="cat-crumb" aria-label="Breadcrumb">
        <Link href="/mods/">Mods</Link>
        <IconChevron size={12} />
        <span>{mod.name}</span>
      </nav>

      <div className="detail-head">
        <div className="detail-head-copy">
          <div className="detail-title-row">
            <h1 className="detail-title">{mod.name}</h1>
            {mod.upstream && <span className="tag">Unofficial port</span>}
            {mod.category === "library" && <span className="tag">Library</span>}
          </div>
          <p className="detail-sub">{mod.summary}</p>
          <div className="detail-byline">
            <span>By {mod.author}</span>
            <span aria-hidden="true">&middot;</span>
            <span className="tnum">v{mod.version}</span>
            <span aria-hidden="true">&middot;</span>
            <span>{mod.side}</span>
          </div>
        </div>

        <div className="detail-actions">
          <button
            type="button"
            className="btn btn-primary"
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
            className="btn btn-icon"
            onClick={copyCommand}
            aria-label={`Copy ${cliCommand}`}
            title={copied ? "Copied" : `Copy "${cliCommand}"`}
          >
            {copied ? <IconCheck size={14} /> : <IconCopy size={14} />}
          </button>
        </div>
      </div>

      {activeMedia && (
        <div>
          <div className="detail-stage">
            {activeMedia.videoWebm || activeMedia.videoMp4 ? (
              <video
                key={activeMedia.src}
                poster={activeMedia.src}
                autoPlay
                loop
                muted
                playsInline
                preload="metadata"
                aria-label={activeMedia.alt}
              >
                {activeMedia.videoWebm && <source src={activeMedia.videoWebm} type="video/webm" />}
                {activeMedia.videoMp4 && <source src={activeMedia.videoMp4} type="video/mp4" />}
              </video>
            ) : (
              <img src={activeMedia.src} alt={activeMedia.alt} />
            )}
          </div>
          {activeMedia.caption && <div className="detail-stage-caption">{activeMedia.caption}</div>}
          {mod.gallery.length > 1 && (
            <div className="detail-thumbs" aria-label="Screenshots">
              {mod.gallery.map((item, i) => (
                <button
                  key={item.src}
                  type="button"
                  className="detail-thumb"
                  data-active={i === mediaIdx || undefined}
                  onClick={() => setMediaIdx(i)}
                  aria-label={`View media ${i + 1}: ${item.alt}`}
                >
                  <img src={item.src} alt="" loading="lazy" />
                  {(item.videoWebm || item.videoMp4) && (
                    <span className="detail-thumb-play" aria-hidden="true">
                      <IconPlay size={14} />
                    </span>
                  )}
                </button>
              ))}
            </div>
          )}
        </div>
      )}

      <div className="detail-body">
        <div style={{ minWidth: 0 }}>
          <div className="detail-tabs">
            <div className="tabs" role="tablist">
              <button
                type="button"
                role="tab"
                aria-selected={tab === "overview"}
                className="tab"
                data-active={tab === "overview" || undefined}
                onClick={() => setTab("overview")}
              >
                Overview
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "versions"}
                className="tab"
                data-active={tab === "versions" || undefined}
                onClick={() => setTab("versions")}
              >
                Versions
              </button>
            </div>
          </div>

          {tab === "overview" ? (
            <>
              <div className="detail-prose">
                {mod.overview.map((p, i) => (
                  <p key={i}>{p}</p>
                ))}
                <ul className="detail-list">
                  {mod.highlights.map((h) => (
                    <li key={h}>{h}</li>
                  ))}
                </ul>
              </div>

              {inPacks.length > 0 && (
                <>
                  <h2 className="detail-section-label">Included in</h2>
                  <div className="row-panel">
                    {inPacks.map((pack) => (
                      <Link key={pack.id} href={`/packs/${pack.id}/`} className="mod-row">
                        <div className="mod-row-thumb">
                          <img src={pack.banner.src} alt="" loading="lazy" />
                        </div>
                        <div className="mod-row-copy">
                          <div className="mod-row-name">{pack.name}</div>
                          <div className="mod-row-sub">{pack.summary}</div>
                        </div>
                        <span className="mod-row-end tnum">{pack.modIds.length} mods</span>
                      </Link>
                    ))}
                  </div>
                </>
              )}
            </>
          ) : (
            <div style={{ display: "grid", gap: 12 }}>
              {mod.versions.map((v) => (
                <div key={v.version} className="ver-card">
                  <div className="ver-top">
                    <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                      <strong className="tnum" style={{ fontSize: 14.5 }}>
                        {v.version}
                      </strong>
                      <span className="tag">MC {v.mc}</span>
                      <span style={{ fontSize: 12.5, color: "var(--fg-3)" }}>{v.released}</span>
                    </div>
                    <div style={{ display: "flex", alignItems: "center", gap: 6 }}>
                      <button
                        type="button"
                        className="whisper"
                        onClick={() => setShowParts((s) => !s)}
                      >
                        {showParts ? "Hide files" : "Files"}
                      </button>
                      <a
                        href={v.sourceUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        className="whisper"
                      >
                        GitHub
                      </a>
                    </div>
                  </div>
                  <p className="ver-notes">{v.notes}</p>
                  {showParts && (
                    <div className="ver-parts">
                      {v.parts.map((part) => (
                        <div key={part.label} className="ver-part-row">
                          <span style={{ color: "var(--fg)" }}>{part.label}</span>
                          <span style={{ color: "var(--fg-3)" }}>{part.note}</span>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>

        <aside className="detail-rail">
          <div className="rail-group">
            <h2 className="rail-title">Permissions</h2>
            <div className="rail-safe">
              <span className="cat-dot" data-tone={mod.needsPcAccess ? "warn" : undefined} />
              <span>
                {mod.needsPcAccess ? "Asks for PC access" : "Stays inside Minecraft"}
              </span>
            </div>
            <ul className="rail-perms">
              {mod.permissions.map((perm) => (
                <li key={perm}>{perm}</li>
              ))}
            </ul>
          </div>

          <div className="rail-group">
            <h2 className="rail-title">Details</h2>
            <dl className="rail-dl">
              <dt>Minecraft</dt>
              <dd className="tnum">{mod.mc}</dd>
              <dt>Runs on</dt>
              <dd>{mod.side}</dd>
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
                <a href={mod.repoUrl} target="_blank" rel="noopener noreferrer">
                  GitHub
                </a>
              </dd>
            </dl>
          </div>
        </aside>
      </div>

      {modalTarget && (
        <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />
      )}
    </div>
  );
}