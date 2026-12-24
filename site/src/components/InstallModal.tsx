import { useEffect, useState } from "react";
import { MOD_BY_ID } from "../data/catalogData";
import { IconArrowRight, IconCheck, IconCopy } from "./Icons";

export interface InstallTarget {
  kind: "mod" | "pack" | "shader";
  id: string;
  name: string;
  modIds: readonly string[];
  cliCommand: string;
  deepLink: string;
}

/**
 * Launcher handoff dialog for `marrow://` URL hooks.
 * Never downloads or installs automatically: the user clicks Open in Marrow,
 * and the launcher asks for confirmation before fetching missing files.
 */
export function InstallModal({
  target,
  onClose,
}: {
  target: InstallTarget;
  onClose: () => void;
}) {
  const [launched, setLaunched] = useState(false);
  const [copied, setCopied] = useState(false);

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

  return (
    <div
      className="modal-backdrop"
      role="dialog"
      aria-modal="true"
      aria-labelledby="install-modal-title"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div className="modal-panel">
        <div className="modal-head">
          <div>
            <h2 className="modal-title" id="install-modal-title">
              {isPack ? `Play ${target.name}` : `Install ${target.name}`}
            </h2>
            <p className="modal-sub">
              {launched
                ? "Your browser should ask to open Marrow. Confirm inside the launcher to start."
                : target.kind === "shader"
                  ? "Adds to your shared Bloodstream library so it works in every pack. Nothing installs until you confirm."
                  : "Opens the Marrow launcher. Nothing downloads until you confirm, and mods already on your PC are skipped."}
            </p>
          </div>
          <button type="button" className="modal-close" onClick={onClose} aria-label="Close">
            &times;
          </button>
        </div>

        {isPack && (
          <div className="modal-list">
            {target.modIds.map((id) => {
              const mod = MOD_BY_ID[id];
              if (!mod) return null;
              return (
                <div className="modal-list-row" key={id}>
                  <span>{mod.name}</span>
                  <span className="mod-row-end tnum">v{mod.version}</span>
                </div>
              );
            })}
          </div>
        )}

        <a
          href={target.deepLink}
          className="btn btn-primary"
          onClick={() => setLaunched(true)}
        >
          {launched ? "Try opening Marrow again" : "Open in Marrow"}
          <IconArrowRight size={14} />
        </a>

        <div>
          <div className="modal-note" style={{ marginBottom: 6 }}>
            No launcher yet? Run in your terminal
          </div>
          <div className="modal-cmd">
            <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
              {target.cliCommand}
            </span>
            <button
              type="button"
              className="whisper"
              onClick={copyCmd}
              aria-label="Copy command"
              title="Copy command"
            >
              {copied ? <IconCheck size={13} /> : <IconCopy size={13} />}
            </button>
          </div>
        </div>

        <div className="modal-foot">
          <span className="modal-note" title={target.deepLink}>
            Marrow never auto-installs or auto-updates.
          </span>
          <a
            href="https://github.com/MarrowMC/marrow"
            target="_blank"
            rel="noopener noreferrer"
            className="modal-note"
            style={{ textDecoration: "underline", textUnderlineOffset: 2 }}
          >
            Get Marrow
          </a>
        </div>
      </div>
    </div>
  );
}