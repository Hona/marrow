import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";

export type StageMode = "video" | "compare";

interface SiteStore {
  stageMode: StageMode;
  setStageMode: (m: StageMode) => void;
  compareLook: string;
  setCompareLook: (id: string) => void;
  paletteOpen: boolean;
  setPaletteOpen: (open: boolean | ((v: boolean) => boolean)) => void;
  playNonce: number;
  requestPlayDemo: () => void;
}

const StoreCtx = createContext<SiteStore | null>(null);

export function StoreProvider({ children }: { children: ReactNode }) {
  const [stageMode, setStageMode] = useState<StageMode>("video");
  const [compareLook, setCompareLook] = useState("solstice");
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [playNonce, setPlayNonce] = useState(0);

  const requestPlayDemo = useCallback(() => {
    setStageMode("video");
    setPlayNonce((n) => n + 1);
  }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setPaletteOpen((v) => !v);
        return;
      }
      if (e.key === "Escape") {
        setPaletteOpen(false);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  return (
    <StoreCtx.Provider
      value={{
        stageMode,
        setStageMode,
        compareLook,
        setCompareLook,
        paletteOpen,
        setPaletteOpen,
        playNonce,
        requestPlayDemo,
      }}
    >
      {children}
    </StoreCtx.Provider>
  );
}

export function useStore(): SiteStore {
  const ctx = useContext(StoreCtx);
  if (!ctx) throw new Error("useStore must be used inside StoreProvider");
  return ctx;
}
