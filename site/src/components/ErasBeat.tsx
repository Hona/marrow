import { SplitCompare, type SplitMedia } from "./SplitCompare";

const LEFT_PANE: SplitMedia = {
  src: "/media/era-1710-factory-grid.webp",
  alt: "Refined Storage 2 Grid holding Vibrant Alloy smelted by Ender IO alongside JEI on unmodified vanilla Minecraft 1.7.10 (Java 8, no Forge)",
};

const RIGHT_PANE: SplitMedia = {
  src: "/media/era-2612-factory-grid.webp",
  alt: "Refined Storage 2 Grid holding Vibrant Alloy smelted by Ender IO alongside JEI on unmodified vanilla Minecraft 26.1.2 (Java 25)",
};

export function ErasBeat() {
  return (
    <div className="stage-shell era-beat">
      <SplitCompare
        framed
        left={LEFT_PANE}
        right={RIGHT_PANE}
        leftLabel="1.7.10 · Java 8"
        rightLabel="26.1.2 · Java 25"
        defaultSplit={50}
        width={1280}
        height={720}
        ariaLabel="Compare the same 18-mod cross-mod factory running live on unmodified vanilla Minecraft 1.7.10 and 26.1.2. Drag or press arrow keys."
      />

      <p className="hero-caption">
        Same 18-mod cross-mod factory running live in world on unmodified vanilla 1.7.10 (Java 8,
        zero Forge) and 26.1.2 (Java 25, FFM).
      </p>
    </div>
  );
}