import { describe, expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import {
  CAP_DISPLAY_ORDER,
  CAP_PERMISSION_LABELS,
  capPermissionLabel,
  derivePermissionsFromCaps,
  ENGINE_CAPS,
  hasHostCaps,
  HOST_CAPS,
  isHostCap,
  isKnownCap,
  MARROW_CAPS,
  NO_EXTRA_PERMISSIONS_LABEL,
  resolveDisplayPermissions,
  resolveRegistryPermissions,
  sortCapsForDisplay,
} from "./capabilities";
import {
  getModFirstVersionBlocker,
  hasForbiddenBinaryExt,
  inspectMarrowArchive,
  inspectPackageBlood,
  isAllowedContentMcntPath,
  isAllowedReleaseUrl,
  MAX_ARCHIVE_ENTRIES,
  MAX_CONTENT_MCNT_BYTES,
  MAX_MANIFEST_BYTES,
  MCNT_HEADER_AND_DIR_BYTES,
  parseMarrowManifest,
  scanMcntBinary,
} from "./marrowArchive";
import { blake3Hex, inspectModArchive } from "./blake3";
import { MOD_CATEGORIES, MOD_CATEGORY_LABELS, MOD_SIDE_LABELS } from "../data/catalogSeed";

const REPO_ROOT = resolve(import.meta.dir, "..", "..", "..");

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[i] = c >>> 0;
  }
  return t;
})();

function crc32(buf: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

interface ZipSpec {
  name: string;
  data: string | Uint8Array;
  method?: number;
  rawComp?: Uint8Array;
  declaredUncomp?: number;
  declaredCrc?: number;
  flags?: number;
  extAttrs?: number;
  dataDescZeroLocal?: boolean;
  localName?: string;
}

function buildZip(
  entries: ZipSpec[],
  opts: { prefix?: Uint8Array; suffix?: Uint8Array; overrideCount?: number } = {}
): Uint8Array {
  const enc = new TextEncoder();
  const locals: Uint8Array[] = [];
  const centrals: Uint8Array[] = [];
  let offset = opts.prefix ? opts.prefix.byteLength : 0;
  if (opts.prefix) locals.push(opts.prefix);

  for (const e of entries) {
    const nameBytes = enc.encode(e.name);
    const localNameBytes = e.localName !== undefined ? enc.encode(e.localName) : nameBytes;
    const raw = typeof e.data === "string" ? enc.encode(e.data) : new Uint8Array(e.data);
    const method = e.method ?? 8;
    const comp = e.rawComp ?? (method === 8 ? Bun.deflateSync(raw) : raw);
    const uncompSize = e.declaredUncomp ?? raw.byteLength;
    const crc = e.declaredCrc ?? crc32(raw);
    const flags = e.flags ?? (e.dataDescZeroLocal ? 0x0008 : 0);

    const lfh = new Uint8Array(30 + localNameBytes.byteLength);
    const ldv = new DataView(lfh.buffer);
    ldv.setUint32(0, 0x04034b50, true);
    ldv.setUint16(4, 20, true);
    ldv.setUint16(6, flags, true);
    ldv.setUint16(8, method, true);
    ldv.setUint32(14, e.dataDescZeroLocal ? 0 : crc, true);
    ldv.setUint32(18, e.dataDescZeroLocal ? 0 : comp.byteLength, true);
    ldv.setUint32(22, e.dataDescZeroLocal ? 0 : uncompSize, true);
    ldv.setUint16(26, localNameBytes.byteLength, true);
    lfh.set(localNameBytes, 30);
    locals.push(lfh, comp);

    let ddLen = 0;
    if (e.dataDescZeroLocal) {
      const dd = new Uint8Array(16);
      const ddv = new DataView(dd.buffer);
      ddv.setUint32(0, 0x08074b50, true);
      ddv.setUint32(4, crc, true);
      ddv.setUint32(8, comp.byteLength, true);
      ddv.setUint32(12, uncompSize, true);
      locals.push(dd);
      ddLen = dd.byteLength;
    }

    const cdh = new Uint8Array(46 + nameBytes.byteLength);
    const cdv = new DataView(cdh.buffer);
    cdv.setUint32(0, 0x02014b50, true);
    cdv.setUint16(4, 0x0314, true);
    cdv.setUint16(6, 20, true);
    cdv.setUint16(8, flags, true);
    cdv.setUint16(10, method, true);
    cdv.setUint32(16, crc, true);
    cdv.setUint32(20, comp.byteLength, true);
    cdv.setUint32(24, uncompSize, true);
    cdv.setUint16(28, nameBytes.byteLength, true);
    cdv.setUint32(38, e.extAttrs ?? (e.name.endsWith("/") ? 0x41ed0000 : 0x81a40000), true);
    cdv.setUint32(42, offset, true);
    cdh.set(nameBytes, 46);
    centrals.push(cdh);

    offset += lfh.byteLength + comp.byteLength + ddLen;
  }

  const cdSize = centrals.reduce((s, b) => s + b.byteLength, 0);
  const count = opts.overrideCount ?? entries.length;
  const eocd = new Uint8Array(22);
  const edv = new DataView(eocd.buffer);
  edv.setUint32(0, 0x06054b50, true);
  edv.setUint16(8, count, true);
  edv.setUint16(10, count, true);
  edv.setUint32(12, cdSize, true);
  edv.setUint32(16, offset, true);

  const parts = [...locals, ...centrals, eocd, ...(opts.suffix ? [opts.suffix] : [])];
  const total = parts.reduce((s, b) => s + b.byteLength, 0);
  const out = new Uint8Array(total);
  let p = 0;
  for (const part of parts) {
    out.set(part, p);
    p += part.byteLength;
  }
  return out;
}

const EARSHOT_MANIFEST = `// Proximity voice chat manifest
Mod {
    id: "earshot"
    name: "Earshot"
    version: "0.0.1"
    side: .Both // server needs it too
    sdk: "^0.3.6"
    mc: ["26.4.1"]
    license: "MIT"
    repo: "https://github.com/G9Pedro/earshot"
    authors: ["G9Pedro"]
    caps: [.Hud, .Input, .Net, .WorldRead, .Save, .Audio, .Mic, .Render]
    hooks: [.Init, .Shutdown, .ClientTick, .ServerTick, .Hud2d, .NetC2s, .NetS2c]
    deps: []
}
`;

const CLEAN_PKG = `Package {
    name: "earshot"
    caps: []
    test_caps: [.Fs, .Net]
    // ffi: Ffi { symbols: ["ignored"] }
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", allow_ffi: false, caps: [] },
    ]
}
`;

describe("CAP_PERMISSION_LABELS and categories", () => {
  test("matches all 17 engine caps and 3 host caps in packages/core/manifest/caps.blood", () => {
    const src = readFileSync(resolve(REPO_ROOT, "packages/core/manifest/caps.blood"), "utf8");
    const fnStart = src.indexOf("pub fn cap_name(");
    const fnEnd = src.indexOf("\n}", fnStart);
    expect(fnStart).toBeGreaterThan(0);
    const body = src.slice(fnStart, fnEnd);
    const parsed: { bit: number; name: string }[] = [];
    for (const m of body.matchAll(/(\d+)u32\s*=>\s*"([A-Za-z0-9_]+)"/g)) {
      parsed.push({ bit: Number(m[1]), name: m[2] });
    }
    parsed.sort((a, b) => a.bit - b.bit);

    const isHostBit = (bit: number) => bit >= 16 && bit <= 18;
    const engineFromBlood = parsed.filter((x) => !isHostBit(x.bit)).map((x) => x.name);
    const hostFromBlood = parsed.filter((x) => isHostBit(x.bit)).map((x) => x.name);

    expect(ENGINE_CAPS.length).toBe(17);
    expect(Array.from<string>(ENGINE_CAPS)).toEqual(engineFromBlood);
    expect(Array.from<string>(HOST_CAPS)).toEqual(hostFromBlood);
    expect(MARROW_CAPS.length).toBe(20);
    expect(CAP_DISPLAY_ORDER.indexOf("Cache")).toBe(CAP_DISPLAY_ORDER.indexOf("Save") + 1);
    expect(new Set(CAP_DISPLAY_ORDER).size).toBe(MARROW_CAPS.length);

    const labels = new Set<string>();
    for (const cap of MARROW_CAPS) {
      expect(isKnownCap(cap)).toBe(true);
      const label = CAP_PERMISSION_LABELS[cap];
      expect(typeof label).toBe("string");
      expect(label.trim().length).toBeGreaterThan(0);
      expect(label.includes("\u2014")).toBe(false);
      labels.add(label);
    }
    expect(labels.size).toBe(MARROW_CAPS.length);
  });

  test("maps expected player-facing labels and never hides Mic", () => {
    expect(CAP_PERMISSION_LABELS.Mic).toBe("Use your microphone");
    expect(CAP_PERMISSION_LABELS.Audio).toBe("Play sound");
    expect(CAP_PERMISSION_LABELS.Files).toBe("Read mod config & read/write mod exports");
    expect(CAP_PERMISSION_LABELS.Net).toBe("Multiplayer sync");
    expect(CAP_PERMISSION_LABELS.WorldRead).toBe("Read nearby world");
    expect(CAP_PERMISSION_LABELS.WorldWrite).toBe("Change blocks & world");
    expect(CAP_PERMISSION_LABELS.Save).toBe("Save mod data");
    expect(CAP_PERMISSION_LABELS.Cache).toBe("Store local cache data");
    expect(CAP_PERMISSION_LABELS.Hud).toBe("On-screen UI");
    expect(CAP_PERMISSION_LABELS.Render).toBe("Graphics & effects");
    expect(CAP_PERMISSION_LABELS.Input).toBe("Keyboard & mouse input");
    expect(CAP_PERMISSION_LABELS.InputWrite).toBe("Control player input");
    expect(CAP_PERMISSION_LABELS.MenuWrite).toBe("Interact with open menus");
    expect(CAP_PERMISSION_LABELS.Machine).toBe("Machines & automation");
    expect(CAP_PERMISSION_LABELS.Host).toBe("Manage server & mods");
    expect(CAP_PERMISSION_LABELS.Assets).toBe("Read mod assets");
    expect(CAP_PERMISSION_LABELS.Gen).toBe("World generation");
    expect(CAP_PERMISSION_LABELS.Fs).toBe("Read & write PC files");
    expect(CAP_PERMISSION_LABELS.NetRaw).toBe("Direct internet access");
    expect(CAP_PERMISSION_LABELS.Process).toBe("Run external programs");

    const fromEmpty = resolveDisplayPermissions(["Hud", "Render", "Mic", "Audio"], []);
    expect(fromEmpty[0]).toBe("Use your microphone");
    expect(fromEmpty).toContain("Play sound");
    expect(fromEmpty).toContain("On-screen UI");
    expect(fromEmpty).toContain("Graphics & effects");

    const fromOmitted = resolveDisplayPermissions(["Mic"], undefined);
    expect(fromOmitted).toEqual(["Use your microphone"]);

    // Misleading author-supplied permissions cannot hide Mic when caps is present.
    const fromStale = resolveDisplayPermissions(["Mic", "Hud"], ["On-screen UI"]);
    expect(fromStale).toEqual(["Use your microphone", "On-screen UI"]);

    // Deduplicates and accepts a single leading dot.
    expect(derivePermissionsFromCaps([".Mic", "Mic", "Audio"])).toEqual([
      "Use your microphone",
      "Play sound",
    ]);
    expect(sortCapsForDisplay(["Assets", "Mic", "Fs"])).toEqual(["Fs", "Mic", "Assets"]);
  });

  test("handles empty caps, legacy entries without caps, unknown caps, and host caps", () => {
    expect(resolveDisplayPermissions([], ["Old label"])).toEqual([NO_EXTRA_PERMISSIONS_LABEL]);
    expect(resolveRegistryPermissions([], ["Old label"])).toEqual([]);
    expect(resolveDisplayPermissions(undefined, ["Legacy label"])).toEqual(["Legacy label"]);
    expect(resolveRegistryPermissions(undefined, ["Legacy label"])).toEqual(["Legacy label"]);
    expect(resolveDisplayPermissions(undefined, [])).toEqual([NO_EXTRA_PERMISSIONS_LABEL]);

    // Unknown future capability stays visible.
    expect(capPermissionLabel("Camera")).toBe("Camera");
    expect(derivePermissionsFromCaps(["Hud", "Camera"])).toEqual(["On-screen UI", "Camera"]);

    // Prototype properties are not treated as known capabilities.
    expect(isKnownCap("toString")).toBe(false);
    expect(isKnownCap("constructor")).toBe(false);

    expect(isHostCap("Fs")).toBe(true);
    expect(isHostCap(".NetRaw")).toBe(true);
    expect(isHostCap("Process")).toBe(true);
    expect(isHostCap("Mic")).toBe(false);
    expect(hasHostCaps(["Mic", "Net"])).toBe(false);
    expect(hasHostCaps(["Hud", "Process"])).toBe(true);
  });

  test("exposes all 8 registry categories and all 3 sides", () => {
    for (const cat of ["tech", "visuals", "utility", "library", "social", "world", "gameplay", "decoration"]) {
      expect((MOD_CATEGORIES as readonly string[]).includes(cat)).toBe(true);
      expect(MOD_CATEGORY_LABELS[cat as keyof typeof MOD_CATEGORY_LABELS].length).toBeGreaterThan(0);
    }
    expect(MOD_CATEGORIES.length).toBe(8);
    expect(MOD_SIDE_LABELS).toEqual({
      both: "Client & server",
      client: "Client only",
      server: "Server only",
    });
  });
});

describe("parseMarrowManifest", () => {
  test("parses earshot-like manifest with Mic, Audio, Net, comments, and optional fields", () => {
    const res = parseMarrowManifest(EARSHOT_MANIFEST);
    expect(res.ok).toBe(true);
    if (!res.ok) return;
    expect(res.manifest.kind).toBe("Mod");
    expect(res.manifest.id).toBe("earshot");
    expect(res.manifest.name).toBe("Earshot");
    expect(res.manifest.version).toBe("0.0.1");
    expect(res.manifest.side).toBe("both");
    expect(res.manifest.sdk).toBe("^0.3.6");
    expect(res.manifest.mc).toEqual(["26.4.1"]);
    expect(res.manifest.license).toBe("MIT");
    expect(res.manifest.repo).toBe("https://github.com/G9Pedro/earshot");
    expect(res.manifest.authors).toEqual(["G9Pedro"]);
    expect(res.manifest.caps).toEqual([
      "Hud",
      "Input",
      "Net",
      "WorldRead",
      "Save",
      "Audio",
      "Mic",
      "Render",
    ]);
  });

  test("parses all repository example and kit manifests", () => {
    const rels = [
      "examples/ember/marrow.blood",
      "examples/optic/marrow.blood",
      "examples/probe/marrow.blood",
      "examples/showcase/marrow.blood",
      "examples/siphon/marrow.blood",
      "examples/vitals/marrow.blood",
      "kits/studio/marrow.blood",
      "kits/vanilla/marrow.blood",
    ];
    for (const rel of rels) {
      const src = readFileSync(resolve(REPO_ROOT, rel), "utf8");
      const res = parseMarrowManifest(src);
      expect(res.ok, `${rel}: ${res.ok ? "" : res.error}`).toBe(true);
    }
  });

  test("handles BOM, CRLF, escaped strings, commas, .Client/.Server/.Both, Library, and defaults", () => {
    const src =
      "\uFEFF// leading comment\r\n" +
      'Mod {\r\n' +
      '  id: "quote-mod",\r\n' +
      '  name: "Say \\"hi\\" // not a comment \\\\ \\t\\n\\r\\0",\r\n' +
      '  version: "1.2.3-beta.1",\r\n' +
      '  side: .Client,\r\n' +
      '  mc: ["26.4.1", "26.4.2",],\r\n' +
      '  caps: [.Files, .Mic, .Files,],\r\n' +
      '  deps: ["echo", Dep { id: "vessel", req: "^0.1.0", },],\r\n' +
      '  optional_deps: ["jei"],\r\n' +
      '  keeps_state: true,\r\n' +
      '  has_jobs: true,\r\n' +
      '}\r\n// trailing comment\r\n';
    const res = parseMarrowManifest(src);
    expect(res.ok).toBe(true);
    if (!res.ok) return;
    expect(res.manifest.name).toBe('Say "hi" // not a comment \\ \t\n\r\0');
    expect(res.manifest.side).toBe("client");
    expect(res.manifest.caps).toEqual(["Files", "Mic"]);
    expect(res.manifest.deps).toEqual([
      { id: "echo", req: "*" },
      { id: "vessel", req: "^0.1.0" },
    ]);
    expect(res.manifest.keepsState).toBe(true);

    const tpOk = parseMarrowManifest('Mod { id: "peaks" version: "0.1.0" caps: [.Gen] terrain_preview: true }');
    expect(tpOk.ok).toBe(true);
    const tpFalse = parseMarrowManifest('Mod { id: "plain" version: "0.1.0" terrain_preview: false }');
    expect(tpFalse.ok).toBe(true);
    expect(parseMarrowManifest('Mod { id: "rain" version: "0.1.0" side: .Client include_c_tags: true }').ok).toBe(true);
    expect(parseMarrowManifest('Mod { id: "rain" version: "0.1.0" side: .Client include_c_tags: false }').ok).toBe(true);

    const srv = parseMarrowManifest('Mod { id: "guard" version: "0.2.0" side: .Server }');
    expect(srv.ok && srv.manifest.side).toBe("server");
    expect(srv.ok && srv.manifest.name).toBe("guard");

    const lib = parseMarrowManifest('Library { id: "echo" version: "0.0.1" }');
    expect(lib.ok && lib.manifest.kind).toBe("Library");
    expect(lib.ok && lib.manifest.side).toBe("both");
    expect(lib.ok && lib.manifest.caps).toEqual([]);
  });

  test("rejects malformed manifests with line numbers", () => {
    const badCases = [
      "",
      "Package { id: \"a\" version: \"0.1.0\" }",
      'Mod { version: "0.1.0" }',
      'Mod { id: "" version: "0.1.0" }',
      'Mod { id: "bad id" version: "0.1.0" }',
      'Mod { id: "../bad" version: "0.1.0" }',
      'Mod { id: "ok" }',
      'Mod { id: "ok" version: "0.1 0" }',
      'Mod { id: "ok" version: "0.1.0" side: .Dedicated }',
      'Mod { id: "ok" version: "0.1.0" side: "client" }',
      'Mod { id: "ok" version: "0.1.0" caps: [.NoSuchCap] }',
      'Mod { id: "ok" version: "0.1.0" caps: [Mic] }',
      'Mod { id: "ok" version: "0.1.0" bogus: "x" }',
      'Mod { id: "ok" id: "dup" version: "0.1.0" }',
      'Mod { id: "ok" version: "0.1.0" name: "unterminated }',
      'Mod { id: "ok" version: "0.1.0" name: "line\nbreak" }',
      'Mod { id: "ok" version: "0.1.0" name: "bad\\xescape" }',
      'Mod { id: "ok" version: "0.1.0" } extra',
      'Mod { id: "ok" version: "0.1.0" deps: ["a"] optional_deps: ["a"] }',
      'Mod { id: "ok" version: "0.1.0" deps: ["a", "a"] }',
      'Library { id: "ok" version: "0.1.0" kind: .Mod }',
      'Mod { id: "ok" version: "0.1.0" keeps_state: yes }',
      'Mod { id: "ok" version: "0.1.0" has_jobs: yes }',
      'Mod { id: "ok" version: "0.1.0" has_jobs: true has_jobs: true }',
      'Mod { id: "ok" version: "0.1.0" include_c_tags: yes }',
      'Mod { id: "ok" version: "0.1.0" include_c_tags: "true" }',
      'Mod { id: "ok" version: "0.1.0" include_c_tags: true include_c_tags: false }',
      'Mod { id: "ok" version: "0.1.0" caps: [.Gen] terrain_preview: yes }',
      'Mod { id: "ok" version: "0.1.0" caps: [.Gen] terrain_preview: true terrain_preview: false }',
      'Mod { id: "ok" version: "0.1.0" terrain_preview: true }',
      'Mod { id: "ok" version: "0.1.0" caps: [.WorldRead] terrain_preview: true }',
      'Mod { id: "ok" version: "0.1.0"',
    ];
    for (const src of badCases) {
      const res = parseMarrowManifest(src);
      expect(res.ok, `expected failure for: ${src}`).toBe(false);
      if (!res.ok) {
        expect(res.line).toBeGreaterThanOrEqual(1);
        expect(res.error.length).toBeGreaterThan(0);
      }
    }
  });

  test("handles every VALID_MOD_FIELDS entry in packages/core/manifest/parser.blood", () => {
    const parserSrc = readFileSync(resolve(REPO_ROOT, "packages/core/manifest/parser.blood"), "utf8");
    const match = parserSrc.match(/VALID_MOD_FIELDS:\s*str\s*=\s*"([^"]+)"/);
    expect(match).not.toBeNull();
    const validFields = match![1].split(",").map((s) => s.trim()).filter(Boolean);
    expect(validFields.length).toBeGreaterThan(0);
    expect(new Set(validFields).size).toBe(validFields.length);

    // Verify parseMarrowManifest's switch (key) matches VALID_MOD_FIELDS with no missing or stale cases.
    const archiveSrc = readFileSync(resolve(import.meta.dir, "marrowArchive.ts"), "utf8");
    const fnStart = archiveSrc.indexOf("export function parseMarrowManifest(");
    expect(fnStart).toBeGreaterThan(0);
    const switchStart = archiveSrc.indexOf("switch (key) {", fnStart);
    expect(switchStart).toBeGreaterThan(fnStart);
    const defaultPos = archiveSrc.indexOf("default:", switchStart);
    expect(defaultPos).toBeGreaterThan(switchStart);
    const switchBody = archiveSrc.slice(switchStart, defaultPos);
    const handledFields = [...switchBody.matchAll(/case "([a-z0-9_]+)":/g)].map((m) => m[1]);
    expect([...handledFields].sort()).toEqual([...validFields].sort());

    const sampleValues: Record<string, string> = {
      id: '"demo-mod"',
      name: '"Demo Mod"',
      version: '"1.2.3"',
      side: ".Both",
      mc: '["26.4.1"]',
      caps: "[.Hud, .Gen]",
      hooks: "[.Init, .ScreenLifecycle]",
      deps: '["echo"]',
      kind: ".Mod",
      provides: '["demo-api"]',
      optional_deps: '["jei"]',
      breaks: '["old-demo"]',
      license: '"MIT"',
      authors: '["Alice"]',
      repo: '"https://example.com/repo"',
      exports: '["demo.api"]',
      allow_caps: "[]",
      keeps_state: "true",
      has_jobs: "true",
      terrain_preview: "true",
      has_services: "true",
      sdk: '"^0.3.7"',
      description: '"A demo mod."',
      icon: '"assets/demo/icon.png"',
      homepage: '"https://example.com"',
      issues: '"https://example.com/issues"',
      parent: 'Parent { id: "suite", name: "Suite", description: "Parent", icon: "assets/s.png", badges: ["library"] }',
      badges: '["library", "deprecated", "modpack"]',
      links: '[Link { key: "modmenu.discord", url: "https://discord.gg/example" }, { key: "docs", url: "https://example.com/docs" }, ("wiki", "https://example.com/wiki",)]',
      contributors: '["Bob", Credit { name: "Carol", role: "Artist", email: "carol@example.com", homepage: "https://example.com/carol" }, { name: "Dan" }]',
      update_checker: "false",
      has_config_screen: "true",
      provides_config_for: '["helper_lib"]',
      namespaces: '["demo_ns"]',
      commands: '[Command { name: "demo", aliases: ["dm"], side: .Client, perm_level: 0u32, executable: true, children: ["status", Literal { name: "set", perm_level: 0x2, children: [Arg { name: "pct", kind: .Int, min: -10, max: 200, suggestions: ["50", "100"], executable: true }, Arg { name: "ratio", kind: .Double, min: 0.0, max: 1.5 }, Arg { name: "msg", kind: .Greedy, children: [] }] }] }]',
      client_config: '["volume", "key.talk", "a/b"]',
      include_c_tags: "true",
      keybinds: '[Keybind { id: "demo:config", category: "key.category.demo.main", default_key: 320, mods: [.Shift], context: .Universal }, Keybind { id: "demo:ping", category: "misc", key_type: .Mouse, default_key: 5 }]',
      data_packs: '["hard", "alt_1.0-beta"]',
    };
    expect(Object.keys(sampleValues).sort()).toEqual([...validFields].sort());

    const fullManifest = `Mod {\n${validFields.map((f) => `  ${f}: ${sampleValues[f]}`).join("\n")}\n}`;
    const fullRes = parseMarrowManifest(fullManifest);
    expect(fullRes.ok, fullRes.ok ? "" : fullRes.error).toBe(true);

    // Every field is rejected when duplicated, and unknown fields still fail closed.
    for (const field of validFields) {
      const dupRes = parseMarrowManifest(
        `Mod {\n${validFields.map((f) => `  ${f}: ${sampleValues[f]}`).join("\n")}\n  ${field}: ${sampleValues[field]}\n}`
      );
      expect(dupRes.ok, `expected duplicate failure for ${field}`).toBe(false);
      if (!dupRes.ok) expect(dupRes.error).toContain(`duplicate Mod field '${field}'`);
    }
    const unknownRes = parseMarrowManifest('Mod { id: "ok" version: "0.1.0" not_a_real_field: true }');
    expect(unknownRes.ok).toBe(false);
    if (!unknownRes.ok) expect(unknownRes.error).toContain("unknown Mod field 'not_a_real_field'");
  });

  test("validates synced metadata, config screen, command, and client_config fields", () => {
    const maxKeys = Array.from({ length: 1024 }, (_, i) => `"k${i}"`).join(", ");
    const maxDepthKey = Array.from({ length: 64 }, () => "a").join(".");
    const maxLenKey = "k".repeat(1024);
    const maxUtf8Key = "\u00e9".repeat(512);

    const good = [
      'Mod { id: "ok" version: "0.1.0" parent: "" }',
      'Mod { id: "ok" version: "0.1.0" parent: "suite/core" }',
      'Mod { id: "ok" version: "0.1.0" side: .Server has_config_screen: false provides_config_for: [] client_config: [] }',
      'Mod { id: "ok" version: "0.1.0" side: .Client caps: [.Hud] hooks: [.ScreenLifecycle] provides_config_for: ["other"] }',
      'Mod { id: "ok" version: "0.1.0" side: .Client commands: [Command { name: "ping" }] }',
      'Mod { id: "ok" version: "0.1.0" side: .Server commands: [Command { name: "ping", perm_level: 4u64, children: [Arg { name: "who", kind: .Selector }, Arg { name: "text", kind: .Quoted }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "bounds", children: [Arg { name: "n", kind: .Long, min: -9223372036854775808, max: 9223372036854775807 }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "pick", children: [Arg { name: "i", kind: .Ident, suggest: .Items }, Arg { name: "e", kind: .Ident, suggest: .Entities }, Arg { name: "p", kind: .Word, suggest: .Players }, Arg { name: "b", kind: .Ident, suggest: .Blocks, suggestions: ["minecraft:air"] }] }] }',
      'Mod { id: "earshot-1_0" version: "0.1.0" side: .Client client_config: ["volume", "_single", "search"] }',
      'Mod { id: "jei" version: "0.1.0" side: .Client client_config: ["theme"] }',
      `Mod { id: "${"a".repeat(64)}" version: "0.1.0" client_config: [${maxKeys}] }`,
      `Mod { id: "ok" version: "0.1.0" client_config: ["${maxDepthKey}", "${maxLenKey}", "${maxUtf8Key}"] }`,
    ];
    for (const src of good) {
      const res = parseMarrowManifest(src);
      expect(res.ok, res.ok ? "" : `${res.error} for ${src.slice(0, 100)}`).toBe(true);
    }

    const tooManyKeys = Array.from({ length: 1025 }, (_, i) => `"k${i}"`).join(", ");
    const tooDeepKey = Array.from({ length: 65 }, () => "a").join(".");
    const bad = [
      // Booleans and strings
      'Mod { id: "ok" version: "0.1.0" has_services: "true" }',
      'Mod { id: "ok" version: "0.1.0" update_checker: 1 }',
      'Mod { id: "ok" version: "0.1.0" has_config_screen: yes }',
      'Mod { id: "ok" version: "0.1.0" description: 123 }',
      'Mod { id: "ok" version: "0.1.0" icon: ["a.png"] }',
      'Mod { id: "ok" version: "0.1.0" homepage: true }',
      'Mod { id: "ok" version: "0.1.0" issues: .None }',
      // parent, badges, links, contributors
      'Mod { id: "ok" version: "0.1.0" parent: "../bad" }',
      'Mod { id: "ok" version: "0.1.0" parent: Link { key: "a", url: "b" } }',
      'Mod { id: "ok" version: "0.1.0" parent: Parent { name: "no-id" } }',
      'Mod { id: "ok" version: "0.1.0" parent: Parent { id: "s", extra: "x" } }',
      'Mod { id: "ok" version: "0.1.0" parent: Parent { id: "s", badges: ["nope"] } }',
      'Mod { id: "ok" version: "0.1.0" badges: ["featured"] }',
      'Mod { id: "ok" version: "0.1.0" badges: "library" }',
      'Mod { id: "ok" version: "0.1.0" links: [("", "https://example.com")] }',
      'Mod { id: "ok" version: "0.1.0" links: [Link { key: "wiki" }] }',
      'Mod { id: "ok" version: "0.1.0" links: [Link { key: "wiki", url: "https://example.com", extra: "x" }] }',
      'Mod { id: "ok" version: "0.1.0" links: [Other { key: "wiki", url: "https://example.com" }] }',
      'Mod { id: "ok" version: "0.1.0" contributors: [""] }',
      'Mod { id: "ok" version: "0.1.0" contributors: [Credit { role: "Artist" }] }',
      'Mod { id: "ok" version: "0.1.0" contributors: [Credit { name: "A", extra: "x" }] }',
      // has_config_screen, provides_config_for, namespaces
      'Mod { id: "ok" version: "0.1.0" side: .Server caps: [.Hud] hooks: [.ScreenLifecycle] has_config_screen: true }',
      'Mod { id: "ok" version: "0.1.0" side: .Client caps: [.Hud] has_config_screen: true }',
      'Mod { id: "ok" version: "0.1.0" side: .Client hooks: [.ScreenLifecycle] has_config_screen: true }',
      'Mod { id: "ok" version: "0.1.0" side: .Client provides_config_for: ["other"] }',
      'Mod { id: "ok" version: "0.1.0" side: .Client caps: [.Hud] hooks: [.ScreenLifecycle] provides_config_for: ["../bad"] }',
      'Mod { id: "ok" version: "0.1.0" namespaces: [""] }',
      'Mod { id: "ok" version: "0.1.0" namespaces: ["bad ns"] }',
      // commands
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "marrow" }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", aliases: ["mod"] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "bad name" }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", side: .Both }] }',
      'Mod { id: "ok" version: "0.1.0" side: .Client commands: [Command { name: "ok", side: .Server }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "i", suggest: .Biomes }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "i", suggest: .None }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "i", suggest: .Items, suggest: .Blocks }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Literal { name: "sub", suggest: .Items }] }] }',
      'Mod { id: "ok" version: "0.1.0" side: .Server commands: [Command { name: "ok", side: .Client }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", perm_level: 5 }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", perm_level: 1u8 }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "x", kind: .Literal }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "x", kind: .Unknown }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "x", kind: .Word, min: 0 }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "x", kind: .Int, min: 10, max: 5 }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Arg { name: "x", kind: .Greedy, children: ["after"] }] }] }',
      'Mod { id: "ok" version: "0.1.0" commands: [Command { name: "ok", children: [Literal { name: "x", min: 0 }] }] }',
      // client_config
      'Mod { id: "ok" version: "0.1.0" client_config: "vol" }',
      'Mod { id: "ok" version: "0.1.0" client_config: [1] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["vol", "vol"] }',
      `Mod { id: "ok" version: "0.1.0" client_config: [${tooManyKeys}] }`,
      `Mod { id: "ok" version: "0.1.0" client_config: ["${tooDeepKey}"] }`,
      `Mod { id: "ok" version: "0.1.0" client_config: ["${"k".repeat(1025)}"] }`,
      `Mod { id: "ok" version: "0.1.0" client_config: ["${"\u00e9".repeat(513)}"] }`,
      'Mod { id: "ok" version: "0.1.0" client_config: [""] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["__tmp"] }',
      'Mod { id: "ok" version: "0.1.0" client_config: [".lead"] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["trail."] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["a..b"] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["a=b"] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["a:b"] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["a//b"] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["a\uFEFFb"] }',
      'Mod { id: "ok" version: "0.1.0" client_config: ["jei.search"] }',
      'Mod { id: "jei" version: "0.1.0" client_config: ["open_category"] }',
      'Mod { id: "s" version: "0.1.0" side: .Server client_config: ["vol"] }',
      'Mod { id: "BadId" version: "0.1.0" client_config: ["vol"] }',
      'Mod { id: "marrow" version: "0.1.0" client_config: ["vol"] }',
      'Mod { id: "con" version: "0.1.0" client_config: ["vol"] }',
      'Mod { id: "a/b" version: "0.1.0" client_config: ["vol"] }',
      `Mod { id: "${"a".repeat(65)}" version: "0.1.0" client_config: ["vol"] }`,
    ];
    for (const src of bad) {
      const res = parseMarrowManifest(src);
      expect(res.ok, `expected failure for: ${src.slice(0, 100)}`).toBe(false);
    }
  });

  test("validates declarative keybinds field", () => {
    const maxKbs = Array.from({ length: 256 }, (_, i) => `Keybind { id: "ok:k${i}", category: "misc" }`).join(", ");
    const tooManyKbs = `${maxKbs}, Keybind { id: "ok:k256", category: "misc" }`;
    const ns64 = "a".repeat(64);
    const p128 = "b".repeat(128);

    const good = [
      'Mod { id: "ok" version: "0.1.0" side: .Server keybinds: [] }',
      'Mod { id: "jade" version: "0.1.0" side: .Client keybinds: [Keybind { id: "jade:config", category: "key.category.jade.jade", default_key: 320 }, Keybind { id: "jade:overlay", category: "key.categories.jade", default_key: 321, context: .InGame }, Keybind { id: "jade:details", category: "jade:jade", default_key: 340, context: .Universal }, Keybind { id: "jade:profile_1", category: "minecraft:misc" }, Keybind { id: "jade:hud/pin", category: "key.category.jade", default_key: 0x47, mods: [.Shift, .Ctrl, .Alt, .Super], context: .Gui }, Keybind { id: "jade:ping", category: "pingwheel.name", default_key: 5, key_type: .Mouse, mods: [.Alt], context: .Any }] }',
      `Mod { id: "ok" version: "0.1.0" keybinds: [${maxKbs}] }`,
      `Mod { id: "ok" version: "0.1.0" keybinds: [Keybind { id: "${ns64}:${p128}", category: "${p128}" }] }`,
      'Library { id: "lib" version: "0.1.0" keybinds: [Keybind { id: "lib:k", category: "misc", default_key: 0u32 }] }',
    ];
    for (const src of good) {
      const res = parseMarrowManifest(src);
      expect(res.ok, res.ok ? "" : `${res.error} for ${src.slice(0, 100)}`).toBe(true);
    }

    const bad = [
      'Mod { id: "x" version: "0.1.0" keybinds: "x:a" }',
      'Mod { id: "x" version: "0.1.0" keybinds: ["x:a"] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Command { id: "x:a", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", id: "x:b", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", extra: 1 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc" }, Keybind { id: "x:a", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a/b", category: "misc" }, Keybind { id: "x:a.b", category: "misc" }] }',
      `Mod { id: "x" version: "0.1.0" keybinds: [${tooManyKbs}] }`,
      `Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "${ns64}a:b", category: "misc" }] }`,
      `Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "a:${p128}b", category: "misc" }] }`,
      `Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "a:b", category: "${p128}b" }] }`,
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "bare", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "X:a", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:../a", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a=b", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "minecraft:jump", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "marrow:toggle", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "key.category." }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "key.category.a/b.c" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "key.categories." }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "x:a:b" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "Jade" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: -1 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: 4 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: 161 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: 314 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: 999 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", key_type: .Mouse }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", key_type: .Mouse, default_key: 0 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", key_type: .Mouse, default_key: 33 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", key_type: .Gamepad, default_key: 1 }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: 65, mods: [.Meta] }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: 65, mods: [.Shift, .Shift] }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: 0, mods: [.Shift] }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", context: .TextInput }] }',
      'Mod { id: "x" version: "0.1.0" side: .Server keybinds: [Keybind { id: "x:a", category: "misc" }] }',
      'Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc" }] side: .Server }',
    ];
    for (const src of bad) {
      const res = parseMarrowManifest(src);
      expect(res.ok, `expected failure for: ${src.slice(0, 100)}`).toBe(false);
    }

    // Exact GLFW-to-SDL3 key count: 117 mapped keys + 0 (unbound) = 118.
    let accepted = 0;
    for (let k = 0; k <= 400; k++) {
      if (parseMarrowManifest(`Mod { id: "x" version: "0.1.0" keybinds: [Keybind { id: "x:a", category: "misc", default_key: ${k} }] }`).ok) {
        accepted++;
      }
    }
    expect(accepted).toBe(118);
  });

  test("validates optional data_packs field", () => {
    const n64 = "a".repeat(64);
    const n65 = "a".repeat(65);
    const max32 = Array.from({ length: 32 }, (_, i) => `"p${i}"`).join(", ");
    const over33 = `${max32}, "p32"`;

    const good = [
      'Mod { id: "cli" version: "0.1.0" side: .Client data_packs: [] }',
      'Mod { id: "srv" version: "0.1.0" side: .Server data_packs: ["hard"] }',
      'Mod { id: "xpstorage" version: "0.1.0" side: .Both data_packs: ["hard", "alt_recipes-2.0", "console", "com0", "lpt10"] }',
      `Mod { id: "ok" version: "0.1.0" data_packs: ["${n64}"] }`,
      `Mod { id: "ok" version: "0.1.0" data_packs: [${max32}] }`,
    ];
    for (const src of good) {
      const res = parseMarrowManifest(src);
      expect(res.ok, res.ok ? "" : `${res.error} for ${src.slice(0, 100)}`).toBe(true);
    }

    const bad = [
      'Mod { id: "x" version: "0.1.0" data_packs: "hard" }',
      'Mod { id: "x" version: "0.1.0" data_packs: [1] }',
      'Mod { id: "x" version: "0.1.0" data_packs: [] data_packs: [] }',
      'Mod { id: "x" version: "0.1.0" data_packs: [""] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["."] }',
      'Mod { id: "x" version: "0.1.0" data_packs: [".."] }',
      'Mod { id: "x" version: "0.1.0" data_packs: [".hidden"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["trail."] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["a..b"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["a/b"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["../hard"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["a\\\\b"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["Hard"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["hard mode"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["a:b"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["con"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["nul.pack"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["com9"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["lpt1"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["hard", "hard"] }',
      `Mod { id: "x" version: "0.1.0" data_packs: ["${n65}"] }`,
      `Mod { id: "x" version: "0.1.0" data_packs: [${over33}] }`,
      'Mod { id: "x" version: "0.1.0" side: .Client data_packs: ["hard"] }',
      'Mod { id: "x" version: "0.1.0" data_packs: ["hard"] side: .Client }',
      'Mod { id: "BadId" version: "0.1.0" data_packs: ["hard"] }',
      'Mod { id: "ns/mod" version: "0.1.0" data_packs: ["hard"] }',
      'Mod { id: "file" version: "0.1.0" data_packs: ["hard"] }',
      'Mod { id: "marrow" version: "0.1.0" data_packs: ["hard"] }',
      'Mod { id: "minecraft" version: "0.1.0" data_packs: ["hard"] }',
    ];
    for (const src of bad) {
      expect(parseMarrowManifest(src).ok, `expected failure for: ${src.slice(0, 100)}`).toBe(false);
    }
  });
});

describe("inspectPackageBlood", () => {
  test("allows clean caps: [], test_caps, comments, strings, and allow_ffi: false", () => {
    const audit = inspectPackageBlood(
      CLEAN_PKG.replace('"marrow.blood"', '"marrow.blood", "ffi: true, caps: [.Fs]"')
    );
    expect(audit.needsPcAccess).toBe(false);
    expect(audit.reasons).toEqual([]);
    expect(audit.warnings).toEqual([]);
  });

  test("flags non-empty caps, dep caps, ffi, allow_ffi, malformed caps, and missing root caps", () => {
    const withCaps = inspectPackageBlood('Package { name: "x" caps: [.Fs, .Net] }');
    expect(withCaps.needsPcAccess).toBe(true);
    expect(withCaps.hasPrivilegedCaps).toBe(true);
    expect(withCaps.privilegedCaps).toEqual(["Fs", "Net"]);

    const withDepCaps = inspectPackageBlood(
      'Package { name: "x" caps: [] deps: [Dep { name: "y", caps: [.Process] }] }'
    );
    expect(withDepCaps.needsPcAccess).toBe(true);
    expect(withDepCaps.privilegedCaps).toEqual(["Process"]);

    const withFfi = inspectPackageBlood('Package { name: "x" caps: [] ffi: Ffi { symbols: [] } }');
    expect(withFfi.needsPcAccess).toBe(true);
    expect(withFfi.hasFfi).toBe(true);

    const withAllowFfi = inspectPackageBlood(
      'Package { name: "x" caps: [] deps: [Dep { name: "sys", allow_ffi: true, caps: [] }] }'
    );
    expect(withAllowFfi.needsPcAccess).toBe(true);
    expect(withAllowFfi.hasAllowFfi).toBe(true);

    const sneakyAllowFfi = inspectPackageBlood(
      'Package { name: "x" caps: [] deps: [Dep { name: "sys", allow_ffi: false || true, caps: [] }] }'
    );
    expect(sneakyAllowFfi.needsPcAccess).toBe(true);
    expect(sneakyAllowFfi.hasAllowFfi).toBe(true);

    const malformedCaps = inspectPackageBlood('Package { name: "x" caps: all }');
    expect(malformedCaps.needsPcAccess).toBe(true);
    expect(malformedCaps.hasPrivilegedCaps).toBe(true);

    const missingCaps = inspectPackageBlood('Package { name: "x" deps: [] }');
    expect(missingCaps.missingRootCaps).toBe(true);
    expect(missingCaps.warnings.length).toBe(1);
    expect(missingCaps.needsPcAccess).toBe(false);
  });
});

describe("inspectMarrowArchive", () => {
  test("reads deflated and stored .marrow archives and derives permissions", async () => {
    for (const method of [0, 8]) {
      const zip = buildZip([
        { name: "marrow.blood", data: EARSHOT_MANIFEST, method },
        { name: "package.blood", data: CLEAN_PKG, method },
        { name: "src/", data: "", method: 0 },
        { name: "src/lib.blood", data: "namespace earshot\n", method },
      ]);
      const res = await inspectMarrowArchive(zip);
      expect(res.ok, res.ok ? "" : res.error).toBe(true);
      if (!res.ok) return;
      expect(res.blake3).toMatch(/^[0-9a-f]{64}$/);
      expect(res.size).toBe(zip.byteLength);
      expect(res.entries).toBe(4);
      expect(res.manifest.id).toBe("earshot");
      expect(res.manifest.caps).toContain("Mic");
      expect(res.permissions[0]).toBe("Use your microphone");
      expect(res.permissions).toContain("Play sound");
      expect(res.permissions).toContain("Multiplayer sync");
      expect(res.needsPcAccess).toBe(false);
      expect(res.pcAccessReasons).toEqual([]);
      expect(res.warnings).toEqual([]);
    }
  });

  test("supports ZIP entries with data descriptor flag (0x0008)", async () => {
    const zip = buildZip([
      { name: "marrow.blood", data: EARSHOT_MANIFEST, method: 8, dataDescZeroLocal: true },
    ]);
    const res = await inspectMarrowArchive(zip);
    expect(res.ok, res.ok ? "" : res.error).toBe(true);
  });

  test("detects needs_pc_access from package.blood and host caps", async () => {
    const pkgZip = buildZip([
      { name: "marrow.blood", data: 'Mod { id: "demo" version: "0.1.0" mc: ["26.4.1"] caps: [.Hud] }' },
      { name: "sub/package.blood", data: 'Package { name: "sub" caps: [.Fs] ffi: Ffi { symbols: ["x"] } }' },
    ]);
    const pkgRes = await inspectMarrowArchive(pkgZip);
    expect(pkgRes.ok).toBe(true);
    if (pkgRes.ok) {
      expect(pkgRes.needsPcAccess).toBe(true);
      expect(pkgRes.pcAccessReasons.some((r) => r.includes("sub/package.blood") && r.includes(".Fs"))).toBe(true);
      expect(pkgRes.pcAccessReasons.some((r) => r.includes("ffi"))).toBe(true);
    }

    const hostZip = buildZip([
      { name: "marrow.blood", data: 'Mod { id: "demo" version: "0.1.0" mc: ["26.4.1"] caps: [.NetRaw] }' },
    ]);
    const hostRes = await inspectMarrowArchive(hostZip);
    expect(hostRes.ok).toBe(true);
    if (hostRes.ok) {
      expect(hostRes.needsPcAccess).toBe(true);
      expect(hostRes.permissions).toEqual(["Direct internet access"]);
    }

    const cacheZip = buildZip([
      { name: "marrow.blood", data: 'Mod { id: "lod" version: "0.1.0" mc: ["26.4.1"] caps: [.Cache, .Save] }' },
    ]);
    const cacheRes = await inspectMarrowArchive(cacheZip);
    expect(cacheRes.ok).toBe(true);
    if (cacheRes.ok) {
      expect(cacheRes.needsPcAccess).toBe(false);
      expect(cacheRes.permissions).toEqual(["Save mod data", "Store local cache data"]);
    }
  });

  test("rejects missing, malformed, non-UTF-8, and oversized marrow.blood", async () => {
    const missing = await inspectMarrowArchive(buildZip([{ name: "lib.blood", data: "namespace x" }]));
    expect(missing.ok).toBe(false);
    if (!missing.ok) expect(missing.error).toContain("marrow.blood");

    const malformed = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: 'Mod { id: "x" caps: [.Nope] }' }])
    );
    expect(malformed.ok).toBe(false);
    if (!malformed.ok) expect(malformed.error).toContain("Invalid marrow.blood");

    const badUtf8 = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: new Uint8Array([0xff, 0xfe, 0x00]), method: 0 }])
    );
    expect(badUtf8.ok).toBe(false);
    if (!badUtf8.ok) expect(badUtf8.error).toContain("UTF-8");

    const huge = " ".repeat(MAX_MANIFEST_BYTES + 1);
    const oversized = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: huge, method: 0 }])
    );
    expect(oversized.ok).toBe(false);
    if (!oversized.ok) expect(oversized.error).toContain("256 KiB");
  });

  test("rejects zip bombs (declared ratio and lying-header deflate stream)", async () => {
    const zeros = new Uint8Array(MAX_MANIFEST_BYTES + 65536);
    const comp = Bun.deflateSync(zeros);
    expect(zeros.byteLength).toBeGreaterThan(comp.byteLength * 100);

    // Declared ratio > 100x
    const declaredBomb = buildZip([
      { name: "marrow.blood", data: zeros, method: 8, rawComp: comp },
    ]);
    const r1 = await inspectMarrowArchive(declaredBomb);
    expect(r1.ok).toBe(false);
    if (!r1.ok) expect(r1.error).toContain("expansion ratio");

    // Lying header claims small uncompressed size, actual deflate stream expands far past it.
    const lyingBomb = buildZip([
      { name: "marrow.blood", data: zeros, method: 8, rawComp: comp, declaredUncomp: 64 },
    ]);
    const r2 = await inspectMarrowArchive(lyingBomb);
    expect(r2.ok).toBe(false);
    if (!r2.ok) expect(r2.error).toMatch(/limit|declared size|expansion ratio/);
  });

  test("rejects traversal, symlinks, special files, binaries, encryption, duplicates, and corrupt ZIPs", async () => {
    for (const badPath of [
      "../evil.blood",
      "a/../../evil.blood",
      "/abs.blood",
      "a\\b.blood",
      "a:b.blood",
      "a/./b.blood",
      "a//b.blood",
      "a /b.blood",
      "a./b.blood",
      "bad\0.blood",
    ]) {
      const res = await inspectMarrowArchive(
        buildZip([
          { name: "marrow.blood", data: EARSHOT_MANIFEST },
          { name: badPath, data: "x", method: 0 },
        ])
      );
      expect(res.ok, `expected rejection for path ${JSON.stringify(badPath)}`).toBe(false);
    }

    const symlink = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: EARSHOT_MANIFEST },
        { name: "link.blood", data: "target", method: 0, extAttrs: 0xa1ff0000 },
      ])
    );
    expect(symlink.ok).toBe(false);
    if (!symlink.ok) expect(symlink.error).toContain("Symlink");

    const fifo = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: EARSHOT_MANIFEST },
        { name: "pipe", data: "", method: 0, extAttrs: 0x11a40000 },
      ])
    );
    expect(fifo.ok).toBe(false);

    for (const bin of ["a.dll", "a.so", "libx.so.1.2", "a.dylib", "a.exe", "A.CLASS", "a.jar", "a.wasm", "a.dll."]) {
      expect(hasForbiddenBinaryExt(bin)).toBe(true);
      const res = await inspectMarrowArchive(
        buildZip([
          { name: "marrow.blood", data: EARSHOT_MANIFEST },
          { name: bin, data: "x", method: 0 },
        ])
      );
      expect(res.ok, `expected rejection for binary ${bin}`).toBe(false);
    }

    const encrypted = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: EARSHOT_MANIFEST, flags: 0x0001 }])
    );
    expect(encrypted.ok).toBe(false);

    const badMethod = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: EARSHOT_MANIFEST, method: 12, rawComp: new Uint8Array([1, 2]) }])
    );
    expect(badMethod.ok).toBe(false);

    const dup = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: EARSHOT_MANIFEST },
        { name: "MARROW.BLOOD", data: EARSHOT_MANIFEST },
      ])
    );
    expect(dup.ok).toBe(false);

    const collision = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: EARSHOT_MANIFEST },
        { name: "src", data: "x", method: 0 },
        { name: "src/a.blood", data: "y", method: 0 },
      ])
    );
    expect(collision.ok).toBe(false);

    const badCrc = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: EARSHOT_MANIFEST, method: 0, declaredCrc: 0xdeadbeef }])
    );
    expect(badCrc.ok).toBe(false);
    if (!badCrc.ok) expect(badCrc.error).toContain("CRC-32");

    const polyglot = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: EARSHOT_MANIFEST }], {
        prefix: new TextEncoder().encode("JUNK"),
      })
    );
    expect(polyglot.ok).toBe(false);

    const trailing = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", data: EARSHOT_MANIFEST }], {
        suffix: new TextEncoder().encode("TAIL"),
      })
    );
    expect(trailing.ok).toBe(false);

    const tooMany = await inspectMarrowArchive(
      buildZip([], { overrideCount: MAX_ARCHIVE_ENTRIES + 1 })
    );
    expect(tooMany.ok).toBe(false);
    if (!tooMany.ok) expect(tooMany.error).toContain("Too many");

    const localMismatch = await inspectMarrowArchive(
      buildZip([{ name: "marrow.blood", localName: "other0.blood", data: EARSHOT_MANIFEST, method: 0 }])
    );
    expect(localMismatch.ok).toBe(false);

    const notZip = await inspectMarrowArchive(new TextEncoder().encode("hello world, not a zip file at all"));
    expect(notZip.ok).toBe(false);

    const tiny = await inspectMarrowArchive(new Uint8Array([1, 2, 3]));
    expect(tiny.ok).toBe(false);
  });
  test("validates data-only content.mcnt placement, envelope, and BLAKE3 digest", async () => {
    const strides = [48, 88, 56, 48, 56, 40, 32, 32, 40, 40, 64, 48, 32, 32, 56, 32];
    const signMcnt = (buf: Uint8Array): Uint8Array => {
      const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
      dv.setBigUint64(16, BigInt(buf.length), true);
      const inp = new Uint8Array(buf.length - 32);
      inp.set(buf.subarray(0, 32), 0);
      inp.set(buf.subarray(64), 32);
      const hex = blake3Hex(inp);
      for (let i = 0; i < 32; i++) buf[32 + i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
      return buf;
    };
    const makeEmptyMcnt = (extra = 0): Uint8Array => {
      const buf = new Uint8Array(MCNT_HEADER_AND_DIR_BYTES + extra);
      const dv = new DataView(buf.buffer);
      dv.setUint32(0, 0x4d434e54, true);
      dv.setUint32(4, 1, true);
      dv.setUint32(8, 1, true);
      dv.setUint32(12, 16, true);
      for (let t = 0; t < 16; t++) dv.setUint32(64 + t * 16 + 8, strides[t], true);
      return signMcnt(buf);
    };

    const validMcnt = makeEmptyMcnt();
    expect(scanMcntBinary(validMcnt).errs).toEqual([]);
    expect(isAllowedContentMcntPath("content.mcnt")).toBe(true);
    expect(isAllowedContentMcntPath("mods/alpha/content.mcnt")).toBe(true);
    expect(isAllowedContentMcntPath("CONTENT.MCNT")).toBe(false);
    expect(isAllowedContentMcntPath("sub/content.mcnt")).toBe(false);
    expect(isAllowedContentMcntPath("mods/.hidden/content.mcnt")).toBe(false);
    expect(isAllowedContentMcntPath("mods/a/b/content.mcnt")).toBe(false);
    expect(isAllowedContentMcntPath("other.mcnt")).toBe(false);

    // Valid stored and deflated root content.mcnt on a Mod archive.
    for (const method of [0, 8]) {
      const ok = await inspectMarrowArchive(
        buildZip([
          { name: "marrow.blood", data: EARSHOT_MANIFEST, method },
          { name: "content.mcnt", data: validMcnt, method },
        ])
      );
      expect(ok.ok, ok.ok ? "" : ok.error).toBe(true);
      if (ok.ok) {
        expect(ok.contentMcnt?.length).toBe(1);
        expect(ok.contentMcnt?.[0].entry).toBe("content.mcnt");
        expect(ok.contentMcnt?.[0].bytes).toBe(320);
        expect(ok.contentMcnt?.[0].coreRecords).toBe(0);
      }
    }

    // Valid Pack sub-mod content.mcnt; rejects root and orphan sub-mod content.mcnt.
    const packMan = 'Pack { id: "suite" version: "0.1.0" mc: ["26.4.1"] }';
    const subMan = 'Mod { id: "alpha" version: "0.1.0" mc: ["26.4.1"] }';
    const packOk = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: packMan },
        { name: "mods/alpha/marrow.blood", data: subMan },
        { name: "mods/alpha/content.mcnt", data: validMcnt },
      ])
    );
    expect(packOk.ok).toBe(true);

    const packRoot = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: packMan },
        { name: "content.mcnt", data: validMcnt },
      ])
    );
    expect(packRoot.ok).toBe(false);

    const packOrphan = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: packMan },
        { name: "mods/alpha/content.mcnt", data: validMcnt },
      ])
    );
    expect(packOrphan.ok).toBe(false);

    // Rejects misplaced/wrong-case/directory .mcnt on Mod archives.
    for (const badName of ["CONTENT.MCNT", "sub/content.mcnt", "extra.mcnt", "mods/alpha/content.mcnt", "content.mcnt/"]) {
      const r = await inspectMarrowArchive(
        buildZip([
          { name: "marrow.blood", data: EARSHOT_MANIFEST },
          { name: badName, data: badName.endsWith("/") ? "" : validMcnt, method: 0 },
        ])
      );
      expect(r.ok, badName).toBe(false);
    }

    // Rejects bad magic, bad version, unknown flags, trailing bytes, tampered digest, inactive ext_off, unknown MEXT tag, and oversized.
    const badMagic = validMcnt.slice();
    badMagic[0] ^= 0xff;
    expect(scanMcntBinary(badMagic).errs[0]).toContain("bad magic");

    const badVer = validMcnt.slice();
    new DataView(badVer.buffer).setUint32(4, 2, true);
    expect(scanMcntBinary(signMcnt(badVer)).errs[0]).toContain("version");

    const badFlag = validMcnt.slice();
    new DataView(badFlag.buffer).setUint32(8, 1 | (1 << 17), true);
    expect(scanMcntBinary(signMcnt(badFlag)).errs[0]).toContain("unknown header flag");

    const trailing = new Uint8Array(validMcnt.length + 4);
    trailing.set(validMcnt);
    expect(scanMcntBinary(trailing).errs[0]).toContain("trailing bytes");

    const tampered = validMcnt.slice();
    tampered[32] ^= 1;
    expect(scanMcntBinary(tampered).errs[0]).toContain("digest mismatch");

    const badExtOff = validMcnt.slice();
    new DataView(badExtOff.buffer).setUint32(64 + 12, 320, true);
    expect(scanMcntBinary(signMcnt(badExtOff)).errs[0]).toContain("ext_off");

    const unkMext = makeEmptyMcnt(48);
    const mdv = new DataView(unkMext.buffer);
    mdv.setUint32(8, 1 | (1 << 16), true);
    mdv.setUint32(64 + 13 * 16 + 12, 336, true);
    mdv.setUint32(336, 0x5458454d, true);
    mdv.setUint16(340, 1, true);
    mdv.setUint16(342, 1, true);
    mdv.setUint32(352, 0x4c495645, true); // "EVIL"
    mdv.setUint32(356, 320, true);
    mdv.setUint32(360, 16, true);
    mdv.setUint16(364, 1, true);
    expect(scanMcntBinary(signMcnt(unkMext)).errs[0]).toContain("unknown MEXT");

    // MVBL v1 (0x4C42564D) is an allowed MEXT tag.
    mdv.setUint32(352, 0x4c42564d, true);
    expect(scanMcntBinary(signMcnt(unkMext)).errs).toEqual([]);

    expect(scanMcntBinary(new Uint8Array(MAX_CONTENT_MCNT_BYTES + 1)).errs[0]).toContain("exceeds maximum size");

    const badArchive = await inspectMarrowArchive(
      buildZip([
        { name: "marrow.blood", data: EARSHOT_MANIFEST },
        { name: "content.mcnt", data: tampered },
      ])
    );
    expect(badArchive.ok).toBe(false);

    // Assets .zip (requireManifest = false) rejects .mcnt.
    const assetWithMcnt = buildZip([{ name: "content.mcnt", data: validMcnt }]);
    expect(inspectModArchive(assetWithMcnt, false).ok).toBe(false);
  });
});

describe("mod submission first-version gate", () => {
  test("isAllowedReleaseUrl matches registry HTTPS host rules", () => {
    expect(isAllowedReleaseUrl("https://github.com/you/vein/releases/download/v0.0.1/vein-0.0.1.marrow")).toBe(true);
    expect(isAllowedReleaseUrl("https://codeberg.org/you/vein/releases/download/v0.0.1/vein-0.0.1.marrow")).toBe(true);
    expect(isAllowedReleaseUrl("https://gitlab.com/you/vein/-/releases/v0.0.1/downloads/vein-0.0.1.marrow")).toBe(true);
    expect(isAllowedReleaseUrl("  https://GITHUB.COM/you/vein/releases/download/v0.0.1/a.marrow  ")).toBe(true);

    for (const bad of [
      "",
      "   ",
      "not-a-url",
      "http://github.com/you/vein/releases/download/v0.0.1/a.marrow",
      "https://github.com:443/you/vein/releases/download/v0.0.1/a.marrow",
      "https://user:pass@github.com/you/vein/a.marrow",
      "https://example.com/you/vein/a.marrow",
      "https://github.com",
      "https://github.com/",
    ]) {
      expect(isAllowedReleaseUrl(bad)).toBe(false);
    }
  });

  test("getModFirstVersionBlocker blocks empty versions until archive and URL are valid", () => {
    const goodUrl = "https://github.com/you/vein/releases/download/v0.0.1/vein-0.0.1.marrow";

    expect(
      getModFirstVersionBlocker({
        readingFile: true,
        hasBadFile: false,
        hasValidArchive: true,
        downloadUrl: goodUrl,
        version: "0.0.1",
      })?.label
    ).toBe("Reading .marrow...");

    expect(
      getModFirstVersionBlocker({
        readingFile: false,
        hasBadFile: true,
        hasValidArchive: false,
        downloadUrl: goodUrl,
        version: "0.0.1",
      })?.label
    ).toBe("Fix .marrow file");

    const empty = getModFirstVersionBlocker({
      readingFile: false,
      hasBadFile: false,
      hasValidArchive: false,
      downloadUrl: "",
      version: "0.0.1",
    });
    expect(empty?.label).toBe("Drop .marrow to verify");
    expect(empty?.hint).toContain("first version");

    const urlOnly = getModFirstVersionBlocker({
      readingFile: false,
      hasBadFile: false,
      hasValidArchive: false,
      downloadUrl: goodUrl,
      version: "0.0.1",
    });
    expect(urlOnly?.label).toBe("Drop .marrow to verify");
    expect(urlOnly?.hint).toContain("empty versions");

    const archiveOnly = getModFirstVersionBlocker({
      readingFile: false,
      hasBadFile: false,
      hasValidArchive: true,
      downloadUrl: "",
      version: "0.2.0",
    });
    expect(archiveOnly?.label).toBe("Add release URL");
    expect(archiveOnly?.hint).toContain("v0.2.0");

    const badUrl = getModFirstVersionBlocker({
      readingFile: false,
      hasBadFile: false,
      hasValidArchive: true,
      downloadUrl: "http://example.com/vein.marrow",
      version: "0.0.1",
    });
    expect(badUrl?.label).toBe("Fix release URL");

    expect(
      getModFirstVersionBlocker({
        readingFile: false,
        hasBadFile: false,
        hasValidArchive: true,
        downloadUrl: goodUrl,
        version: "0.0.1",
      })
    ).toBeNull();
  });
});
