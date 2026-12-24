import { useMemo, useState } from "react";
import {
  CATALOG_MC_VERSION,
  CATALOG_PACKS,
  CATALOG_SHADERS,
  clampLookParams,
  LOOK_TONEMAP_LABELS,
  lookApproxCssFilter,
  DETAIL_MEDIA_SIZES,
  mediaMiniThumb,
  mediaSrcSet,
  mediaThumb,
  SHADER_BY_ID,
  SIGNATURE_SHADER_BY_ID,
  SIGNATURE_SHADERS,
  VANILLA_SHADER_BEFORE,
  type CatalogShader,
  type LookParams,
  type SignatureGalleryItem,
  type SignatureShader,
} from "../data/catalogData";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { PxCheck, PxCopy } from "../components/PixelIcons";
import { SplitCompare } from "../components/SplitCompare";
import { Link, useRoute } from "../lib/router";
import { NotFoundPage } from "./NotFoundPage";

type ShaderFilter = "all" | "signature" | "looks";

const CARD_SIZES = "(min-width: 721px) 520px, calc(100vw - 64px)";

function signatureInstallTarget(shader: SignatureShader): InstallTarget {
  return {
    kind: "mod",
    id: "bloodstream",
    name: "Bloodstream",
    modIds: [],
    cliCommand: "marrow add bloodstream",
    deepLink: "marrow://install/mod/bloodstream",
    subtitle: `${shader.name} is built into Bloodstream. Press B in game to swap live.`,
  };
}

function lookBeforeAlt(beforeSrc: string): string {
  if (beforeSrc.includes("/bs-v2-")) {
    return `Vanilla Minecraft ${CATALOG_MC_VERSION} scene`;
  }
  return "Vanilla Minecraft sunset (earlier reference capture)";
}

export function lookParamsToQuery(name: string, summary: string, p: LookParams): string {
  const q = new URLSearchParams();
  if (name.trim()) q.set("name", name.trim());
  if (summary.trim()) q.set("desc", summary.trim());
  q.set("warmth", String(p.warmth));
  q.set("exposure", String(p.exposure));
  q.set("bloom", String(p.bloom));
  q.set("contrast", String(p.contrast));
  q.set("saturation", String(p.saturation));
  q.set("fog", String(p.fog));
  q.set("vignette", String(p.vignette));
  q.set("tonemap", p.tonemap);
  return q.toString();
}

export function LookApproxPane({
  src,
  params,
  alt,
  eager = false,
  sizes = CARD_SIZES,
}: {
  src: string;
  params: LookParams;
  alt: string;
  eager?: boolean;
  sizes?: string;
}) {
  return (
    <div style={{ position: "relative", width: "100%", height: "100%" }}>
      <img
        className="stage-media"
        src={mediaThumb(src)}
        srcSet={mediaSrcSet(src)}
        sizes={sizes}
        alt={alt}
        width={1280}
        height={720}
        loading={eager ? "eager" : "lazy"}
        fetchPriority="low"
        decoding={eager ? "sync" : "async"}
        draggable={false}
        style={{ filter: lookApproxCssFilter(params) }}
      />
      {params.vignette > 0.01 && (
        <div
          aria-hidden="true"
          style={{
            position: "absolute",
            inset: 0,
            pointerEvents: "none",
            background: `radial-gradient(circle, transparent 52%, rgba(0,0,0,${(params.vignette * 0.65).toFixed(2)}) 100%)`,
          }}
        />
      )}
    </div>
  );
}

export function ShadersPage({ slug }: { slug?: string }) {
  const { path } = useRoute();
  if (slug === "shared") return <SharedShaderView fullPath={path} />;
  if (slug) {
    const sig = SIGNATURE_SHADER_BY_ID[slug];
    if (sig) return <SignatureShaderDetail key={sig.id} shader={sig} />;
    const shader = SHADER_BY_ID[slug];
    if (!shader) return <NotFoundPage />;
    return <ShaderDetail key={shader.id} shader={shader} />;
  }
  return <ShadersCatalog />;
}

function SharedShaderView({ fullPath }: { fullPath: string }) {
  const shader = useMemo<CatalogShader>(() => {
    const qIdx = fullPath.indexOf("?");
    const q = new URLSearchParams(qIdx >= 0 ? fullPath.slice(qIdx + 1) : "");
    const name = (q.get("name") ?? "").trim().slice(0, 60) || "Shared Look";
    const summary = (q.get("desc") ?? "").trim().slice(0, 140) || "Custom Bloodstream Look shared by link.";
    const params = clampLookParams({
      warmth: q.get("warmth"),
      exposure: q.get("exposure"),
      bloom: q.get("bloom"),
      contrast: q.get("contrast"),
      saturation: q.get("saturation"),
      fog: q.get("fog"),
      vignette: q.get("vignette"),
      tonemap: q.get("tonemap"),
    });
    return {
      id: "shared",
      name,
      summary,
      kind: "look",
      author: "Shared link",
      official: false,
      license: "MIT",
      version: "custom",
      mc: CATALOG_MC_VERSION,
      beforeSrc: VANILLA_SHADER_BEFORE,
      afterSrc: null,
      params,
      overview: [
        "Pure visual settings with no code. Appears in the B drawer across every pack once installed.",
      ],
    };
  }, [fullPath]);

  return <ShaderDetail shader={shader} isShared />;
}

function ShadersCatalog() {
  const [filter, setFilter] = useState<ShaderFilter>("all");
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);

  const showSignature = filter === "all" || filter === "signature";
  const showLooks = filter === "all" || filter === "looks";
  const CardHeading = filter === "all" ? "h3" : "h2";

  const tabs: readonly { id: ShaderFilter; label: string }[] = [
    { id: "all", label: "All" },
    { id: "signature", label: `Signature (${SIGNATURE_SHADERS.length})` },
    { id: "looks", label: `Looks (${CATALOG_SHADERS.length})` },
  ];

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <div className="cat-head">
          <div>
            <h1 className="cat-title">Shaders</h1>
            <p className="cat-sub">
              Bloodstream v2 on Minecraft {CATALOG_MC_VERSION}. {SIGNATURE_SHADERS.length} Signature Shaders, 30 classic presets, and installable community Looks.
            </p>
          </div>
          <Link href="/submit/?type=shader" className="mc-btn mc-btn-sm">
            New look
          </Link>
        </div>

        <div className="mc-tabs" role="tablist" aria-label="Shader type">
          {tabs.map((t) => (
            <button
              key={t.id}
              type="button"
              role="tab"
              aria-selected={filter === t.id}
              className="mc-tab"
              data-active={filter === t.id || undefined}
              onClick={() => setFilter(t.id)}
            >
              {t.label}
            </button>
          ))}
        </div>

        {showSignature && (
          <section aria-label="Signature Shaders">
            {filter === "all" && (
              <h2 className="mc-sec-label" style={{ marginTop: 8 }}>
                Signature Shaders ({SIGNATURE_SHADERS.length}) · Built into Bloodstream
              </h2>
            )}
            <div className="shader-grid">
              {SIGNATURE_SHADERS.map((s, i) => (
                <article key={s.id} className="shader-card">
                  <div className="shader-card-stage">
                    <SplitCompare
                      left={{
                        src: mediaThumb(s.beforeSrc),
                        srcSet: mediaSrcSet(s.beforeSrc),
                        sizes: CARD_SIZES,
                        alt: s.beforeAlt,
                        eager: i === 0,
                        priority: i === 0,
                      }}
                      right={{
                        src: mediaThumb(s.afterSrc),
                        srcSet: mediaSrcSet(s.afterSrc),
                        sizes: CARD_SIZES,
                        alt: s.afterAlt,
                        eager: i === 0,
                      }}
                      leftLabel="Vanilla"
                      rightLabel={s.name}
                      defaultSplit={38}
                      ariaLabel={`Compare Vanilla Minecraft ${CATALOG_MC_VERSION} with ${s.name}`}
                    />
                  </div>
                  <div className="shader-card-foot">
                    <div className="shader-card-top">
                      <Link href={`/shaders/${s.id}/`} className="shader-card-copy">
                        <CardHeading className="mod-card-name">{s.name}</CardHeading>
                        <span className="mc-tag">{s.category}</span>
                      </Link>
                      <button
                        type="button"
                        className="mc-btn mc-btn-sm"
                        title="Built into Bloodstream. Press B in game to swap live."
                        onClick={() => setModalTarget(signatureInstallTarget(s))}
                      >
                        Built in
                      </button>
                    </div>
                    <p className="mod-card-desc">{s.summary}</p>
                  </div>
                </article>
              ))}
            </div>
          </section>
        )}

        {showLooks && (
          <section aria-label="Installable Looks">
            {filter === "all" && (
              <h2 className="mc-sec-label" style={{ marginTop: 28 }}>
                Installable Looks ({CATALOG_SHADERS.length})
              </h2>
            )}
            <div className="shader-grid">
              {CATALOG_SHADERS.map((s, i) => {
                const isFirst = !showSignature && i === 0;
                return (
                  <article key={s.id} className="shader-card">
                    <div className="shader-card-stage">
                      <SplitCompare
                        left={{
                          src: mediaThumb(s.beforeSrc),
                          srcSet: mediaSrcSet(s.beforeSrc),
                          sizes: CARD_SIZES,
                          alt: lookBeforeAlt(s.beforeSrc),
                          eager: isFirst,
                          priority: isFirst,
                        }}
                        right={
                          s.afterSrc
                            ? {
                                src: mediaThumb(s.afterSrc),
                                srcSet: mediaSrcSet(s.afterSrc),
                                sizes: CARD_SIZES,
                                alt: `${s.name} Bloodstream Look`,
                                eager: isFirst,
                              }
                            : <LookApproxPane src={s.beforeSrc} params={s.params} alt={`${s.name} preview`} eager={isFirst} sizes={CARD_SIZES} />
                        }
                        leftLabel="Vanilla"
                        rightLabel={s.name}
                        defaultSplit={38}
                        ariaLabel={`Compare Vanilla with ${s.name}`}
                      />
                    </div>
                    <div className="shader-card-foot">
                      <div className="shader-card-top">
                        <Link href={`/shaders/${s.id}/`} className="shader-card-copy">
                          <CardHeading className="mod-card-name">{s.name}</CardHeading>
                        </Link>
                        <button
                          type="button"
                          className="mc-btn mc-btn-sm mc-btn-primary"
                          onClick={() =>
                            setModalTarget({
                              kind: "shader",
                              id: s.id,
                              name: s.name,
                              modIds: [],
                              cliCommand: `marrow add shader:${s.id}`,
                              deepLink: `marrow://install/shader/${s.id}`,
                            })
                          }
                        >
                          Install
                        </button>
                      </div>
                      <p className="mod-card-desc">{s.summary}</p>
                    </div>
                  </article>
                );
              })}
            </div>
          </section>
        )}

        <p className="cat-footnote">
          Signature Shaders ship inside Bloodstream v2 for Minecraft {CATALOG_MC_VERSION} (Vulkan and Metal 3), alongside 30 classic presets. Press B in game to swap live. Community Looks install separately as pure settings with no code.
        </p>

        {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
      </div>
    </div>
  );
}

function SignatureShaderDetail({ shader }: { shader: SignatureShader }) {
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);
  const [copied, setCopied] = useState(false);
  const [slideIdx, setSlideIdx] = useState(0);

  const slides: readonly SignatureGalleryItem[] =
    shader.gallery && shader.gallery.length > 0
      ? shader.gallery
      : [
          {
            src: shader.afterSrc,
            alt: shader.afterAlt,
            caption: `Captured on standalone Minecraft ${CATALOG_MC_VERSION} (Vulkan).`,
            beforeSrc: shader.beforeSrc,
            beforeAlt: shader.beforeAlt,
          },
        ];
  const activeSlide = slides[slideIdx] ?? slides[0];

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

  const traits: readonly [string, string][] = [
    ["Style", shader.style],
    ["Sky", shader.sky],
    ["Clouds", shader.clouds],
    ["Water", shader.water],
    ["Tonemap", LOOK_TONEMAP_LABELS[shader.tonemap]],
    ["Catalog ID", String(shader.catalogId)],
  ];

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <Link href="/shaders/" className="cat-crumb">
          &lt; Shaders
        </Link>

        <div className="detail-head">
          <div className="detail-head-copy">
            <div className="detail-title-row">
              <h1 className="detail-title">{shader.name}</h1>
              <span className="mc-tag">Signature</span>
              <span className="mc-tag">{shader.category}</span>
            </div>
            <p className="detail-sub">{shader.summary}</p>
          </div>

          <div className="detail-actions">
            <button
              type="button"
              className="mc-btn mc-btn-primary"
              onClick={() => setModalTarget(signatureInstallTarget(shader))}
            >
              Get Bloodstream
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
          <div className="detail-stage">
            {activeSlide.beforeSrc ? (
              <SplitCompare
                key={activeSlide.src}
                left={{
                  src: mediaThumb(activeSlide.beforeSrc),
                  srcSet: mediaSrcSet(activeSlide.beforeSrc),
                  sizes: DETAIL_MEDIA_SIZES,
                  alt: activeSlide.beforeAlt ?? shader.beforeAlt,
                  eager: true,
                  priority: slideIdx === 0,
                }}
                right={{
                  src: mediaThumb(activeSlide.src),
                  srcSet: mediaSrcSet(activeSlide.src),
                  sizes: DETAIL_MEDIA_SIZES,
                  alt: activeSlide.alt,
                  eager: true,
                }}
                leftLabel="Vanilla"
                rightLabel={shader.name}
                defaultSplit={42}
                ariaLabel={`Compare Vanilla Minecraft ${CATALOG_MC_VERSION} with ${shader.name}`}
              />
            ) : (
              <img
                src={mediaThumb(activeSlide.src)}
                srcSet={mediaSrcSet(activeSlide.src)}
                sizes={DETAIL_MEDIA_SIZES}
                alt={activeSlide.alt}
                width={1280}
                height={720}
                loading="eager"
                decoding="sync"
                fetchPriority="high"
              />
            )}
          </div>
          <div className="detail-media-bar">
            {slides.length > 1 && (
              <div className="detail-thumbs" role="group" aria-label="Screenshots">
                {slides.map((item, i) => (
                  <button
                    key={item.src}
                    type="button"
                    className="detail-thumb"
                    data-active={i === slideIdx || undefined}
                    onClick={() => setSlideIdx(i)}
                    aria-label={`View ${i + 1}: ${item.alt}`}
                  >
                    <img src={mediaMiniThumb(item.src)} alt="" width={240} height={135} loading="lazy" fetchPriority="low" decoding="async" />
                  </button>
                ))}
              </div>
            )}
            <span className="detail-caption">{activeSlide.caption}</span>
          </div>
        </div>

        <div className="detail-body">
          <div className="mc-panel detail-main-panel">
            <div className="detail-prose">
              {shader.overview.map((p, i) => (
                <p key={i}>{p}</p>
              ))}
            </div>

            <h2 className="mc-sec-label">Pipeline traits</h2>
            <div className="param-grid param-grid-3">
              {traits.map(([k, v]) => (
                <div key={k} className="mc-well param-slot">
                  <span className="param-k">{k}</span>
                  <span className="param-v">{v}</span>
                </div>
              ))}
            </div>
          </div>

          <aside className="mc-panel detail-rail">
            <div className="rail-block">
              <h2 className="rail-title">Availability</h2>
              <div className="rail-safe">
                <span className="mc-dot" />
                <span>Built into Bloodstream</span>
              </div>
              <p style={{ margin: 0, fontSize: 13, color: "var(--mc-ink-2)" }}>
                No extra download needed. Press B in game to swap live.
              </p>
            </div>

            <div className="rail-block">
              <h2 className="rail-title">Details</h2>
              <dl className="rail-dl">
                <dt>Included in</dt>
                <dd>
                  <Link href="/mods/bloodstream/">Bloodstream</Link>
                </dd>
                <dt>Catalog ID</dt>
                <dd className="tnum">{shader.catalogId}</dd>
                <dt>Minecraft</dt>
                <dd className="tnum">{CATALOG_MC_VERSION}</dd>
                <dt>Backends</dt>
                <dd>Vulkan, Metal 3</dd>
                <dt>License</dt>
                <dd>MIT</dd>
              </dl>
            </div>

            <div className="rail-block">
              <Link
                href="/mods/bloodstream/"
                className="mc-btn mc-btn-sm"
                style={{ width: "100%" }}
              >
                View Bloodstream
              </Link>
            </div>
          </aside>
        </div>

        {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
      </div>
    </div>
  );
}

function ShaderDetail({ shader, isShared = false }: { shader: CatalogShader; isShared?: boolean }) {
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);
  const [copied, setCopied] = useState(false);

  const usedByPacks = CATALOG_PACKS.filter((p) => p.recommendedShader === shader.id);
  const query = lookParamsToQuery(shader.name, shader.summary, shader.params);
  const deepLink = isShared ? `marrow://install/shader-look?${query}` : `marrow://install/shader/${shader.id}`;
  const cliCommand = isShared ? `marrow add bloodstream` : `marrow add shader:${shader.id}`;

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

  const rows: readonly [string, string][] = [
    ["Warmth", shader.params.warmth >= 0 ? `+${shader.params.warmth.toFixed(2)}` : shader.params.warmth.toFixed(2)],
    ["Exposure", shader.params.exposure.toFixed(2)],
    ["Bloom", shader.params.bloom.toFixed(2)],
    ["Contrast", shader.params.contrast.toFixed(2)],
    ["Saturation", shader.params.saturation.toFixed(2)],
    ["Fog", shader.params.fog.toFixed(2)],
    ["Vignette", shader.params.vignette.toFixed(2)],
    ["Tonemap", LOOK_TONEMAP_LABELS[shader.params.tonemap] ?? shader.params.tonemap.toUpperCase()],
  ];

  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <Link href="/shaders/" className="cat-crumb">
          &lt; Shaders
        </Link>

        <div className="detail-head">
          <div className="detail-head-copy">
            <div className="detail-title-row">
              <h1 className="detail-title">{shader.name}</h1>
              <span className="mc-tag">{isShared ? "Shared look" : "Look"}</span>
            </div>
            <p className="detail-sub">{shader.summary}</p>
          </div>

          <div className="detail-actions">
            <button
              type="button"
              className="mc-btn mc-btn-primary"
              onClick={() =>
                setModalTarget({
                  kind: "shader",
                  id: shader.id,
                  name: shader.name,
                  modIds: [],
                  cliCommand,
                  deepLink,
                })
              }
            >
              Install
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
          <div className="detail-stage">
            <SplitCompare
              left={{
                src: mediaThumb(shader.beforeSrc),
                srcSet: mediaSrcSet(shader.beforeSrc),
                sizes: DETAIL_MEDIA_SIZES,
                alt: lookBeforeAlt(shader.beforeSrc),
                eager: true,
                priority: true,
              }}
              right={
                shader.afterSrc
                  ? {
                      src: mediaThumb(shader.afterSrc),
                      srcSet: mediaSrcSet(shader.afterSrc),
                      sizes: DETAIL_MEDIA_SIZES,
                      alt: `${shader.name} Bloodstream Look`,
                      eager: true,
                    }
                  : (
                      <LookApproxPane
                        src={shader.beforeSrc}
                        params={shader.params}
                        alt={`${shader.name} preview`}
                        eager
                        sizes={DETAIL_MEDIA_SIZES}
                      />
                    )
              }
              leftLabel="Vanilla"
              rightLabel={shader.name}
              defaultSplit={42}
              ariaLabel={`Compare Vanilla with ${shader.name}`}
            />
          </div>
          {!shader.afterSrc && (
            <div className="detail-media-bar">
              <span className="detail-caption">Approximate browser preview.</span>
            </div>
          )}
        </div>

        <div className="detail-body">
          <div className="mc-panel detail-main-panel">
            <div className="detail-prose">
              {shader.overview.map((p, i) => (
                <p key={i}>{p}</p>
              ))}
            </div>

            <h2 className="mc-sec-label">Settings</h2>
            <div className="param-grid">
              {rows.map(([k, v]) => (
                <div key={k} className="mc-well param-slot">
                  <span className="param-k">{k}</span>
                  <span className="param-v">{v}</span>
                </div>
              ))}
            </div>

            {usedByPacks.length > 0 && (
              <>
                <h2 className="mc-sec-label">Recommended by</h2>
                <div className="mc-well">
                  {usedByPacks.map((pack) => (
                    <Link key={pack.id} href={`/packs/${pack.id}/`} className="mc-row">
                      <div className="mc-row-thumb">
                        <img src={mediaMiniThumb(pack.banner.src)} alt="" width={240} height={135} loading="lazy" fetchPriority="low" decoding="async" />
                      </div>
                      <div className="mc-row-copy">
                        <div className="mc-row-name">{pack.name}</div>
                        <div className="mc-row-sub">{pack.summary}</div>
                      </div>
                      <span className="mc-row-end">Optional</span>
                    </Link>
                  ))}
                </div>
              </>
            )}
          </div>

          <aside className="mc-panel detail-rail">
            <div className="rail-block">
              <h2 className="rail-title">Permissions</h2>
              <div className="rail-safe">
                <span className="mc-dot" />
                <span>Visuals only</span>
              </div>
              <p style={{ margin: 0, fontSize: 13, color: "var(--mc-ink-2)" }}>
                No code. Cannot touch your PC, files, or world.
              </p>
            </div>

            <div className="rail-block">
              <h2 className="rail-title">Details</h2>
              <dl className="rail-dl">
                <dt>Requires</dt>
                <dd>
                  <Link href="/mods/bloodstream/">Bloodstream</Link>
                </dd>
                <dt>Version</dt>
                <dd className="tnum">{shader.version}</dd>
                <dt>Minecraft</dt>
                <dd className="tnum">{shader.mc}</dd>
                <dt>License</dt>
                <dd>{shader.license}</dd>
              </dl>
            </div>

            <div className="rail-block">
              <Link
                href={
                  isShared
                    ? `/submit/?type=shader&${query}`
                    : `/submit/?type=shader&from=${encodeURIComponent(shader.id)}`
                }
                className="mc-btn mc-btn-sm"
                style={{ width: "100%" }}
              >
                Remix look
              </Link>
            </div>
          </aside>
        </div>

        {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
      </div>
    </div>
  );
}
