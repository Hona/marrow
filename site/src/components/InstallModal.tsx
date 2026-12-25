import { useEffect, useState, useSyncExternalStore } from "react";
import { emptySubscribe, isMacDesktop } from "../lib/launcherFeed";
import { Link } from "../lib/router";
import { MOD_BY_ID, SHADER_BY_ID, SIGNATURE_SHADER_BY_ID } from "../data/catalogData";
import { lookupOwn } from "../lib/sharedPack";
import { PxCheck, PxClose, PxCopy } from "./PixelIcons";

const getServerIsMac = () => false;

export interface InstallTarget {
  kind: "mod" | "pack" | "shader";
  id: string;
  name: string;
  modIds: readonly string[];
  shaderIds?: readonly string[];
  cliCommand: string;
  deepLink: string;
  subtitle?: string;
}

export function InstallModal({
  target,
  onClose,
}: {
  target: InstallTarget;
  onClose: () => void;
}) {
  const [launched, setLaunched] = useState(false);
  const [copied, setCopied] = useState(false);
  const isMac = useSyncExternalStore(emptySubscribe, isMacDesktop, getServerIsMac);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const copyCmd = async () => {
    try {
      await navigator.clipboard.writeText(target.cliCommand);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1600);
    } catch {
      // Clipboard blocked in restricted contexts.
    }
  };

  const isPack = target.kind === "pack";
  const isSharedPack =
    target.deepLink === "marrow://install/shared" || target.deepLink.startsWith("marrow://install/shared?");
  const isShaderLook =
    target.deepLink === "marrow://install/shader-look" ||
    target.deepLink.startsWith("marrow://install/shader-look?");
  const launcherNote = isShaderLook
    ? "Shared shader settings cannot be imported into Marrow Launcher yet. Install Bloodstream below and copy the settings from the page."
    : isMac
      ? isSharedPack
        ? "On macOS, copy and paste this page link into Marrow Launcher, or run the CLI command below (installs mods and look shaders)."
        : "On macOS, add it from Browse inside Marrow Launcher, or run the CLI command below."
      : null;
  const subtitle =
    launched && launcherNote === null
      ? "Your browser should ask to open Marrow. Confirm inside the launcher."
      : target.subtitle
        ? target.subtitle
        : isShaderLook
          ? "Custom Bloodstream Look for Minecraft 26.4.1."
          : target.kind === "shader"
            ? "Adds to your shared Bloodstream library for every pack."
            : isMac
              ? "For Minecraft 26.4.1 (Marrow Launcher or PrismLauncher)."
              : "Open in Marrow Launcher, or run the CLI command below for Minecraft 26.4.1 (PrismLauncher).";

  return (
    <div
      className="mc-modal-backdrop"
      role="dialog"
      aria-modal="true"
      aria-labelledby="install-modal-title"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div className="mc-modal">
        <div className="mc-modal-head">
          <div>
            <h2 className="mc-modal-title" id="install-modal-title">
              {isPack ? `Play ${target.name}` : `Install ${target.name}`}
            </h2>
            <p className="mc-modal-sub">{subtitle}</p>
          </div>
          <button
            type="button"
            className="mc-btn mc-btn-sm mc-btn-icon"
            onClick={onClose}
            aria-label="Close"
          >
            <PxClose size={10} />
          </button>
        </div>

        {isPack && (target.modIds.length > 0 || (target.shaderIds?.length ?? 0) > 0) && (
          <div className="mc-well mc-modal-list">
            {target.modIds.map((id) => {
              const mod = lookupOwn(MOD_BY_ID, id);
              return (
                <div className="mc-modal-row" key={id}>
                  <span style={{ minWidth: 0, overflow: "hidden", textOverflow: "ellipsis" }}>
                    {mod ? mod.name : id}
                  </span>
                  <span style={{ color: "var(--mc-ink-3)", fontSize: 12, whiteSpace: "nowrap", flexShrink: 0 }}>
                    {mod ? `v${mod.version}` : "Registry lookup"}
                  </span>
                </div>
              );
            })}
            {(target.shaderIds ?? []).map((id) => {
              const shader = lookupOwn(SIGNATURE_SHADER_BY_ID, id) ?? lookupOwn(SHADER_BY_ID, id);
              return (
                <div className="mc-modal-row" key={`shader:${id}`}>
                  <span style={{ minWidth: 0, overflow: "hidden", textOverflow: "ellipsis" }}>
                    {shader ? shader.name : id}
                  </span>
                  <span style={{ color: "var(--mc-ink-3)", fontSize: 12, whiteSpace: "nowrap", flexShrink: 0 }}>
                    {shader ? "Shader" : "Shader (lookup)"}
                  </span>
                </div>
              );
            })}
          </div>
        )}

        {launcherNote !== null ? (
          <p className="mc-modal-note">{launcherNote}</p>
        ) : (
          <a
            href={target.deepLink}
            className="mc-btn mc-btn-primary"
            onClick={() => setLaunched(true)}
          >
            {launched ? "Open Marrow again" : "Open in Marrow"}
          </a>
        )}

        <div className="mc-cmd-slot">
          <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
            {target.cliCommand}
          </span>
          <button
            type="button"
            className="mc-btn mc-btn-sm mc-btn-icon"
            onClick={copyCmd}
            aria-label="Copy command"
            title={copied ? "Copied" : "Copy command"}
          >
            {copied ? <PxCheck size={11} /> : <PxCopy size={12} />}
          </button>
        </div>

        <div className="mc-modal-foot">
          <span>Nothing installs until you confirm.</span>
          <Link href="/download/" onClick={onClose}>
            Get Marrow
          </Link>
        </div>
      </div>
    </div>
  );
}