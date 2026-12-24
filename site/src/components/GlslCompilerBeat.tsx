import { useState } from "react";
import { GLSL_VERIFIED_PACKS } from "../data/siteData";
import { Link } from "../lib/router";
import { PxArrowRight } from "./PixelIcons";

export function GlslCompilerBeat() {
  const [open, setOpen] = useState(false);

  return (
    <div>
      <div className="home-shader-note">
        <span>
          <strong>4</strong> external <span className="mono">.zip</span> shaderpacks run live on
          Minecraft 26.4.1 Vulkan via <span className="mono">BSZP</span> v1 (
          <strong>1,020/1,020</strong> stages lowered to Vulkan GLSL 450 and MSL 3.0 across 5 packs
          and 3 draw-uniform modes). Unsupported packs fail closed to vanilla with an exact
          diagnostic.
        </span>
        <span className="home-shader-note-actions">
          <button
            type="button"
            className="text-link"
            aria-expanded={open}
            onClick={() => setOpen((v) => !v)}
          >
            {open ? "Hide packs" : "View packs"}
          </button>
          <Link href="/docs/first-shaderpack-glsl/" className="text-link">
            <span>Docs</span>
            <PxArrowRight size={10} />
          </Link>
        </span>
      </div>

      {open && (
        <div className="home-shader-table-wrap">
          <table className="home-shader-table">
            <thead>
              <tr>
                <th>Pack</th>
                <th>26.4.1 status</th>
                <th className="is-num">Passes</th>
                <th className="is-num">Parity vs Iris 1.12.5</th>
              </tr>
            </thead>
            <tbody>
              {GLSL_VERIFIED_PACKS.map((pack) => (
                <tr key={pack.id}>
                  <td>{pack.name}</td>
                  <td>{pack.status}</td>
                  <td className="is-num">{pack.passes}</td>
                  <td className="is-num">{pack.parity}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
