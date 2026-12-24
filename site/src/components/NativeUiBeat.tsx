import { mediaSrcSet, mediaThumb } from "../data/catalogSeed";
import { SplitCompare, type SplitMedia } from "./SplitCompare";

const STAGE_SIZES = "(min-width: 1120px) 1056px, calc(100vw - 48px)";

const LIGHT_STONE_PANE: SplitMedia = {
  src: mediaThumb("/media/standalone-showcase-light.webp"),
  srcSet: mediaSrcSet("/media/standalone-showcase-light.webp"),
  sizes: STAGE_SIZES,
  alt: "Classic light stone Minecraft-native UI running on standalone vanilla 26.1.2",
};

const DARK_SLATE_PANE: SplitMedia = {
  src: mediaThumb("/media/standalone-showcase-dark.webp"),
  srcSet: mediaSrcSet("/media/standalone-showcase-dark.webp"),
  sizes: STAGE_SIZES,
  alt: "Dark slate Minecraft-native UI running on standalone vanilla 26.1.2",
};

export function NativeUiBeat() {
  return (
    <div className="stage-shell native-ui-stage">
      <SplitCompare
        framed
        left={LIGHT_STONE_PANE}
        right={DARK_SLATE_PANE}
        leftLabel="Light stone"
        rightLabel="Dark slate"
        defaultSplit={29.5}
        width={1280}
        height={720}
        ariaLabel="Compare light stone and dark slate native Minecraft UI themes. Drag or press arrow keys."
      />

      <p className="hero-caption">
        Light stone and dark slate panels snapped to the pixel grid, using Minecraft&apos;s own font.
      </p>
    </div>
  );
}