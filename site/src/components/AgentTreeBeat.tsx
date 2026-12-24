import { useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { AGENT_UI_TREE_NODES, SHOWCASE_DIFF_RECEIPT, type AgentUiTreeNode } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { CopyButton } from "./Primitives";
import { SplitCompare, type SplitMedia } from "./SplitCompare";

type AgentMode = "tree" | "diff";

const MCP_SNIPPET = `marrow mcp --game-dir .marrow/run
marrow drive tree --json
marrow drive act click theme_toggle`;

const BASELINE_MEDIA: SplitMedia = {
  src: SHOWCASE_DIFF_RECEIPT.baselineSrc,
  alt: "Baseline dark-slate Minecraft UI showcase frame at 1280x720",
};

const DIFF_MEDIA: SplitMedia = {
  src: SHOWCASE_DIFF_RECEIPT.diffSrc,
  alt: "marrow diff-png 5x crimson pixel diff mask comparing dark and light showcase frames",
};

function boxZIndex(node: AgentUiTreeNode, isActive: boolean): number {
  if (node.role === "panel") return 2;
  return isActive ? 4 : 3;
}

function resolveNodeCommand(node: AgentUiTreeNode): string {
  if (node.command.startsWith("marrow drive tree --filter ")) {
    return "marrow drive tree --json";
  }
  if (node.command.startsWith("marrow drive act type ")) {
    return `marrow drive act click ${node.id}`;
  }
  return node.command;
}

export function AgentTreeBeat() {
  const uid = useId();
  const [mode, setMode] = useState<AgentMode>("tree");
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const optionRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const [selectedId, setSelectedId] = useState<string>(
    () => AGENT_UI_TREE_NODES.find((n) => n.id === "theme_toggle")?.id ?? AGENT_UI_TREE_NODES[0]?.id ?? ""
  );
  const [hoveredId, setHoveredId] = useState<string | null>(null);

  const mcpHtml = useMemo(() => highlightCode(MCP_SNIPPET, "shell"), []);

  const selectedNode = AGENT_UI_TREE_NODES.find((n) => n.id === selectedId) ?? AGENT_UI_TREE_NODES[0];
  const activeId = hoveredId ?? selectedId;
  const activeNode = AGENT_UI_TREE_NODES.find((n) => n.id === activeId) ?? AGENT_UI_TREE_NODES[0];
  const activeCommand = activeNode ? resolveNodeCommand(activeNode) : "";
  const isTree = mode === "tree";

  const onModeKeyDown = (e: KeyboardEvent<HTMLButtonElement>) => {
    if (e.key === "ArrowRight" || e.key === "ArrowLeft" || e.key === "Home" || e.key === "End") {
      e.preventDefault();
      const nextIdx = e.key === "Home" ? 0 : e.key === "End" ? 1 : isTree ? 1 : 0;
      setMode(nextIdx === 0 ? "tree" : "diff");
      tabRefs.current[nextIdx]?.focus();
    }
  };

  const onOptionKeyDown = (e: KeyboardEvent<HTMLButtonElement>, index: number) => {
    const count = AGENT_UI_TREE_NODES.length;
    if (count === 0) return;
    let nextIdx: number | null = null;
    if (e.key === "ArrowDown") nextIdx = (index + 1) % count;
    else if (e.key === "ArrowUp") nextIdx = (index - 1 + count) % count;
    else if (e.key === "Home") nextIdx = 0;
    else if (e.key === "End") nextIdx = count - 1;
    if (nextIdx === null) return;
    e.preventDefault();
    const nextNode = AGENT_UI_TREE_NODES[nextIdx];
    if (!nextNode) return;
    setHoveredId(null);
    setSelectedId(nextNode.id);
    optionRefs.current[nextIdx]?.focus();
  };

  const changedPct = ((SHOWCASE_DIFF_RECEIPT.changedPixels / SHOWCASE_DIFF_RECEIPT.totalPixels) * 100).toFixed(2);

  return (
    <div className="stage-shell agent-stage">
      <div className="stage-bar agent-stage-bar">
        <div className="tabs agent-stage-tabs" role="tablist" aria-label="AI agent inspection mode">
          <button
            ref={(el) => {
              tabRefs.current[0] = el;
            }}
            id={`${uid}-tab-tree`}
            type="button"
            role="tab"
            className="tab"
            tabIndex={isTree ? 0 : -1}
            aria-selected={isTree}
            aria-controls={`${uid}-panel-tree`}
            data-active={isTree}
            onClick={() => setMode("tree")}
            onKeyDown={onModeKeyDown}
          >
            Semantic UI tree
          </button>
          <button
            ref={(el) => {
              tabRefs.current[1] = el;
            }}
            id={`${uid}-tab-diff`}
            type="button"
            role="tab"
            className="tab"
            tabIndex={!isTree ? 0 : -1}
            aria-selected={!isTree}
            aria-controls={`${uid}-panel-diff`}
            data-active={!isTree}
            onClick={() => setMode("diff")}
            onKeyDown={onModeKeyDown}
          >
            5x pixel diff
          </button>
        </div>

        <div style={{ display: "inline-flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
          {isTree ? (
            <span className="stage-meta-quiet">7 MCP tools · {AGENT_UI_TREE_NODES.length} nodes</span>
          ) : (
            <span className="stage-meta-quiet">MAE {SHOWCASE_DIFF_RECEIPT.maePct.toFixed(5)}%</span>
          )}
        </div>
      </div>

      <div
        id={`${uid}-panel-tree`}
        role="tabpanel"
        aria-labelledby={`${uid}-tab-tree`}
        className="agent-stage-grid reload-split"
        hidden={!isTree}
      >
        {activeNode ? (
          <>
            <div className="agent-stage-visual" style={{ display: "flex", flexDirection: "column", gap: 12, minWidth: 0 }}>
              <div
                className="stage-frame agent-stage-frame"
                role="region"
                aria-label="Interactive semantic UI bounding boxes on 1280x720 showcase frame"
                onMouseLeave={() => setHoveredId(null)}
              >
                <img
                  className="stage-media"
                  src={SHOWCASE_DIFF_RECEIPT.baselineSrc}
                  alt="Standalone dark-slate Minecraft UI showcase with inspectable semantic UI bounding boxes"
                  width={SHOWCASE_DIFF_RECEIPT.width}
                  height={SHOWCASE_DIFF_RECEIPT.height}
                  loading="lazy"
                  decoding="async"
                  draggable={false}
                />

                {AGENT_UI_TREE_NODES.map((node) => {
                  const isActive = node.id === activeNode.id;
                  return (
                    <div
                      key={node.id}
                      aria-hidden="true"
                      className={`agent-stage-box ${isActive ? "is-active" : ""}`}
                      data-active={isActive}
                      data-role={node.role}
                      onMouseEnter={() => setHoveredId(node.id)}
                      onMouseLeave={() => setHoveredId((prev) => (prev === node.id ? null : prev))}
                      onClick={() => setSelectedId(node.id)}
                      style={{
                        position: "absolute",
                        left: `${node.pct.left}%`,
                        top: `${node.pct.top}%`,
                        width: `${node.pct.width}%`,
                        height: `${node.pct.height}%`,
                        zIndex: boxZIndex(node, isActive),
                        padding: 0,
                        border: 0,
                        borderRadius: 0,
                        cursor: "pointer",
                        background: isActive ? "var(--ink-soft)" : "transparent",
                        boxShadow: isActive
                          ? "inset 0 0 0 2px var(--ink), 0 0 0 1px rgba(7, 7, 7, 0.72)"
                          : "inset 0 0 0 1px rgba(242, 242, 239, 0.24)",
                      }}
                    >
                      {isActive && (
                        <span
                          className="agent-stage-box-tag mono"
                          style={{
                            position: "absolute",
                            left: 0,
                            top: node.pct.top < 8 ? "calc(100% + 4px)" : "auto",
                            bottom: node.pct.top < 8 ? "auto" : "calc(100% + 4px)",
                            padding: "2px 6px",
                            borderRadius: 0,
                            background: "var(--ink)",
                            color: "var(--ink-fg)",
                            fontSize: 10,
                            lineHeight: "14px",
                            whiteSpace: "nowrap",
                            pointerEvents: "none",
                          }}
                        >
                          {node.id}
                        </span>
                      )}
                    </div>
                  );
                })}
              </div>

              <div className="code-wrap agent-stage-cmd">
                <div className="code-bar">
                  <code
                    className="code-lang"
                    style={{ minWidth: 0, flex: "1 1 auto", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}
                    title={activeCommand}
                  >
                    {activeCommand}
                  </code>
                  <CopyButton text={activeCommand} ariaLabel={`Copy command for ${activeNode.id}`} />
                </div>
                <pre className="code-pre" style={{ padding: "12px 14px", fontSize: 12, lineHeight: 1.6 }}>
                  <code dangerouslySetInnerHTML={{ __html: mcpHtml }} />
                </pre>
              </div>
            </div>

            <div className="code-wrap reload-code agent-stage-tree" role="region" aria-label="Semantic UI tree JSON nodes">
              <div className="code-bar">
                <span className="code-lang">marrow drive tree --json</span>
                <span className="reload-pipe-tag mono tnum">
                  [{activeNode.rect.x}, {activeNode.rect.y}, {activeNode.rect.w}, {activeNode.rect.h}]
                </span>
              </div>

              <div
                className="agent-stage-nodes"
                role="listbox"
                aria-label="Inspectable UI nodes"
                onMouseLeave={() => setHoveredId(null)}
                style={{ display: "flex", flexDirection: "column", flex: "1 1 auto", overflowY: "auto" }}
              >
                {AGENT_UI_TREE_NODES.map((node, index) => {
                  const isActive = node.id === activeNode.id;
                  const isSelected = node.id === selectedNode?.id;
                  return (
                    <button
                      key={node.id}
                      ref={(el) => {
                        optionRefs.current[index] = el;
                      }}
                      type="button"
                      role="option"
                      tabIndex={isSelected ? 0 : -1}
                      aria-selected={isSelected}
                      className={`agent-stage-node mono tnum ${isActive ? "is-active" : ""}`}
                      data-active={isActive}
                      onMouseEnter={() => setHoveredId(node.id)}
                      onMouseLeave={() => setHoveredId((prev) => (prev === node.id ? null : prev))}
                      onFocus={() => setSelectedId(node.id)}
                      onClick={() => setSelectedId(node.id)}
                      onKeyDown={(e) => onOptionKeyDown(e, index)}
                      style={{
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "space-between",
                        gap: 8,
                        width: "100%",
                        padding: "7px 10px",
                        borderBottom: "1px solid var(--line-weak)",
                        textAlign: "left",
                        fontSize: 11,
                        lineHeight: "18px",
                        background: isActive ? "var(--surface-1)" : "transparent",
                        color: isActive ? "var(--fg)" : "var(--fg-2)",
                        boxShadow: isActive ? "inset 2px 0 0 var(--ink)" : "none",
                        cursor: "pointer",
                      }}
                    >
                      <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap", minWidth: 0 }}>
                        <span className="tk-p">{"{ "}</span>
                        <span className="tk-k">&quot;id&quot;</span>
                        <span className="tk-p">: </span>
                        <span className="tk-s">&quot;{node.id}&quot;</span>
                        <span className="tk-p">, </span>
                        <span className="tk-k">&quot;role&quot;</span>
                        <span className="tk-p">: </span>
                        <span className="tk-t">&quot;{node.role}&quot;</span>
                        {node.value ? (
                          <>
                            <span className="tk-p">, </span>
                            <span className="tk-s">&quot;{node.value}&quot;</span>
                          </>
                        ) : null}
                        <span className="tk-p">{" }"}</span>
                      </span>
                      <span className="bench-mini-meta mono tnum" style={{ flexShrink: 0 }}>
                        {node.rect.w}x{node.rect.h}
                      </span>
                    </button>
                  );
                })}
              </div>

              <p className="reload-foot">
                Hover or click any box or JSON row to sync coordinates. Active label:{" "}
                <strong style={{ color: "var(--fg)", fontWeight: 500 }}>{activeNode.label}</strong> ({activeNode.role}).
              </p>
            </div>
          </>
        ) : null}
      </div>

      <div
        id={`${uid}-panel-diff`}
        role="tabpanel"
        aria-labelledby={`${uid}-tab-diff`}
        className="agent-stage-diff"
        hidden={isTree}
      >
        <SplitCompare
          framed
          active={!isTree}
          left={BASELINE_MEDIA}
          right={DIFF_MEDIA}
          leftLabel="Baseline"
          rightLabel="marrow diff-png · 5x crimson"
          width={SHOWCASE_DIFF_RECEIPT.width}
          height={SHOWCASE_DIFF_RECEIPT.height}
          defaultSplit={52}
          ariaLabel="Compare Baseline showcase frame with marrow diff-png 5x crimson mask. Drag or press arrow keys."
        />

        <div className="bench-card bench-compact-card agent-stage-receipt" role="region" aria-label="Pixel diff receipt">
          <div className="bench-size-grid" style={{ marginTop: 0 }}>
            <div className="bench-mini-row">
              <span className="bench-mini-meta">Mean absolute error</span>
              <span className="mono tnum" style={{ fontSize: 14, color: "var(--fg)", fontWeight: 500 }}>
                MAE {SHOWCASE_DIFF_RECEIPT.maePct.toFixed(5)}%
              </span>
              <span className="bench-mini-meta">Same-theme CI gate {SHOWCASE_DIFF_RECEIPT.thresholdPct}%</span>
            </div>
            <div className="bench-mini-row">
              <span className="bench-mini-meta">Changed pixels</span>
              <span className="mono tnum" style={{ fontSize: 14, color: "var(--fg)", fontWeight: 500 }}>
                {SHOWCASE_DIFF_RECEIPT.changedPixels.toLocaleString("en-US")} /{" "}
                {SHOWCASE_DIFF_RECEIPT.totalPixels.toLocaleString("en-US")} px
              </span>
              <span className="bench-mini-meta tnum">{changedPct}% of 1280x720 frame</span>
            </div>
            <div className="bench-mini-row">
              <span className="bench-mini-meta">RMSE / max channel delta</span>
              <span className="mono tnum" style={{ fontSize: 14, color: "var(--fg)", fontWeight: 500 }}>
                {SHOWCASE_DIFF_RECEIPT.rmse.toFixed(2)} · {SHOWCASE_DIFF_RECEIPT.maxChannelDelta}
              </span>
              <span className="bench-mini-meta">Dark vs light showcase frame</span>
            </div>
            <div className="bench-mini-row">
              <span className="bench-mini-meta">Silent headless runner</span>
              <span className="mono" style={{ fontSize: 13, color: "var(--fg)", fontWeight: 500 }}>
                marrow diff-png
              </span>
              <span className="bench-mini-meta">ALSOFT_DRIVERS=null</span>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}