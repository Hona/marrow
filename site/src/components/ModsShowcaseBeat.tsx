import { useEffect, useState } from "react";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { LazyVideo } from "./LazyVideo";

interface ModTile {
  readonly id: string;
  readonly label: string;
  readonly license: string;
  readonly pkg?: string;
  /** Repository under github.com/MarrowMC, for ports that do not live in Marrow itself. */
  readonly repo?: string;
  readonly src: string;
  readonly alt: string;
  readonly videoSrc?: string;
  readonly videoMp4Src?: string;
}

const MOD_TILES: readonly ModTile[] = [
  {
    id: "laserio",
    label: "LaserIO",
    license: "MIT",
    pkg: "laserio",
    src: "/media/laserio-beams-loop-poster.webp",
    videoSrc: "/media/laserio-beams-loop.webm",
    videoMp4Src: "/media/laserio-beams-loop.mp4",
    alt: "LaserIO open-cage 3D laser nodes and dual-core beams running standalone on vanilla Minecraft",
  },
  {
    id: "jei",
    label: "JEI",
    license: "MIT",
    repo: "jei",
    src: "/media/mod-jei-overlay.webp",
    alt: "JEI item index overlay beside the survival inventory on standalone vanilla 1.21.1",
  },
  {
    id: "enderio-smelter",
    label: "Ender IO · Alloy Smelter",
    license: "CC0",
    repo: "enderio",
    src: "/media/mod-enderio-smelter.webp",
    alt: "Ender IO Alloy Smelter screen with energy bar and JEI overlay on standalone vanilla 1.21.1",
  },
  {
    id: "enderio-conduit",
    label: "Ender IO · Energy Conduit",
    license: "CC0",
    src: "/media/mod-enderio-conduit.webp",
    alt: "Ender IO Energy Conduit connecting two machines in world on standalone vanilla 1.21.1",
  },
  {
    id: "rs2-grid",
    label: "Refined Storage 2 · Grid",
    license: "MIT",
    repo: "refinedstorage",
    src: "/media/mod-rs2-grid.webp",
    alt: "Refined Storage 2 Grid screen with search input and stored items on standalone vanilla 1.21.1",
  },
  {
    id: "rs2-blocks",
    label: "Refined Storage 2 · Disk Drive",
    license: "MIT",
    src: "/media/mod-rs2-blocks.webp",
    alt: "Refined Storage 2 Disk Drive and storage blocks placed in world on standalone vanilla 1.21.1",
  },
  {
    id: "mekanism-heatgen",
    label: "Mekanism · Heat Generator",
    license: "MIT",
    repo: "mekanism",
    src: "/media/mod-mekanism-heatgen.webp",
    alt: "Mekanism Heat Generator screen outputting power on standalone vanilla 1.21.1",
  },
  {
    id: "mekanism-windgen",
    label: "Mekanism · Wind Generator",
    license: "MIT",
    src: "/media/mod-mekanism-windgen.webp",
    alt: "Mekanism Wind Generator turbine rendered in world on standalone vanilla 1.21.1",
  },
];

export function ModsShowcaseBeat() {
  const [videoMounted, setVideoMounted] = useState(false);

  useEffect(() => {
    setVideoMounted(true);
  }, []);

  return (
    <div className="stage-shell">
      <div className="home-media-grid-2" style={{ marginTop: 0 }}>
        {MOD_TILES.map((tile) => (
          <figure key={tile.id} className="home-media-fig">
            <div className="stage-frame">
              {tile.videoSrc && videoMounted ? (
                <LazyVideo
                  className="stage-media"
                  src={tile.videoSrc}
                  mp4Src={tile.videoMp4Src}
                  poster={tile.src}
                  width={1280}
                  height={720}
                  active
                  ariaLabel={tile.alt}
                />
              ) : (
                <img
                  className="stage-media"
                  src={tile.src}
                  alt={tile.alt}
                  width={1280}
                  height={720}
                  loading="lazy"
                  decoding="async"
                />
              )}
            </div>
            <figcaption className="home-mod-cap">
              <span className="home-mod-cap-title">{tile.label}</span>
              <span className="home-mod-cap-meta">
                <span>{tile.license}</span>
                {tile.pkg && (
                  <>
                    <span aria-hidden="true">·</span>
                    <Link href={`/api/?pkg=${tile.pkg}`} className="text-link">
                      <span>API</span>
                      <IconArrowRight size={12} />
                    </Link>
                  </>
                )}
                {tile.repo && (
                  <>
                    <span aria-hidden="true">·</span>
                    <a
                      href={`https://github.com/MarrowMC/${tile.repo}`}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="text-link"
                    >
                      <span>Source</span>
                      <IconArrowRight size={12} />
                    </a>
                  </>
                )}
              </span>
            </figcaption>
          </figure>
        ))}
      </div>

      <p className="hero-caption">
        Unofficial Blood ports under permissive licenses (MIT, CC0), running standalone on vanilla
        1.21.1.
      </p>
    </div>
  );
}
