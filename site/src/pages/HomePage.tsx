import { useEffect } from "react";
import { AgentTreeBeat } from "../components/AgentTreeBeat";
import { ComingFromCodeBeat } from "../components/ComingFromCodeBeat";
import { Ember3dBeat } from "../components/Ember3dBeat";
import { GlslCompilerBeat } from "../components/GlslCompilerBeat";
import { HeroTrailer } from "../components/HeroTrailer";
import { PxArrowRight } from "../components/PixelIcons";
import { LiveBenchBeat } from "../components/LiveBenchBeat";
import { ModsShowcaseBeat } from "../components/ModsShowcaseBeat";
import { NativeUiBeat } from "../components/NativeUiBeat";
import { ShaderWipeBeat } from "../components/ShaderWipeBeat";
import { formatMiB, formatMs, LOADER_SIZES, PIPELINE_METRICS } from "../data/benchmarks";
import { COMING_FROM_COUNT } from "../generated/docs";
import { COMING_FROM_LINKS } from "../data/siteData";
import { RECEIPT_SUMMARY } from "../generated/receipts";
import { Link, useRoute } from "../lib/router";
import "../styles/home-clean.css";

const HOW_IT_WORKS = [
  {
    title: "Single-file .clot packs",
    body: "A whole modpack compiles into one memory-mapped .clot file with a BLAKE3 hash, so loading skips scanning hundreds of nested JARs.",
    href: "/playground/",
    linkLabel: "Inspect a .clot file",
  },
  {
    title: "Explicit permissions",
    body: "Every mod starts with caps: [] in package.blood. It only gets access to the world, network, disk, or renderer when it asks up front.",
    href: "/docs/architecture/",
    linkLabel: "Read the architecture",
  },
  {
    title: "Crash quarantine",
    body: "If a mod crashes three times in a minute, Marrow pauses just that mod slot so your game and save stay running.",
    href: "/docs/architecture/",
    linkLabel: "How isolation works",
  },
  {
    title: "Tests and live reload",
    body: "Run mod tests with SimHost before opening Minecraft. While playing, marrow dev rebuilds and swaps changed code in place.",
    href: "/docs/hot-reload/",
    linkLabel: "Testing and reload",
  },
] as const;

export function HomePage() {
  const { hash, navigate } = useRoute();

  useEffect(() => {
    if (hash === "#install") {
      navigate("/download/", { replace: true });
    }
  }, [hash, navigate]);

  return (
    <div className="home-root">
      <section className="hero" id="hero">
        <div className="wrap">
          <div className="hero-copy">
            <div className="hero-lead">
              <h1 className="hero-title">A Minecraft mod loader built in Blood</h1>
              <p className="hero-sub">
                Mods compile to native code and pack into a single file, with shaderpacks and live reload built in. Targets Minecraft 26.4.1 only.
              </p>
            </div>
            <div className="hero-actions">
              <Link href="/download/" className="btn btn-primary">
                Download
              </Link>
              <Link href="/docs/first-mod/" className="btn">
                Build a mod
              </Link>
            </div>
          </div>

          <HeroTrailer />
        </div>
      </section>

      <section className="sec" id="mods">
        <div className="wrap">
          <div className="sec-head" style={{ maxWidth: "none" }}>
            <div className="sec-head-row">
              <h2 className="sec-title">Mods running on Marrow</h2>
              <Link href="/mods/" className="text-link">
                <span>Browse mods</span>
                <PxArrowRight size={10} />
              </Link>
            </div>
            <p className="sec-sub">
              We ported five open-source mods to Blood to put the loader through real gameplay. All five are unofficial ports under MIT or CC0.
            </p>
          </div>
          <ModsShowcaseBeat />
        </div>
      </section>

      <section className="sec" id="shaders">
        <div className="wrap">
          <div className="sec-head" style={{ maxWidth: "none" }}>
            <div className="sec-head-row">
              <h2 className="sec-title">Native HDR shaders and shaderpacks</h2>
              <Link href="/shaders/" className="text-link">
                <span>Browse shaders</span>
                <PxArrowRight size={10} />
              </Link>
            </div>
            <p className="sec-sub">
              Bloodstream runs a native Renderpearl HDR engine on Minecraft 26.4.1 with 14 original Signature Shaders, 30 classic presets, and live GLSL shaderpack .zip support on Vulkan and native Metal 3. Drag the slider to compare against vanilla or Iris 1.12.5.
            </p>
          </div>
          <ShaderWipeBeat />
          <GlslCompilerBeat />
        </div>
      </section>

      <section className="sec" id="native-ui">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">UI kits that match the game</h2>
            <p className="sec-sub">
              Mod screens snap to Minecraft&apos;s pixel grid and use the game&apos;s own font, in classic light stone or dark slate.
            </p>
          </div>
          <NativeUiBeat />
        </div>
      </section>

      <section className="sec" id="ember-3d">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">3D models and world rendering</h2>
            <p className="sec-sub">
              Animated blocks, wearable armor, portals, and fluid tanks from the Ember example mod.
            </p>
          </div>
          <Ember3dBeat />
        </div>
      </section>

      <section className="sec" id="compare-code">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Java next to Blood</h2>
            <p className="sec-sub">
              Compare a typical mod hook in NeoForge or Fabric with the same code in Blood.
            </p>
          </div>
          <ComingFromCodeBeat />
          <div className="cf-band" role="group" aria-label="Migration guides">
            <div className="cf-strip">
              <span className="cf-label">Coming from</span>
              <nav className="cf-links" aria-label="Popular migration guides">
                {COMING_FROM_LINKS.map((item) => (
                  <Link key={item.slug} href={`/docs/${item.slug}/`} className="cf-chip">
                    {item.label}
                  </Link>
                ))}
                <Link href="/docs/coming-from/" className="cf-all">
                  <span>All {COMING_FROM_COUNT}</span>
                  <PxArrowRight size={10} />
                </Link>
              </nav>
            </div>
          </div>
        </div>
      </section>

      <section className="sec" id="agents">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Drive the game from a script</h2>
            <p className="sec-sub">
              Marrow ships a local CLI driver and MCP server for automated tests. It is also how we filmed the trailer at the top of this page.
            </p>
          </div>
          <AgentTreeBeat />
        </div>
      </section>

      <section className="sec sec-end" id="benchmarks">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Under the hood and current numbers</h2>
            <p className="sec-sub">
              How Marrow packs and isolates mods, plus our latest measurements on Windows x64, Apple M4, and Linux x64.
            </p>
          </div>

          <div className="home-pillars">
            {HOW_IT_WORKS.map((item) => (
              <article key={item.title} className="home-pillar">
                <h3 className="home-pillar-title">{item.title}</h3>
                <p className="home-pillar-body">{item.body}</p>
                <Link href={item.href} className="text-link home-pillar-link">
                  <span>{item.linkLabel}</span>
                  <PxArrowRight size={10} />
                </Link>
              </article>
            ))}
          </div>

          <dl className="home-stats" aria-label="Measured offline benchmarks">
            <div className="home-stat">
              <dd className="home-stat-val">35.56 µs</dd>
              <dt className="home-stat-label">10,000-machine transfer tick, 0 B allocated</dt>
            </div>
            <div className="home-stat">
              <dd className="home-stat-val">{formatMs(PIPELINE_METRICS.fuseColdMs)}</dd>
              <dt className="home-stat-label">200-mod offline .clot pack</dt>
            </div>
            <div className="home-stat">
              <dd className="home-stat-val">
                {formatMiB(RECEIPT_SUMMARY.marrowArtifacts?.marrowDllBytes ?? null)}
              </dd>
              <dt className="home-stat-label">
                Win x64 DLL ({formatMiB(LOADER_SIZES[0]?.bytes ?? null)} core with JARs;{" "}
                {formatMiB(RECEIPT_SUMMARY.marrowArtifacts?.libmarrowDylibBytes ?? null)} macOS)
              </dt>
            </div>
          </dl>

          <div className="sec-head" style={{ marginTop: 56 }}>
            <h3 className="sec-title" style={{ fontSize: "clamp(19px, 2vw, 24px)" }}>
              Frame rate on Minecraft 26.4.1
            </h3>
            <p className="sec-sub">
              Measured on unmodified Minecraft 26.4.1 across four machines (RTX 5070 Ti and RTX 3080 Ti Laptop on Vulkan, Apple M4 on native Metal 3, and a 2-vCPU Linux VPS on Mesa software rendering), plus RTX 5070 Ti Vulkan and Apple M4 native Metal 3 shader runs comparing identical .zip packs against Iris 1.12.5 and native Bloodstream v2 HDR.
            </p>
          </div>
          <LiveBenchBeat />

          <div className="home-stats-note">
            <span>Full 26.4.1 receipts (Vulkan and native Metal 3 unshaded and shader runs, Linux software rendering, RD 24, multi-scene, and swap times) live in tests/bench/receipts/.</span>
            <Link href="/docs/coming-from-sodium-iris/#si-bench" className="text-link">
              <span>Full results &amp; parity</span>
              <PxArrowRight size={10} />
            </Link>
          </div>
        </div>
      </section>
    </div>
  );
}
