import { Fragment, useMemo, useState } from "react";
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
  SIGNATURE_SHADER_BY_ID,
  type CatalogMod,
  type CatalogPack,
} from "../data/catalogData";
import { DetailStageVideo } from "../components/DetailStageVideo";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { PxBook, PxCheck, PxCopy } from "../components/PixelIcons";
import { Link, useRoute } from "../lib/router";
import {
  buildSharedPackCliCommand,
  buildSharedPackDeepLink,
  formatUnknownCatalogNote,
  getPackPermissionSummary,
  lookupOwn,
  parseSharedPackQuery,
} from "../lib/sharedPack";
import { NotFoundPage } from "./NotFoundPage";

interface ResolvedShader {
  id: string;
  name: string;
  summary: string;
  thumbSrc: string | null;
  badge: string;
  isLook: boolean;
}

function resolveCatalogShader(id: string): ResolvedShader | undefined {
  const sig = lookupOwn(SIGNATURE_SHADER_BY_ID, id);
  if (sig) {
    return {
      id: sig.id,
      name: sig.name,
      summary: sig.summary,
      thumbSrc: sig.afterSrc,
      badge: "Signature",
      isLook: false,
    };
  }
  const sh = lookupOwn(SHADER_BY_ID, id);
  if (sh) {
    return {
      id: sh.id,
      name: sh.name,
      summary: sh.summary,
      thumbSrc: sh.afterSrc,
      badge: `v${sh.version}`,
      isLook: sh.kind === "look",
    };
  }
  return undefined;
}

export function PacksPage({ slug }: { slug?: string }) {
  const { path } = useRoute();
  if (slug === "shared") return <SharedPackView fullPath={path} />;
  if (slug) {
    const pack = lookupOwn(PACK_BY_ID, slug);
    if (!pack) return <NotFoundPage />;
    return <PackDetail key={pack.id} pack={pack} />;
  }
  return <PacksCatalog />;
}

function SharedPackView({ fullPath }: { fullPath: string }) {
  const { pack, shaderIds, ignoredModCount, ignoredShaderCount } = useMemo(() => {
    const parsed = parseSharedPackQuery(fullPath);
    const banner =
      parsed.bannerIndex < PACK_BANNERS.length ? PACK_BANNERS[parsed.bannerIndex] : PACK_BANNERS[0];
    const sharedPack: CatalogPack = {
      id: "shared",
      name: parsed.name,
      summary: parsed.summary,
      author: "Shared link",
      official: false,
      version: "custom",
      mc: CATALOG_MC_VERSION,
      banner,
      modIds: parsed.modIds,
      recommendedShader: parsed.shaderIds[0],
      overview: [
        parsed.modIds.length > 0
          ? "Shared directly by link. Clicking Play opens Marrow and downloads only the mods you do not already have."
          : "Shared directly by link. Open a link with at least one mod to launch it in Marrow.",
      ],
    };
    return {
      pack: sharedPack,
      shaderIds: parsed.shaderIds,
      ignoredModCount: parsed.ignoredModCount,
      ignoredShaderCount: parsed.ignoredShaderCount,
    };
  }, [fullPath]);

  return (
    <PackDetail
      pack={pack}
      isShared
      sharedShaderIds={shaderIds}
      ignoredModCount={ignoredModCount}
      ignoredShaderCount={ignoredShaderCount}
    />
  );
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
            const rec = pack.recommendedShader ? resolveCatalogShader(pack.recommendedShader) : undefined;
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

function PackDetail({
  pack,
  isShared = false,
  sharedShaderIds,
  ignoredModCount = 0,
  ignoredShaderCount = 0,
}: {
  pack: CatalogPack;
  isShared?: boolean;
  sharedShaderIds?: readonly string[];
  ignoredModCount?: number;
  ignoredShaderCount?: number;
}) {
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);
  const [copied, setCopied] = useState(false);

  const knownMods: CatalogMod[] = [];
  const unknownModIds: string[] = [];
  for (const id of pack.modIds) {
    const mod = lookupOwn(MOD_BY_ID, id);
    if (mod) knownMods.push(mod);
    else unknownModIds.push(id);
  }
  const totalMods = pack.modIds.length;
  const isEmptyShared = isShared && totalMods === 0;
  const pcAccessCount = knownMods.filter((m) => m.needsPcAccess).length;
  const perm = getPackPermissionSummary({
    knownCount: knownMods.length,
    pcAccessCount,
    unknownCount: unknownModIds.length,
  });

  const shaderIds = isShared
    ? (sharedShaderIds ?? [])
    : pack.recommendedShader
      ? [pack.recommendedShader]
      : [];
  const unknownShaderIds = shaderIds.filter((id) => !resolveCatalogShader(id));
  const lookShaderIds = shaderIds.filter((id) => resolveCatalogShader(id)?.isLook);
  const railShaderIds = isShared
    ? shaderIds
    : shaderIds.filter((id) => Boolean(resolveCatalogShader(id)));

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
              disabled={isEmptyShared}
              title={isEmptyShared ? "Add at least one valid mod to open in Marrow" : undefined}
              onClick={() => {
                if (isEmptyShared) return;
                setModalTarget({
                  kind: "pack",
                  id: pack.id,
                  name: pack.name,
                  modIds: pack.modIds,
                  ...(isShared && shaderIds.length > 0 ? { shaderIds } : {}),
                  cliCommand: isShared
                    ? buildSharedPackCliCommand(pack.modIds, lookShaderIds)
                    : `marrow play ${pack.id}`,
                  deepLink: isShared
                    ? buildSharedPackDeepLink(pack.name, pack.modIds, shaderIds)
                    : `marrow://install/pack/${pack.id}`,
                });
              }}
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

            <h2 className="mc-sec-label">Mods ({totalMods})</h2>
            {unknownModIds.length > 0 && (
              <p style={{ margin: "0 0 8px", fontSize: 13, color: "var(--mc-ink-2)" }}>
                {formatUnknownCatalogNote(unknownModIds.length, "mod")}
              </p>
            )}
            {ignoredModCount > 0 && totalMods > 0 && (
              <p style={{ margin: "0 0 8px", fontSize: 13, color: "var(--mc-ink-3)" }}>
                {ignoredModCount === 1
                  ? "1 invalid mod ID in this link was skipped."
                  : `${ignoredModCount} invalid mod IDs in this link were skipped.`}
              </p>
            )}
            <div className="mc-well">
              {totalMods === 0 ? (
                <div className="cat-empty">
                  <p style={{ margin: 0 }}>
                    {ignoredModCount > 0
                      ? "No valid mod IDs were found in this link."
                      : "No mods were included in this link."}
                  </p>
                  <Link href="/submit/?type=pack" className="mc-btn mc-btn-sm">
                    Build a pack
                  </Link>
                </div>
              ) : (
                pack.modIds.map((id) => {
                  const mod = lookupOwn(MOD_BY_ID, id);
                  if (!mod) {
                    return (
                      <div key={id} className="mc-row">
                        <div className="mc-row-thumb">
                          <PxBook size={20} />
                        </div>
                        <div className="mc-row-copy">
                          <div className="mc-row-name" style={{ overflowWrap: "anywhere" }}>{id}</div>
                          <div className="mc-row-sub">Not in this page&apos;s catalog yet</div>
                        </div>
                        <span className="mc-row-end">Registry lookup</span>
                      </div>
                    );
                  }
                  return (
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
                  );
                })
              )}
            </div>

            {isShared && shaderIds.length > 0 && (
              <>
                <h2 className="mc-sec-label">Shaders ({shaderIds.length})</h2>
                {unknownShaderIds.length > 0 && (
                  <p style={{ margin: "0 0 8px", fontSize: 13, color: "var(--mc-ink-2)" }}>
                    {formatUnknownCatalogNote(unknownShaderIds.length, "shader")}
                  </p>
                )}
                {ignoredShaderCount > 0 && (
                  <p style={{ margin: "0 0 8px", fontSize: 13, color: "var(--mc-ink-3)" }}>
                    {ignoredShaderCount === 1
                      ? "1 invalid shader ID in this link was skipped."
                      : `${ignoredShaderCount} invalid shader IDs in this link were skipped.`}
                  </p>
                )}
                <div className="mc-well">
                  {shaderIds.map((id) => {
                    const shader = resolveCatalogShader(id);
                    if (!shader) {
                      return (
                        <div key={id} className="mc-row">
                          <div className="mc-row-thumb">
                            <PxBook size={20} />
                          </div>
                          <div className="mc-row-copy">
                            <div className="mc-row-name" style={{ overflowWrap: "anywhere" }}>{id}</div>
                            <div className="mc-row-sub">Not in this page&apos;s catalog yet</div>
                          </div>
                          <span className="mc-row-end">Registry lookup</span>
                        </div>
                      );
                    }
                    return (
                      <Link key={shader.id} href={`/shaders/${shader.id}/`} className="mc-row">
                        <div className="mc-row-thumb">
                          {shader.thumbSrc ? <img src={mediaMiniThumb(shader.thumbSrc)} alt="" width={240} height={135} loading="lazy" fetchPriority="low" decoding="async" /> : <PxBook size={20} />}
                        </div>
                        <div className="mc-row-copy">
                          <div className="mc-row-name">{shader.name}</div>
                          <div className="mc-row-sub">{shader.summary}</div>
                        </div>
                        <span className="mc-row-end">{shader.badge}</span>
                      </Link>
                    );
                  })}
                </div>
              </>
            )}

            {isShared && shaderIds.length === 0 && ignoredShaderCount > 0 && (
              <p style={{ margin: "12px 0 0", fontSize: 13, color: "var(--mc-ink-3)" }}>
                {ignoredShaderCount === 1
                  ? "1 invalid shader ID in this link was skipped."
                  : `${ignoredShaderCount} invalid shader IDs in this link were skipped.`}
              </p>
            )}
          </div>

          <aside className="mc-panel detail-rail">
            <div className="rail-block">
              <h2 className="rail-title">Permissions</h2>
              <div className="rail-safe">
                <span className="mc-dot" data-tone={perm.tone === "ok" ? undefined : perm.tone} />
                <span>{perm.label}</span>
              </div>
              <p style={{ margin: 0, fontSize: 13, color: "var(--mc-ink-2)" }}>
                {perm.detail}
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
                <dd className="tnum">{totalMods}</dd>
                {railShaderIds.length > 0 && (
                  <>
                    <dt>{railShaderIds.length === 1 ? "Shader" : "Shaders"}</dt>
                    <dd>
                      {railShaderIds.map((id, i) => {
                        const shader = resolveCatalogShader(id);
                        return (
                          <Fragment key={id}>
                            {i > 0 && ", "}
                            {shader ? (
                              <Link href={`/shaders/${shader.id}/`}>{shader.name}</Link>
                            ) : (
                              <span title="Not in this page's catalog yet">{id}</span>
                            )}
                          </Fragment>
                        );
                      })}
                    </dd>
                  </>
                )}
              </dl>
            </div>

            <div className="rail-block">
              <Link
                href={
                  isShared
                    ? totalMods > 0
                      ? `/submit/?type=pack&mods=${encodeURIComponent(pack.modIds.join(","))}`
                      : "/submit/?type=pack"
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