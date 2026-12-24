import { useEffect, useState } from "react";
import { PxArrowRight } from "./PixelIcons";
import { mediaSrcSet, mediaThumb } from "../data/catalogSeed";
import { LazyVideo } from "./LazyVideo";

interface ModTile {
  readonly id: string;
  readonly label: string;
  readonly license: string;
  /** Repository under github.com/MarrowMC. */
  readonly repo?: string;
  readonly src: string;
  readonly alt: string;
  readonly videoSrc?: string;
  readonly videoMp4Src?: string;
}

const MOD_TILES: readonly ModTile[] = [
  {
    id: "workshop-dolly",
    label: "All five together",
    license: "MIT / CC0",
    src: "/media/workshop-dolly-poster.webp",
    videoSrc: "/media/workshop-dolly.webm",
    videoMp4Src: "/media/workshop-dolly.mp4",
    alt: "Ender IO, Refined Storage 2, Mekanism, and LaserIO running together in a shader-lit workshop on Marrow (Minecraft 1.21.1)",
  },
  {
    id: "laserio",
    label: "LaserIO",
    license: "MIT",
    repo: "laserio",
    src: "/media/laserio-beams-loop-poster.webp",
    videoSrc: "/media/laserio-beams-loop.webm",
    videoMp4Src: "/media/laserio-beams-loop.mp4",
    alt: "LaserIO 3D laser nodes and dual-core beams running on Marrow",
  },
  {
    id: "enderio-smelter",
    label: "Ender IO · Alloy Smelter",
    license: "CC0",
    repo: "enderio",
    src: "/media/mod-enderio-smelter.webp",
    alt: "Ender IO Alloy Smelter screen with energy bar and JEI overlay on Marrow (Minecraft 1.21.1)",
  },
  {
    id: "rs2-grid",
    label: "Refined Storage 2 · Grid",
    license: "MIT",
    repo: "refinedstorage",
    src: "/media/mod-rs2-grid.webp",
    alt: "Refined Storage 2 Grid screen with search input and stored items on Marrow (Minecraft 1.21.1)",
  },
  {
    id: "mekanism-heatgen",
    label: "Mekanism · Heat Generator",
    license: "MIT",
    repo: "mekanism",
    src: "/media/mod-mekanism-heatgen.webp",
    alt: "Mekanism Heat Generator screen outputting power on Marrow (Minecraft 1.21.1)",
  },
  {
    id: "jei",
    label: "JEI",
    license: "MIT",
    repo: "jei",
    src: "/media/mod-jei-overlay.webp",
    alt: "JEI item index overlay beside the survival inventory on Marrow (Minecraft 1.21.1)",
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
                  poster={mediaThumb(tile.src)}
                  width={1280}
                  height={720}
                  active
                  ariaLabel={tile.alt}
                />
              ) : (
                <img
                  className="stage-media"
                  src={mediaThumb(tile.src)}
                  srcSet={mediaSrcSet(tile.src)}
                  sizes="(min-width: 760px) 520px, calc(100vw - 48px)"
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
                      <PxArrowRight size={10} />
                    </a>
                  </>
                )}
              </span>
            </figcaption>
          </figure>
        ))}
      </div>

      <p className="hero-caption">
        Captured on an earlier Marrow build (Minecraft 1.21.1; current releases target 26.4.1). Each port lives in its own repo under{" "}
        <a href="https://github.com/MarrowMC" target="_blank" rel="noopener noreferrer" className="text-link">
          github.com/MarrowMC
        </a>
        .
      </p>
    </div>
  );
}
