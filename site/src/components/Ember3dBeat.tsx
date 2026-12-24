import { useEffect, useState } from "react";
import { LazyVideo } from "./LazyVideo";

export function Ember3dBeat() {
  const [videoMounted, setVideoMounted] = useState(false);

  useEffect(() => {
    setVideoMounted(true);
  }, []);

  return (
    <div className="stage-shell ember-3d-stage">
      <figure className="home-media-fig">
        <div className="stage-frame">
          {videoMounted ? (
            <LazyVideo
              className="stage-media"
              src="/media/ember-3d-reel.webm"
              mp4Src="/media/ember-3d-reel.mp4"
              poster="/media/ember-3d-reel-poster.webp"
              width={1280}
              height={720}
              active
              ariaLabel="Multi-part animated 3D Ember Relic construct rotating above an Ember Pedestal on standalone vanilla Minecraft 26.1.2"
            />
          ) : (
            <img
              className="stage-media"
              src="/media/ember-3d-reel-poster.webp"
              alt="Multi-part animated 3D Ember Relic construct rotating above an Ember Pedestal on standalone vanilla Minecraft 26.1.2"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          )}
        </div>
        <figcaption>
          Animated Ember Relic construct rotating above a pedestal (earlier Minecraft 26.1.2 capture).
        </figcaption>
      </figure>

      <div className="home-media-grid-2">
        <figure className="home-media-fig">
          <div className="stage-frame">
            <img
              className="stage-media"
              src="/media/standalone-armor-3d.webp"
              alt="Custom 3D Ember armor mounted on an armor stand with baked item-frame icons and custom pickaxe"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
          <figcaption>Wearable 3D armor, tools, and off-screen baked item icons.</figcaption>
        </figure>

        <figure className="home-media-fig">
          <div className="stage-frame">
            <img
              className="stage-media"
              src="/media/standalone-portal-tank.webp"
              alt="Translucent glowing Ember portal frame beside a glass molten fluid tank at sunset"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
          <figcaption>Translucent portal frame beside a live fluid tank.</figcaption>
        </figure>
      </div>
    </div>
  );
}