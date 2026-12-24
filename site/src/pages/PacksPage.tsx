import { useMemo, useState } from "react";
import {
  CATALOG_MC_VERSION,
  CATALOG_PACKS,
  MOD_BY_ID,
  PACK_BANNERS,
  PACK_BY_ID,
  SHADER_BY_ID,
  type CatalogPack,
} from "../data/catalogData";
import { IconCheck, IconChevron, IconCopy } from "../components/Icons";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { Link, useRoute } from "../lib/router";
import { NotFoundPage } from "./NotFoundPage";

export function PacksPage({ slug }: { slug?: string }) {
  const { path } = useRoute();

  if (slug === "shared") {
    return <SharedPackView fullPath={path} />;
  }
  if (slug) {
    const pack = PACK_BY_ID[slug];
    if (!pack) return <NotFoundPage />;
    return <PackDetail key={pack.id} pack={pack} />;
  }
  return <PacksCatalog />;
}

function SharedPackView({ fullPath }: { fullPath: string }) {
  const pack = useMemo<CatalogPack>(() => {
    const qIdx = fullPath.indexOf("?");
    const params = new URLSearchParams(qIdx >= 0 ? fullPath.slice(qIdx + 1) : "");
    const name = (params.get("name") ?? "").trim().slice(0, 60) || "Shared Pack";
    const summary =
      (params.get("desc") ?? "").trim().slice(0, 140) ||
      "A custom pack shared by link. No registry PR needed.";
    const bannerIdx = Number(params.get("banner") ?? "0");
    const banner = PACK_BANNERS[Number.isInteger(bannerIdx) && PACK_BANNERS[bannerIdx] ? bannerIdx : 0];
    const rawMods = (params.get("mods") ?? "")
      .split(",")
      .map((s) => s.trim())
      .filter((id) => id in MOD_BY_ID);
    const modIds = Array.from(new Set(rawMods));
    return {
      id: "shared",
      name,
      summary,
      author: "Shared link",
      official: false,
      version: "custom",
      mc: CATALOG_MC_VERSION,
      banner,
      modIds: modIds.length > 0 ? modIds : ["vessel", "jei"],
      recommendedShader: params.get("shader") && params.get("shader")! in SHADER_BY_ID ? params.get("shader")! : undefined,
      overview: [
        "Someone shared this pack directly with you. Clicking Play downloads only the mods you do not already have on your PC.",
      ],
    };
  }, [fullPath]);

  return <PackDetail pack={pack} isShared />;
}

function PacksCatalog() {
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);

  return (
    <div className="wrap cat-page">
      <div className="cat-head">
        <div>
          <h1 className="cat-title">Packs</h1>
          <p className="cat-sub">
            Minecraft {CATALOG_MC_VERSION}. Shared mods are never downloaded twice.
          </p>
        </div>
        <div className="cat-head-actions">
          <Link href="/submit/?type=pack" className="btn btn-sm">
            New pack
          </Link>
        </div>
      </div>

      <div className="pack-grid">
        {CATALOG_PACKS.map((pack) => (
            <article key={pack.id} className="pack-card">
              <Link href={`/packs/${pack.id}/`} className="pack-card-banner">
                <img
                  src={pack.banner.src}
                  alt={pack.banner.alt}
                  loading="lazy"
                  style={{
                    objectPosition: pack.banner.focus ?? "50% 50%",
                    ["--card-zoom" as string]: String(pack.banner.zoom ?? 1),
                  }}
                />
                <div className="pack-card-scrim" />
                <div className="pack-card-overlay">
                  <h2 className="pack-card-name">{pack.name}</h2>
                  <p className="pack-card-desc">{pack.summary}</p>
                </div>
              </Link>
              <div className="pack-card-foot">
                <span className="tnum">{pack.modIds.length} mods</span>
                <button
                  type="button"
                  className="btn btn-sm btn-primary"
                  onClick={() =>
                    setModalTarget({
                      kind: "pack",
                      id: pack.id,
                      name: pack.name,
                      modIds: pack.modIds,
                      cliCommand: `marrow play ${pack.id}`,
                      deepLink: `marrow://install/pack/${pack.id}`,
                    })
                  }
                >
                  Play
                </button>
              </div>
            </article>
        ))}
      </div>

      {modalTarget && (
        <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />
      )}
    </div>
  );
}

function PackDetail({ pack, isShared = false }: { pack: CatalogPack; isShared?: boolean }) {
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);
  const [copied, setCopied] = useState(false);

  const mods = pack.modIds.map((id) => MOD_BY_ID[id]).filter(Boolean);
  const anyPcAccess = mods.some((m) => m.needsPcAccess);

  const copyShare = async () => {
    if (typeof window === "undefined") return;
    try {
      await navigator.clipboard.writeText(window.location.href);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1600);
    } catch {
      // Ignore clipboard failure in restricted contexts.
    }
  };

  return (
    <div className="wrap cat-page">
      <nav className="cat-crumb" aria-label="Breadcrumb">
        <Link href="/packs/">Packs</Link>
        <IconChevron size={12} />
        <span>{pack.name}</span>
      </nav>

      <div className="detail-head">
        <div className="detail-head-copy">
          <div className="detail-title-row">
            <h1 className="detail-title">{pack.name}</h1>
            {isShared && <span className="tag">Shared link</span>}
          </div>
          <p className="detail-sub">{pack.summary}</p>
          <div className="detail-byline tnum">
            <span>{isShared ? "Private share" : `By ${pack.author}`}</span>
            <span aria-hidden="true">&middot;</span>
            <span>{mods.length} mods</span>
          </div>
        </div>

        <div className="detail-actions">
          <button
            type="button"
            className="btn btn-primary"
            onClick={() =>
              setModalTarget({
                kind: "pack",
                id: pack.id,
                name: pack.name,
                modIds: pack.modIds,
                cliCommand: isShared ? `marrow add ${pack.modIds.join(" ")}` : `marrow play ${pack.id}`,
                deepLink: isShared
                  ? `marrow://install/shared?name=${encodeURIComponent(pack.name)}&mods=${encodeURIComponent(pack.modIds.join(","))}`
                  : `marrow://install/pack/${pack.id}`,
              })
            }
          >
            Play
          </button>
          <button
            type="button"
            className="btn btn-icon"
            onClick={copyShare}
            aria-label="Copy share link"
            title={copied ? "Link copied" : "Copy share link"}
          >
            {copied ? <IconCheck size={14} /> : <IconCopy size={14} />}
          </button>
        </div>
      </div>

      <div className="detail-stage" style={{ aspectRatio: "21 / 9" }}>
        {pack.banner.videoWebm || pack.banner.videoMp4 ? (
          <video
            key={pack.banner.src}
            poster={pack.banner.src}
            autoPlay
            loop
            muted
            playsInline
            preload="metadata"
            aria-label={pack.banner.alt}
          >
            {pack.banner.videoWebm && <source src={pack.banner.videoWebm} type="video/webm" />}
            {pack.banner.videoMp4 && <source src={pack.banner.videoMp4} type="video/mp4" />}
          </video>
        ) : (
          <img src={pack.banner.src} alt={pack.banner.alt} />
        )}
      </div>

      <div className="detail-body">
        <div style={{ minWidth: 0 }}>
          <div className="detail-prose">
            {pack.overview.map((p, i) => (
              <p key={i}>{p}</p>
            ))}
          </div>

          <h2 className="detail-section-label">Mods ({mods.length})</h2>
          <div className="row-panel">
            {mods.map((mod) => (
              <Link key={mod.id} href={`/mods/${mod.id}/`} className="mod-row">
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
                <span className="mod-row-end tnum">v{mod.version}</span>
              </Link>
            ))}
          </div>
        </div>

        <aside className="detail-rail">
          <div className="rail-group">
            <h2 className="rail-title">Permissions</h2>
            <div className="rail-safe">
              <span className="cat-dot" data-tone={anyPcAccess ? "warn" : undefined} />
              <span>
                {anyPcAccess
                  ? "Includes a mod that asks for PC access"
                  : `All ${mods.length} mods stay inside Minecraft`}
              </span>
            </div>
            <p style={{ margin: 0, fontSize: 13, color: "var(--fg-2)" }}>
              No mod in this pack can read your files, open raw network connections, or run programs on your PC.
            </p>
          </div>

          <div className="rail-group">
            <h2 className="rail-title">Details</h2>
            <dl className="rail-dl">
              <dt>Minecraft</dt>
              <dd className="tnum">{pack.mc}</dd>
              <dt>Version</dt>
              <dd className="tnum">{pack.version}</dd>
              <dt>Mods</dt>
              <dd className="tnum">{mods.length}</dd>
              {pack.recommendedShader && SHADER_BY_ID[pack.recommendedShader] && (
                <>
                  <dt>Shader</dt>
                  <dd>
                    <Link href={`/shaders/${pack.recommendedShader}/`}>
                      {SHADER_BY_ID[pack.recommendedShader].name}
                    </Link>{" "}
                    <span style={{ color: "var(--fg-3)" }}>(optional)</span>
                  </dd>
                </>
              )}
            </dl>
          </div>

          <div className="rail-group">
            <Link
              href={
                isShared
                  ? `/submit/?type=pack&mods=${encodeURIComponent(pack.modIds.join(","))}`
                  : `/submit/?type=pack&from=${encodeURIComponent(pack.id)}`
              }
              className="btn btn-sm"
              style={{ width: "100%" }}
            >
              Remix this pack
            </Link>
          </div>
        </aside>
      </div>

      {modalTarget && (
        <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />
      )}
    </div>
  );
}