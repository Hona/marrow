import { useMemo, useState } from "react";
import {
  CATALOG_MC_VERSION,
  CATALOG_PACKS,
  CATALOG_SHADERS,
  clampLookParams,
  lookApproxCssFilter,
  SHADER_BY_ID,
  VANILLA_SHADER_BEFORE,
  type CatalogShader,
  type LookParams,
} from "../data/catalogData";
import { IconCheck, IconChevron, IconCopy } from "../components/Icons";
import { InstallModal, type InstallTarget } from "../components/InstallModal";
import { SplitCompare } from "../components/SplitCompare";
import { Link, useRoute } from "../lib/router";
import { NotFoundPage } from "./NotFoundPage";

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

export function LookApproxPane({ src, params, alt }: { src: string; params: LookParams; alt: string }) {
  return (
    <div style={{ position: "relative", width: "100%", height: "100%" }}>
      <img
        className="stage-media"
        src={src}
        alt={alt}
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
    const summary =
      (q.get("desc") ?? "").trim().slice(0, 140) ||
      "A custom Bloodstream Look shared by link. No PR needed.";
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
        "Someone shared this Bloodstream Look directly with you. It is pure visual settings with no code, and shows up in the B drawer across every pack once installed.",
      ],
    };
  }, [fullPath]);

  return <ShaderDetail shader={shader} isShared />;
}

function ShadersCatalog() {
  const [modalTarget, setModalTarget] = useState<InstallTarget | null>(null);

  return (
    <div className="wrap cat-page">
      <div className="cat-head">
        <div>
          <h1 className="cat-title">Shaders</h1>
          <p className="cat-sub">
            Native Bloodstream Looks. Install once, swap live with B in every pack.
          </p>
        </div>
        <div className="cat-head-actions">
          <Link href="/submit/?type=shader" className="btn btn-sm">
            New look
          </Link>
        </div>
      </div>

      <div className="shader-grid">
        {CATALOG_SHADERS.map((s) => (
          <article key={s.id} className="shader-card">
            <div className="shader-card-stage">
              <SplitCompare
                left={{ src: s.beforeSrc, alt: "Vanilla Minecraft sunset" }}
                right={
                  s.afterSrc
                    ? { src: s.afterSrc, alt: `${s.name} Bloodstream Look` }
                    : <LookApproxPane src={s.beforeSrc} params={s.params} alt={`${s.name} preview`} />
                }
                leftLabel="Vanilla"
                rightLabel={s.name}
                defaultSplit={38}
                ariaLabel={`Compare Vanilla with ${s.name}`}
              />
            </div>
            <div className="shader-card-body">
              <Link href={`/shaders/${s.id}/`} className="shader-card-copy">
                <h2 className="mod-card-name">{s.name}</h2>
                <p className="mod-card-desc">{s.summary}</p>
              </Link>
              <button
                type="button"
                className="btn btn-sm btn-primary"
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
          </article>
        ))}
      </div>

      <p className="cat-footnote">
        Native Bloodstream only, no legacy Iris or OptiFine zips. Full custom shader packs open once the Vulkan and Metal format lands.
      </p>

      {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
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
    ["Tonemap", shader.params.tonemap.toUpperCase()],
  ];

  return (
    <div className="wrap cat-page">
      <nav className="cat-crumb" aria-label="Breadcrumb">
        <Link href="/shaders/">Shaders</Link>
        <IconChevron size={12} />
        <span>{shader.name}</span>
      </nav>

      <div className="detail-head">
        <div className="detail-head-copy">
          <div className="detail-title-row">
            <h1 className="detail-title">{shader.name}</h1>
            <span className="tag">{isShared ? "Shared look" : "Look"}</span>
          </div>
          <p className="detail-sub">{shader.summary}</p>
          <div className="detail-byline tnum">
            <span>{isShared ? "Private share" : `By ${shader.author}`}</span>
            <span aria-hidden="true">&middot;</span>
            <span>{isShared ? "Custom" : `v${shader.version}`}</span>
            <span aria-hidden="true">&middot;</span>
            <span>Works in every pack</span>
          </div>
        </div>

        <div className="detail-actions">
          <button
            type="button"
            className="btn btn-primary"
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
            className="btn btn-icon"
            onClick={copyShare}
            aria-label="Copy share link"
            title={copied ? "Link copied" : "Copy share link"}
          >
            {copied ? <IconCheck size={14} /> : <IconCopy size={14} />}
          </button>
        </div>
      </div>

      <div className="detail-stage">
        <SplitCompare
          left={{ src: shader.beforeSrc, alt: "Vanilla Minecraft sunset", eager: true }}
          right={
            shader.afterSrc
              ? { src: shader.afterSrc, alt: `${shader.name} Bloodstream Look`, eager: true }
              : <LookApproxPane src={shader.beforeSrc} params={shader.params} alt={`${shader.name} approximate preview`} />
          }
          leftLabel="Vanilla"
          rightLabel={shader.name}
          defaultSplit={42}
          ariaLabel={`Compare Vanilla with ${shader.name}`}
        />
      </div>
      {!shader.afterSrc && (
        <div className="detail-stage-caption">
          Approximate browser preview. Exact lighting and bloom render inside Bloodstream.
        </div>
      )}

      <div className="detail-body">
        <div style={{ minWidth: 0 }}>
          <div className="detail-prose">
            {shader.overview.map((p, i) => (
              <p key={i}>{p}</p>
            ))}
          </div>

          <h2 className="detail-section-label">Settings</h2>
          <div className="param-grid">
            {rows.map(([k, v]) => (
              <div key={k} className="param-cell">
                <span className="param-k">{k}</span>
                <span className="param-v tnum">{v}</span>
              </div>
            ))}
          </div>

          {usedByPacks.length > 0 && (
            <>
              <h2 className="detail-section-label">Recommended by</h2>
              <div className="row-panel">
                {usedByPacks.map((pack) => (
                  <Link key={pack.id} href={`/packs/${pack.id}/`} className="mod-row">
                    <div className="mod-row-thumb">
                      <img src={pack.banner.src} alt="" loading="lazy" />
                    </div>
                    <div className="mod-row-copy">
                      <div className="mod-row-name">{pack.name}</div>
                      <div className="mod-row-sub">{pack.summary}</div>
                    </div>
                    <span className="mod-row-end">Optional</span>
                  </Link>
                ))}
              </div>
            </>
          )}
        </div>

        <aside className="detail-rail">
          <div className="rail-group">
            <h2 className="rail-title">Permissions</h2>
            <div className="rail-safe">
              <span className="cat-dot" />
              <span>Visuals only</span>
            </div>
            <p style={{ margin: 0, fontSize: 13, color: "var(--fg-2)" }}>
              Pure settings with no executable code. Cannot touch your PC, files, or world.
            </p>
          </div>

          <div className="rail-group">
            <h2 className="rail-title">Details</h2>
            <dl className="rail-dl">
              <dt>Requires</dt>
              <dd>
                <Link href="/mods/bloodstream/">Bloodstream</Link>
              </dd>
              <dt>Minecraft</dt>
              <dd className="tnum">{shader.mc}</dd>
              <dt>License</dt>
              <dd>{shader.license}</dd>
              <dt>Storage</dt>
              <dd>Under 1 KB, inline</dd>
            </dl>
          </div>

          <div className="rail-group">
            <Link
              href={
                isShared
                  ? `/submit/?type=shader&${query}`
                  : `/submit/?type=shader&from=${encodeURIComponent(shader.id)}`
              }
              className="btn btn-sm"
              style={{ width: "100%" }}
            >
              Remix this look
            </Link>
          </div>
        </aside>
      </div>

      {modalTarget && <InstallModal target={modalTarget} onClose={() => setModalTarget(null)} />}
    </div>
  );
}