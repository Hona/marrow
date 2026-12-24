import { useMemo, useState } from "react";
import {
  CATALOG_MC_VERSION,
  CATALOG_PACKS,
  DETAIL_MEDIA_SIZES,
  mediaMiniThumb,
  mediaSrcSet,
  mediaThumb,
  MOD_BY_ID,
  PACK_BANNERS,
  PACK_BY_ID,
  SHADER_BY_ID,
  type CatalogPack,
} from "../data/catalogData";
import { DetailStageVideo } from "../components/DetailStageVideo";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { PxBook, PxCheck, PxCopy } from "../components/PixelIcons";
import { Link, useRoute } from "../lib/router";
import { NotFoundPage } from "./NotFoundPage";

export function PacksPage({ slug }: { slug?: string }) {
  const { path } = useRoute();
  if (slug === "shared") return <SharedPackView fullPath={path} />;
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
    const summary = (params.get("desc") ?? "").trim().slice(0, 140) || "Custom pack shared by link.";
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
      recommendedShader:
        params.get("shader") && params.get("shader")! in SHADER_BY_ID ? params.get("shader")! : undefined,
      overview: [
        "Shared directly by link. Clicking Play opens Marrow and downloads only the mods you do not already have.",
      ],
    };
  }, [fullPath]);

  return <PackDetail pack={pack} isShared />;
}

function PacksCatalog() {
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <div className="cat-head">
          <div>
            <h1 className="cat-title">Packs</h1>
            <p className="cat-sub">Minecraft {CATALOG_MC_VERSION}. Shared mods download once.</p>
          </div>
          <Link href="/submit/?type=pack" className="mc-btn mc-btn-sm">
            New pack
          </Link>
        </div>

        <div className="pack-list">
          {CATALOG_PACKS.map((pack, i) => {
            const rec = pack.recommendedShader ? SHADER_BY_ID[pack.recommendedShader] : undefined;
            return (
              <article key={pack.id} className="pack-plate">
                <Link href={`/packs/${pack.id}/`} className="pack-plate-thumb">
                  <img
                    src={mediaThumb(pack.banner.src)}
                    srcSet={mediaSrcSet(pack.banner.src)}
                    sizes="(min-width: 681px) 240px, calc(100vw - 68px)"
                    alt={pack.banner.alt}
                    width={640}
                    height={360}
                    loading={i === 0 ? "eager" : "lazy"}
                    fetchPriority={i === 0 ? "high" : "low"}
                    decoding={i === 0 ? "sync" : "async"}
                    style={{
                      objectPosition: pack.banner.focus ?? "50% 50%",
                      ["--card-zoom" as string]: String(pack.banner.zoom ?? 1),
                    }}
                  />
                </Link>
                <Link href={`/packs/${pack.id}/`} className="pack-plate-copy">
                  <h2 className="pack-plate-name">{pack.name}</h2>
                  <p className="pack-plate-desc">{pack.summary}</p>
                  <div className="pack-plate-meta">
                    <span>{pack.modIds.length} mods</span>
                    {rec && (
                      <>
                        <span aria-hidden="true" style={{ width: 4, height: 4, background: "var(--mc-ink-3)", display: "inline-block" }} />
                        <span>Shader: {rec.name}</span>
                      </>
                    )}
                  </div>
                </Link>
                <div className="pack-plate-actions">
                  <button
                    type="button"
                    className="mc-btn mc-btn-primary"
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
            );
          })}
        </div>

        {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
      </div>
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
      // Ignore clipboard failure.
    }
  };

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <Link href="/packs/" className="cat-crumb">
          &lt; Packs
        </Link>

        <div className="detail-head">
          <div className="detail-head-copy">
            <div className="detail-title-row">
              <h1 className="detail-title">{pack.name}</h1>
              {isShared && <span className="mc-tag">Shared link</span>}
            </div>
            <p className="detail-sub">{pack.summary}</p>
          </div>

          <div className="detail-actions">
            <button
              type="button"
              className="mc-btn mc-btn-primary"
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
              className="mc-btn mc-btn-icon"
              onClick={copyShare}
              aria-label="Copy share link"
              title={copied ? "Copied" : "Copy share link"}
            >
              {copied ? <PxCheck size={12} /> : <PxCopy size={14} />}
            </button>
          </div>
        </div>

        <div className="mc-panel detail-media-panel">
          <div className="detail-stage is-wide">
            {pack.banner.videoWebm || pack.banner.videoMp4 ? (
              <DetailStageVideo
                key={pack.banner.src}
                poster={pack.banner.src}
                alt={pack.banner.alt}
                videoWebm={pack.banner.videoWebm}
                videoMp4={pack.banner.videoMp4}
              />
            ) : (
              <img
                src={mediaThumb(pack.banner.src)}
                srcSet={mediaSrcSet(pack.banner.src)}
                sizes={DETAIL_MEDIA_SIZES}
                alt={pack.banner.alt}
                width={1280}
                height={720}
                loading="eager"
                decoding="sync"
                fetchPriority="high"
              />
            )}
          </div>
        </div>

        <div className="detail-body">
          <div className="mc-panel detail-main-panel">
            <div className="detail-prose">
              {pack.overview.map((p, i) => (
                <p key={i}>{p}</p>
              ))}
            </div>

            <h2 className="mc-sec-label">Mods ({mods.length})</h2>
            <div className="mc-well">
              {mods.map((mod) => (
                <Link key={mod.id} href={`/mods/${mod.id}/`} className="mc-row">
                  <div className="mc-row-thumb">
                    {mod.cover ? <img src={mediaMiniThumb(mod.cover.src)} alt="" width={240} height={135} loading="lazy" fetchPriority="low" decoding="async" /> : <PxBook size={20} />}
                  </div>
                  <div className="mc-row-copy">
                    <div className="mc-row-name">{mod.name}</div>
                    <div className="mc-row-sub">{mod.summary}</div>
                  </div>
                  <span className="mc-row-end">v{mod.version}</span>
                </Link>
              ))}
            </div>
          </div>

          <aside className="mc-panel detail-rail">
            <div className="rail-block">
              <h2 className="rail-title">Permissions</h2>
              <div className="rail-safe">
                <span className="mc-dot" data-tone={anyPcAccess ? "warn" : undefined} />
                <span>{anyPcAccess ? "Asks for PC access" : "Stays inside Minecraft"}</span>
              </div>
              <p style={{ margin: 0, fontSize: 13, color: "var(--mc-ink-2)" }}>
                None of the {mods.length} mods can access your files or PC.
              </p>
            </div>

            <div className="rail-block">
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
                      </Link>
                    </dd>
                  </>
                )}
              </dl>
            </div>

            <div className="rail-block">
              <Link
                href={
                  isShared
                    ? `/submit/?type=pack&mods=${encodeURIComponent(pack.modIds.join(","))}`
                    : `/submit/?type=pack&from=${encodeURIComponent(pack.id)}`
                }
                className="mc-btn mc-btn-sm"
                style={{ width: "100%" }}
              >
                Remix pack
              </Link>
            </div>
          </aside>
        </div>

        {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
      </div>
    </div>
  );
}