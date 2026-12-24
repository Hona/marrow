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
          <strong>1,020/1,020</strong> stages across 5 packs (3 draw-uniform modes) lower to Vulkan
          GLSL 450 and Metal 3 MSL 3.0 with <span className="mono">BSZP</span> v1 bundles;{" "}
          <strong>1,200/1,200</strong> pass pairs (<strong>2,400/2,400</strong> stages) pass{" "}
          <span className="mono">glslangValidator</span> at GLSL 330/410 Core.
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
                <th className="is-num">Shadow</th>
                <th className="is-num">Core 330 &amp; 410</th>
                <th>Runtime</th>
              </tr>
            </thead>
            <tbody>
              {GLSL_VERIFIED_PACKS.map((pack) => (
                <tr key={pack.id}>
                  <td>{pack.name}</td>
                  <td className="is-num">{pack.shadowResPx.toLocaleString("en-US")} px</td>
                  <td className="is-num">Linked</td>
                  <td>{pack.status}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
