package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Unit tests for strict {@link BszpBundle} ({@code BSZP} v1 and {@code BSUV} v1) decoding. */
public final class BszpBundleTest {
    private static int checks;

    private BszpBundleTest() {}

    private static void check(boolean cond, String what) {
        if (!cond) {
            throw new AssertionError("FAIL: " + what);
        }
        checks++;
    }

    private static void expectReject(Runnable r, String what) {
        try {
            r.run();
        } catch (IllegalArgumentException | NullPointerException expected) {
            checks++;
            return;
        }
        throw new AssertionError("FAIL: expected rejection for " + what);
    }

    private static byte[] minimalPngHeader(int w, int h) {
        byte[] png = new byte[33];
        byte[] sig = { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };
        System.arraycopy(sig, 0, png, 0, 8);
        putBe32(png, 8, 13);
        png[12] = 'I'; png[13] = 'H'; png[14] = 'D'; png[15] = 'R';
        putBe32(png, 16, w);
        putBe32(png, 20, h);
        png[24] = 8; // bit depth
        png[25] = 6; // RGBA
        return png;
    }

    private static void putBe32(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    private static final class Writer {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        void u8(int v) { out.write(v & 0xFF); }
        void u16(int v) { out.write(v & 0xFF); out.write((v >>> 8) & 0xFF); }
        void u32(int v) {
            out.write(v & 0xFF);
            out.write((v >>> 8) & 0xFF);
            out.write((v >>> 16) & 0xFF);
            out.write((v >>> 24) & 0xFF);
        }
        void u64(long v) { u32((int) v); u32((int) (v >>> 32)); }
        void f32(float v) { u32(Float.floatToRawIntBits(v)); }
        void str(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            u32(b.length);
            out.write(b, 0, b.length);
        }
        void blob(byte[] b) {
            u32(b.length);
            out.write(b, 0, b.length);
        }
        byte[] finishBszp() {
            byte[] b = out.toByteArray();
            putLe32(b, 8, b.length);
            return b;
        }
    }

    private static byte[] buildSampleBundle(byte[] pngBytes, int drawBytes, int fieldOff, int fieldSize, int memberOff) {
        Writer w = new Writer();
        w.u32(BszpBundle.BSZP_MAGIC);
        w.u32(BszpBundle.BSZP_VERSION);
        w.u32(0); // patched
        w.u32(BszpBundle.FLAG_HAS_SHADOW | BszpBundle.FLAG_SEPARATE_AO | BszpBundle.FLAG_SHADOW_HW_FILTER0);
        w.u32(2); // passes
        w.u32(1); // block_ids
        w.u32(1); // custom_textures
        w.u32(2); // custom_uniforms

        w.str("test-pack");
        w.str("HIGH");

        // Scalar directives (40 B).
        w.u32(2048);
        w.f32(192.0f);
        w.f32(-30.0f);
        w.f32(2.0f);
        w.f32(0.8f);
        w.f32(600.0f);
        w.f32(200.0f);
        w.f32(10.0f);
        w.f32(1.0f);
        w.u32(256);

        // Render-target tables (488 B).
        for (int i = 0; i < 16; i++) {
            w.u16(i == 0 ? BszpBundle.FMT_R11F_G11F_B10F : (i == 1 ? BszpBundle.FMT_RGBA8_SNORM : BszpBundle.FMT_RGBA8));
        }
        w.u16(0xFFFD); // clear all except colortex1
        w.u16(0x0003); // mipmap colortex0, colortex1
        for (int i = 0; i < 16; i++) {
            w.f32(i == 0 ? 0.25f : 0.0f);
            w.f32(0.5f);
            w.f32(0.75f);
            w.f32(1.0f);
        }
        w.u16(BszpBundle.FMT_RGBA8);
        w.u16(BszpBundle.FMT_RGBA16);
        for (int i = 0; i < 16; i++) {
            if (i == 1) {
                w.u8(BszpBundle.SIZE_RELATIVE); w.u8(0); w.u8(0); w.u8(0);
                w.f32(0.5f); w.f32(0.5f);
            } else if (i == 2) {
                w.u8(BszpBundle.SIZE_FIXED); w.u8(0); w.u8(0); w.u8(0);
                w.u32(128); w.u32(64);
            } else {
                w.u8(BszpBundle.SIZE_FULL); w.u8(0); w.u8(0); w.u8(0);
                w.u32(0); w.u32(0);
            }
        }

        // Pass 0: gbuffers_terrain (TERRAIN_PULL_264, PUSH_CONSTANT, struct marrow_Fog).
        w.str("gbuffers_terrain");
        w.u8(BszpBundle.KIND_GBUFFER);
        w.u8(BszpBundle.VERTEX_MODE_TERRAIN_PULL_264);
        w.u8(2);
        w.u8(0); w.u8(1);
        for (int i = 2; i < 8; i++) w.u8(0xFF);
        w.u16(0);
        w.u8(BszpBundle.BLEND_ENABLED);
        w.u16(BszpBundle.GL_BLEND_SRC_ALPHA);
        w.u16(BszpBundle.GL_BLEND_ONE_MINUS_SRC_ALPHA);
        w.u16(BszpBundle.GL_BLEND_ONE);
        w.u16(BszpBundle.GL_BLEND_ZERO);
        w.u8(BszpBundle.ALPHA_GREATER);
        w.f32(0.1f);
        w.u32(0);  // ubo_binding
        w.u32(64); // ubo_bytes
        w.u8(3);   // VS+FS
        w.u8(BszpBundle.DRAW_PUSH_CONSTANT);
        w.u32(-1);
        w.u32(drawBytes);
        w.u8(1);
        w.u32(2); // terrain_vbuf_binding
        w.u32(3); // block_id_lut_binding
        w.u32(4); // total_bindings
        w.u8(0);  // pass_flags

        // uniform_fields (2): cloudHeight with default, marrow_Fog struct.
        w.u32(2);
        w.str("cloudHeight");
        w.u8(BszpBundle.TYPE_FLOAT); w.u8(0); w.u8(0); w.u8(3);
        w.u32(fieldOff); w.u32(fieldSize); w.u32(1); w.u32(0);
        w.u8(1); w.str("192.0");
        w.u32(0);

        w.str("marrow_Fog");
        w.u8(BszpBundle.TYPE_STRUCT); w.u8(0); w.u8(0); w.u8(2);
        w.u32(16); w.u32(32); w.u32(1); w.u32(0);
        w.u8(0); w.str("");
        w.u32(2);
        w.str("color"); w.u8(BszpBundle.TYPE_VEC4); w.u8(0);
        w.u32(0); w.u32(16); w.u32(1); w.u32(0);
        w.str("density"); w.u8(BszpBundle.TYPE_FLOAT); w.u8(0);
        w.u32(memberOff); w.u32(4); w.u32(1); w.u32(0);

        // draw_fields (1): marrow_mvp.
        w.u32(1);
        w.str("marrow_mvp");
        w.u8(BszpBundle.TYPE_MAT4); w.u8(0); w.u8(1); w.u8(1);
        w.u32(0); w.u32(64); w.u32(1); w.u32(16);
        w.u8(0); w.str("");
        w.u32(0);

        // samplers (1).
        w.u32(1);
        w.str("gtexture"); w.u32(1); w.u8(BszpBundle.SAMPLER_2D); w.u8(0); w.u8(2);

        // vs_inputs (1).
        w.u32(1);
        w.str("marrow_ChunkPosition"); w.u32(0); w.u32(1); w.u8(BszpBundle.TYPE_IVEC3); w.u32(1);

        w.str("#version 450\nvoid main() { gl_Position = vec4(0.0); }\n");
        w.str("#version 450\nlayout(location=0) out vec4 o;\nvoid main() { o = vec4(1.0); }\n");

        // Pass 1: final (FULLSCREEN_QUAD, DRAW_NONE, no UBO).
        w.str("final");
        w.u8(BszpBundle.KIND_FINAL);
        w.u8(BszpBundle.VERTEX_MODE_FULLSCREEN_QUAD);
        w.u8(0);
        for (int i = 0; i < 8; i++) w.u8(0xFF);
        w.u16(0);
        w.u8(BszpBundle.BLEND_DEFAULT);
        w.u16(0); w.u16(0); w.u16(0); w.u16(0);
        w.u8(BszpBundle.ALPHA_OFF);
        w.f32(0.0f);
        w.u32(-1); w.u32(0); w.u8(0);
        w.u8(BszpBundle.DRAW_NONE); w.u32(-1); w.u32(0); w.u8(0);
        w.u32(-1); w.u32(-1); w.u32(0); w.u8(0);
        w.u32(0); w.u32(0); w.u32(0); w.u32(0);
        w.str("#version 450\nvoid main() {}\n");
        w.str("#version 450\nvoid main() {}\n");

        // Section 2: block_id_entries.
        w.str("minecraft:water");
        w.u16(10008);

        // Section 3: custom_textures.
        w.str("composite");
        w.str("colortex7");
        w.u8(1);
        w.u8(1);
        w.blob(pngBytes);

        // Section 4: custom_uniforms.
        w.str("halfW");
        w.u8(BszpBundle.TYPE_FLOAT);
        w.u8(1);
        w.str("viewWidth * 0.5");

        w.str("pixelSize");
        w.u8(BszpBundle.TYPE_VEC2);
        w.u8(0);
        w.str("vec2(1.0 / viewWidth, 1.0 / viewHeight)");

        return w.finishBszp();
    }

    private static void testValidDecode() {
        byte[] raw = buildSampleBundle(minimalPngHeader(16, 8), 64, 0, 4, 16);
        BszpBundle b = BszpBundle.parse(raw);
        BszpBundle.Header h = b.header();
        check(h.version() == 1, "version");
        check(h.totalBytes() == raw.length, "totalBytes");
        check(h.hasFlag(BszpBundle.FLAG_HAS_SHADOW), "FLAG_HAS_SHADOW");
        check(!h.hasFlag(BszpBundle.FLAG_OLD_LIGHTING), "!FLAG_OLD_LIGHTING");
        check("test-pack".equals(h.packId()), "packId");
        check("HIGH".equals(h.profileName()), "profileName");
        check(h.shadowMapRes() == 2048, "shadowMapRes");
        check(h.shadowDistance() == 192.0f, "shadowDistance");
        check(h.sunPathRotationDeg() == -30.0f, "sunPathRotationDeg");
        check(h.colortexFormat(0) == BszpBundle.FMT_R11F_G11F_B10F, "colortex0 fmt");
        check(h.colortexFormat(1) == BszpBundle.FMT_RGBA8_SNORM, "colortex1 fmt");
        check(h.isColortexCleared(0) && !h.isColortexCleared(1), "clearMask");
        check(h.isColortexMipmapped(0) && h.isColortexMipmapped(1) && !h.isColortexMipmapped(2), "mipMask");
        check(h.colortexClearColor(0, 0) == 0.25f && h.colortexClearColor(0, 3) == 1.0f, "clearColor");
        check(h.shadowcolorFormat(1) == BszpBundle.FMT_RGBA16, "shadowcolor1 fmt");
        check(h.colortexSize(0).resolveWidth(1920, 4096) == 1920, "FULL size");
        check(h.colortexSize(1).resolveWidth(1920, 4096) == 960, "RELATIVE size");
        check(h.colortexSize(2).resolveWidth(1920, 4096) == 128, "FIXED width");
        check(h.colortexSize(2).resolveHeight(1080, 4096) == 64, "FIXED height");

        // Header-only prefix decode.
        byte[] prefix = Arrays.copyOf(raw, h.payloadOffset());
        BszpBundle.Header hp = BszpBundle.parseHeader(prefix);
        check(hp.payloadOffset() == h.payloadOffset() && hp.passCount() == 2, "parseHeader prefix");

        // Caller ByteBuffer position and byte order are preserved.
        ByteBuffer padded = ByteBuffer.allocate(raw.length + 10).order(ByteOrder.BIG_ENDIAN);
        padded.position(5);
        padded.put(raw);
        padded.position(5);
        padded.limit(5 + raw.length);
        BszpBundle b2 = BszpBundle.parse(padded);
        check(padded.position() == 5 && padded.order() == ByteOrder.BIG_ENDIAN, "buffer preserved");
        check(b2.passes().size() == 2, "passes from slice");

        // Pass 0 details + defensive copy.
        BszpBundle.Pass p0 = b.passes().get(0);
        check("gbuffers_terrain".equals(p0.name()), "p0 name");
        check(p0.drawBufferCount() == 2 && p0.drawBuffer(0) == 0 && p0.drawBuffer(1) == 1, "p0 drawBuffers");
        byte[] dbs = p0.drawBuffers();
        dbs[0] = 9;
        check(p0.drawBuffer(0) == 0, "drawBuffers defensive copy");
        check(p0.uniformFields().size() == 2, "p0 ufields");
        check("192.0".equals(p0.uniformFields().get(0).defaultStr()), "p0 defaultStr");
        check(p0.uniformFields().get(1).members().size() == 2, "p0 struct members");
        check(p0.drawFields().size() == 1 && p0.drawBytes() == 64, "p0 drawFields");
        check(p0.samplers().get(0).binding() == 1, "p0 sampler");
        check(p0.vsInputs().get(0).typeTag() == BszpBundle.TYPE_IVEC3, "p0 vsInput");

        // Sections 2..4.
        check(b.blockIdEntries().get(0).id() == 10008, "blockId");
        BszpBundle.CustomTexture ct = b.customTextures().get(0);
        check(ct.pngWidth() == 16 && ct.pngHeight() == 8 && ct.linear() && ct.clamp(), "customTex");
        byte[] pngCopy = ct.rawPngBytes();
        pngCopy[0] = 0;
        check(ct.rawPngBytes()[0] == (byte) 0x89, "png defensive copy");
        check(b.customUniforms().size() == 2 && b.customUniforms().get(0).isVariable(), "customUnif");
        check(!b.customUniforms().get(1).isVariable(), "customUnif exported");
    }

    private static void testRejections() {
        byte[] valid = buildSampleBundle(minimalPngHeader(4, 4), 64, 0, 4, 16);

        expectReject(() -> BszpBundle.parse((byte[]) null), "null bytes");
        expectReject(() -> BszpBundle.parse(new byte[0]), "empty");
        expectReject(() -> BszpBundle.parse(new byte[31]), "short preamble");

        // Bad magic & version.
        byte[] badMagic = valid.clone();
        putLe32(badMagic, 0, 0x12345678);
        expectReject(() -> BszpBundle.parse(badMagic), "bad magic");

        byte[] badVer = valid.clone();
        putLe32(badVer, 4, 2);
        expectReject(() -> BszpBundle.parse(badVer), "bad version");

        // Truncation at every major boundary and trailing byte.
        for (int cut : new int[] { 32, 100, 500, valid.length / 2, valid.length - 1 }) {
            byte[] trunc = Arrays.copyOf(valid, cut);
            expectReject(() -> BszpBundle.parse(trunc), "truncated at " + cut);
            putLe32(trunc, 8, cut);
            expectReject(() -> BszpBundle.parse(trunc), "truncated with patched total at " + cut);
        }
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        expectReject(() -> BszpBundle.parse(trailing), "trailing byte (unpatched)");
        putLe32(trailing, 8, trailing.length);
        expectReject(() -> BszpBundle.parse(trailing), "trailing byte (patched)");

        // Overflowing / oversized total_bytes and counts.
        byte[] hugeTotal = valid.clone();
        putLe32(hugeTotal, 8, BszpBundle.MAX_BUNDLE_BYTES + 1);
        expectReject(() -> BszpBundle.parseHeader(hugeTotal), "total_bytes > max");
        putLe32(hugeTotal, 8, 0xFFFF_FFFF);
        expectReject(() -> BszpBundle.parseHeader(hugeTotal), "total_bytes u32 overflow");

        for (int off : new int[] { 16, 20, 24, 28 }) {
            byte[] ov = valid.clone();
            putLe32(ov, off, 0x8000_0000);
            expectReject(() -> BszpBundle.parse(ov), "negative/high-bit count at " + off);
            putLe32(ov, off, 1_000_000);
            expectReject(() -> BszpBundle.parse(ov), "oversized count at " + off);
        }

        // Oversized pack_id string length and invalid UTF-8.
        byte[] badStrLen = valid.clone();
        putLe32(badStrLen, 32, 0x7FFF_FFFF);
        expectReject(() -> BszpBundle.parse(badStrLen), "overflowing pack_id len");

        byte[] badUtf8 = valid.clone();
        badUtf8[36] = (byte) 0xFF;
        badUtf8[37] = (byte) 0xFE;
        expectReject(() -> BszpBundle.parse(badUtf8), "invalid UTF-8 in pack_id");

        // Oversized shadow_map_res & NaN shadow_distance (pack_id="test-pack"(4+9), profile="HIGH"(4+4) -> off 53).
        int dirOff = 32 + 4 + 9 + 4 + 4;
        byte[] badShadowRes = valid.clone();
        putLe32(badShadowRes, dirOff, BszpBundle.MAX_SHADOW_MAP_RES + 1);
        expectReject(() -> BszpBundle.parse(badShadowRes), "shadow_map_res > max");

        byte[] nanDist = valid.clone();
        putLe32(nanDist, dirOff + 4, Float.floatToRawIntBits(Float.NaN));
        expectReject(() -> BszpBundle.parse(nanDist), "NaN shadow_distance");

        // Push constant > 128, field offset overflow, struct member overflow.
        expectReject(() -> BszpBundle.parse(buildSampleBundle(minimalPngHeader(4, 4), 144, 0, 4, 16)),
            "push constant > 128");
        expectReject(() -> BszpBundle.parse(buildSampleBundle(minimalPngHeader(4, 4), 64, 62, 4, 16)),
            "uniform field exceeds ubo_bytes");
        expectReject(() -> BszpBundle.parse(buildSampleBundle(minimalPngHeader(4, 4), 64, 0x7FFF_FFFF, 4, 16)),
            "uniform field offset overflow");
        expectReject(() -> BszpBundle.parse(buildSampleBundle(minimalPngHeader(4, 4), 64, 0, 4, 30)),
            "struct member exceeds struct size");

        // PNG bomb & non-PNG custom texture.
        expectReject(() -> BszpBundle.parse(buildSampleBundle(minimalPngHeader(16384, 16384), 64, 0, 4, 16)),
            "PNG bomb 16384x16384");
        expectReject(() -> BszpBundle.parse(buildSampleBundle(minimalPngHeader(0, 16), 64, 0, 4, 16)),
            "PNG zero width");
        expectReject(() -> BszpBundle.parse(buildSampleBundle(new byte[] { 1, 2, 3, 4 }, 64, 0, 4, 16)),
            "non-PNG bytes");

        // Invalid pass kind / draw_buffer_count.
        int payloadOff = BszpBundle.parseHeader(valid).payloadOffset();
        int passFixedOff = payloadOff + 4 + "gbuffers_terrain".length();
        byte[] badKind = valid.clone();
        badKind[passFixedOff] = 9;
        expectReject(() -> BszpBundle.parse(badKind), "invalid pass.kind");

        byte[] badDbc = valid.clone();
        badDbc[passFixedOff + 2] = 9;
        expectReject(() -> BszpBundle.parse(badDbc), "draw_buffer_count > 8");

        byte[] badDbIdx = valid.clone();
        badDbIdx[passFixedOff + 3] = 16;
        expectReject(() -> BszpBundle.parse(badDbIdx), "draw_buffers[0] = 16");
    }

    private static void testBsuv() {
        Writer w = new Writer();
        w.u32(BszpBundle.BSUV_MAGIC);
        w.u32(BszpBundle.BSUV_VERSION);
        w.u32(3);

        long h0 = Xxh64.hash("rainFactor", 0L);
        w.u64(h0);
        w.u8(BszpBundle.TYPE_FLOAT); w.u8(1); w.u16(0);
        w.f32(0.75f); w.u32(0); w.u32(0); w.u32(0);

        long h1 = Xxh64.hash("taaOffset", 0L);
        w.u64(h1);
        w.u8(BszpBundle.TYPE_VEC2); w.u8(2); w.u16(0);
        w.f32(-0.5f); w.f32(0.25f); w.u32(0); w.u32(0);

        long h2 = Xxh64.hash("flag", 0L);
        w.u64(h2);
        w.u8(BszpBundle.TYPE_BOOL); w.u8(1); w.u16(0);
        w.u32(1); w.u32(0); w.u32(0); w.u32(0);

        byte[] raw = w.out.toByteArray();
        ByteBuffer buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        BszpBundle.BsuvPacket pkt = BszpBundle.parseBsuv(buf);
        check(buf.position() == 0 && buf.order() == ByteOrder.BIG_ENDIAN, "BSUV buffer preserved");
        check(pkt.entries().size() == 3, "BSUV count");
        check(pkt.entries().get(0).nameHash() == h0 && pkt.entries().get(0).floatLane(0) == 0.75f, "BSUV e0");
        check(pkt.entries().get(1).nameHash() == h1 && pkt.entries().get(1).floatLane(1) == 0.25f, "BSUV e1");
        check(pkt.entries().get(2).nameHash() == h2 && pkt.entries().get(2).lane(0) == 1, "BSUV e2");

        // Rejections + atomicity (visitor must not be called if a later entry is invalid).
        byte[] badMagic = raw.clone(); putLe32(badMagic, 0, 0);
        expectReject(() -> BszpBundle.parseBsuv(badMagic), "BSUV bad magic");

        byte[] badVer = raw.clone(); putLe32(badVer, 4, 99);
        expectReject(() -> BszpBundle.parseBsuv(badVer), "BSUV bad version");

        byte[] ovCount = raw.clone(); putLe32(ovCount, 8, 0x1000_0000);
        expectReject(() -> BszpBundle.parseBsuv(ovCount), "BSUV overflowing count");

        expectReject(() -> BszpBundle.parseBsuv(Arrays.copyOf(raw, raw.length - 1)), "BSUV truncated");
        expectReject(() -> BszpBundle.parseBsuv(Arrays.copyOf(raw, raw.length + 1)), "BSUV trailing");

        byte[] badLane = raw.clone();
        badLane[12 + 28 + 9] = 3; // vec2 with lane_count=3
        int[] visited = { 0 };
        expectReject(() -> BszpBundle.forEachBsuv(ByteBuffer.wrap(badLane),
            (h, t, lc, l0, l1, l2, l3) -> visited[0]++), "BSUV bad lane_count");
        check(visited[0] == 0, "BSUV atomic validation before visit");

        byte[] badReserved = raw.clone();
        badReserved[12 + 10] = 1;
        expectReject(() -> BszpBundle.parseBsuv(badReserved), "BSUV non-zero reserved");

        byte[] badTag = raw.clone();
        badTag[12 + 8] = BszpBundle.TYPE_MAT4;
        expectReject(() -> BszpBundle.parseBsuv(badTag), "BSUV invalid type_tag");
    }

    private static byte[] buildBszn(int subop, int handle, int magic, int ver, int seq, int packNum, String path) {
        Writer w = new Writer();
        w.u32(subop);
        w.u32(handle);
        w.u32(magic);
        w.u32(ver);
        w.u32(seq);
        w.u32(packNum);
        w.str(path);
        return w.out.toByteArray();
    }

    private static void testBsznAndPathContainment() throws java.io.IOException {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("marrow-bszn-test-");
        try {
            java.nio.file.Path cacheDir = root.resolve(".marrow").resolve("shader-cache").resolve("bszp");
            java.nio.file.Files.createDirectories(cacheDir);
            byte[] sample = buildSampleBundle(minimalPngHeader(4, 4), 64, 0, 4, 16);
            java.nio.file.Path validFile = cacheDir.resolve("0123456789abcdef0123456789abcdef.bszp");
            java.nio.file.Files.write(validFile, sample);

            // Valid load packet (also verify position/order preservation and forward-slash path).
            String fwdPath = root.toString() + "/.marrow/shader-cache/bszp/0123456789abcdef0123456789abcdef.bszp";
            byte[] rawLoad = buildBszn(
                BszpBundle.BSZN_SUBOP, BszpBundle.BSZN_HANDLE, BszpBundle.BSZN_MAGIC,
                BszpBundle.BSZN_VERSION, 3, 1001, fwdPath);
            ByteBuffer bb = ByteBuffer.wrap(rawLoad).order(ByteOrder.BIG_ENDIAN);
            BszpBundle.BsznPacket lp = BszpBundle.parseBszn(bb);
            check(bb.position() == 0 && bb.order() == ByteOrder.BIG_ENDIAN, "BSZN buffer preserved");
            check(lp.seq() == 3 && lp.packIdNum() == 1001 && !lp.isClear() && fwdPath.equals(lp.path()), "BSZN load");

            // Valid clear packet.
            byte[] rawClr = buildBszn(
                BszpBundle.BSZN_SUBOP, BszpBundle.BSZN_HANDLE, BszpBundle.BSZN_MAGIC,
                BszpBundle.BSZN_VERSION, 4, 0, "");
            BszpBundle.BsznPacket cp = BszpBundle.parseBszn(ByteBuffer.wrap(rawClr));
            check(cp.isClear() && cp.packIdNum() == 0 && cp.seq() == 4, "BSZN clear");

            // BSZN rejections.
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(new byte[27])), "BSZN short");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                buildBszn(20, BszpBundle.BSZN_HANDLE, BszpBundle.BSZN_MAGIC, 1, 1, 0, ""))), "BSZN bad subop");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                buildBszn(21, 0x4000_0100, BszpBundle.BSZN_MAGIC, 1, 1, 0, ""))), "BSZN bad handle");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                buildBszn(21, BszpBundle.BSZN_HANDLE, 0x1111, 1, 1, 0, ""))), "BSZN bad magic");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                buildBszn(21, BszpBundle.BSZN_HANDLE, BszpBundle.BSZN_MAGIC, 2, 1, 0, ""))), "BSZN bad version");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                buildBszn(21, BszpBundle.BSZN_HANDLE, BszpBundle.BSZN_MAGIC, 1, 1, 1000, ""))), "BSZN clear non-zero pack");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                buildBszn(21, BszpBundle.BSZN_HANDLE, BszpBundle.BSZN_MAGIC, 1, 1, 999, fwdPath))), "BSZN load pack < 1000");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                buildBszn(21, BszpBundle.BSZN_HANDLE, BszpBundle.BSZN_MAGIC, 1, 1, 1000, "a\0b.bszp"))), "BSZN NUL in path");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                Arrays.copyOf(rawLoad, rawLoad.length - 1))), "BSZN truncated path");
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(
                Arrays.copyOf(rawLoad, rawLoad.length + 1))), "BSZN trailing byte");
            byte[] badUtf8 = rawLoad.clone();
            badUtf8[28] = (byte) 0xFF;
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(badUtf8)), "BSZN invalid UTF-8");
            byte[] ovLen = rawLoad.clone();
            putLe32(ovLen, 24, 0x7FFF_FFFF);
            expectReject(() -> BszpBundle.parseBszn(ByteBuffer.wrap(ovLen)), "BSZN overflow path_len");

            // Path containment: valid read succeeds (both absolute and mixed-slash).
            byte[] loaded = BszpBundle.readCachedBundle(root, fwdPath);
            check(Arrays.equals(loaded, sample), "readCachedBundle matches sample");
            check(BszpBundle.resolveCachedBundlePath(root, validFile.toString()).equals(validFile.toRealPath()),
                "resolveCachedBundlePath canonical");

            // Outside / traversal / sibling-prefix / nested / bad extension / tiny file / missing.
            java.nio.file.Path outside = root.resolve("outside.bszp");
            java.nio.file.Files.write(outside, sample);
            java.nio.file.Path siblingDir = root.resolve(".marrow").resolve("shader-cache").resolve("bszp-evil");
            java.nio.file.Files.createDirectories(siblingDir);
            java.nio.file.Path sibling = siblingDir.resolve("x.bszp");
            java.nio.file.Files.write(sibling, sample);
            java.nio.file.Path nestedDir = cacheDir.resolve("sub");
            java.nio.file.Files.createDirectories(nestedDir);
            java.nio.file.Path nested = nestedDir.resolve("x.bszp");
            java.nio.file.Files.write(nested, sample);
            java.nio.file.Path badExt = cacheDir.resolve("x.txt");
            java.nio.file.Files.write(badExt, sample);
            java.nio.file.Path tiny = cacheDir.resolve("deadbeef.bszp");
            java.nio.file.Files.write(tiny, new byte[8]);
            java.nio.file.Path badName = cacheDir.resolve("not_hex_z.bszp");
            java.nio.file.Files.write(badName, sample);
            java.nio.file.Path spaced = cacheDir.resolve("ab cd.bszp");
            java.nio.file.Files.write(spaced, sample);
            java.nio.file.Path dotted = cacheDir.resolve("ab.cd.bszp");
            java.nio.file.Files.write(dotted, sample);

            expectPathReject(root, outside.toString(), "outside file");
            expectPathReject(root, cacheDir.toString() + "/../../../outside.bszp", "dotdot traversal");
            expectPathReject(root, sibling.toString(), "sibling prefix bszp-evil");
            expectPathReject(root, nested.toString(), "nested subdir");
            expectPathReject(root, badExt.toString(), "non-.bszp extension");
            expectPathReject(root, cacheDir.resolve(".bszp").toString(), "bare .bszp");
            expectPathReject(root, cacheDir.resolve("00000000.bszp").toString(), "missing file");
            expectPathReject(root, tiny.toString(), "undersized file");
            expectPathReject(root, badName.toString(), "non-hex filename");
            expectPathReject(root, spaced.toString(), "space in filename");
            expectPathReject(root, dotted.toString(), "extra dot in filename");
            expectPathReject(root, cacheDir.toString() + "/CON.bszp", "Windows reserved CON");
            expectPathReject(root, cacheDir.toString() + "/NUL.bszp", "Windows reserved NUL");

            // Symlink escape (best-effort on Windows without symlink privilege).
            java.nio.file.Path link = cacheDir.resolve("cafebabe.bszp");
            boolean createdLink = false;
            try {
                java.nio.file.Files.createSymbolicLink(link, outside);
                createdLink = true;
            } catch (java.io.IOException | UnsupportedOperationException | SecurityException skipped) {
                // Unprivileged Windows environment cannot create symlinks; skip symlink sub-check.
            }
            if (createdLink) {
                expectPathReject(root, link.toString(), "symlink escape");
            }

            // Intermediate-directory symlink/junction escape (.marrow/shader-cache -> outside dir).
            java.nio.file.Path extDir = java.nio.file.Files.createTempDirectory("marrow-bszn-ext-");
            java.nio.file.Path linkGame = java.nio.file.Files.createTempDirectory("marrow-bszn-lg-");
            java.nio.file.Path midLink = linkGame.resolve(".marrow").resolve("shader-cache");
            boolean createdMid = false;
            try {
                java.nio.file.Path extBszp = extDir.resolve("bszp");
                java.nio.file.Files.createDirectories(extBszp);
                java.nio.file.Files.write(extBszp.resolve("0123456789abcdef.bszp"), sample);
                java.nio.file.Files.createDirectories(linkGame.resolve(".marrow"));
                createdMid = tryCreateDirLink(midLink, extDir);
                if (createdMid) {
                    expectPathReject(linkGame,
                        midLink.resolve("bszp").resolve("0123456789abcdef.bszp").toString(),
                        "intermediate shader-cache symlink/junction escape");
                }
            } finally {
                if (createdMid) {
                    java.nio.file.Files.deleteIfExists(midLink);
                }
                HostSuite.deleteTree(linkGame);
                HostSuite.deleteTree(extDir);
            }
        } finally {
            HostSuite.deleteTree(root);
        }
    }

    private static void expectPathReject(java.nio.file.Path gameDir, String rawPath, String what) {
        try {
            BszpBundle.readCachedBundle(gameDir, rawPath);
        } catch (java.io.IOException | IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError("FAIL: expected path rejection for " + what);
    }

    private static byte[] buildCustomBundle(
        byte[] pngBytes, int pngCount, boolean fogIsArray, int fogSize, int fogStride, int memberOff
    ) {
        Writer w = new Writer();
        w.u32(BszpBundle.BSZP_MAGIC);
        w.u32(BszpBundle.BSZP_VERSION);
        w.u32(0);
        w.u32(0);
        w.u32(1); // passes
        w.u32(0); // block_ids
        w.u32(pngCount);
        w.u32(0); // custom_uniforms
        w.str("cap-pack");
        w.str("");
        // Scalar directives (40 B).
        w.u32(1024); w.f32(128.0f); w.f32(0.0f); w.f32(2.0f); w.f32(0.8f);
        w.f32(600.0f); w.f32(200.0f); w.f32(10.0f); w.f32(1.0f); w.u32(64);
        // Render-target tables (488 B).
        for (int i = 0; i < 16; i++) w.u16(BszpBundle.FMT_RGBA8);
        w.u16(0xFFFF);
        w.u16(0);
        for (int i = 0; i < 16; i++) { w.f32(0); w.f32(0); w.f32(0); w.f32(1); }
        w.u16(BszpBundle.FMT_RGBA8);
        w.u16(BszpBundle.FMT_RGBA8);
        for (int i = 0; i < 16; i++) { w.u8(BszpBundle.SIZE_FULL); w.u8(0); w.u8(0); w.u8(0); w.u32(0); w.u32(0); }
        // Pass 0: final with 1 struct field.
        w.str("final");
        w.u8(BszpBundle.KIND_FINAL);
        w.u8(BszpBundle.VERTEX_MODE_FULLSCREEN_QUAD);
        w.u8(0);
        for (int i = 0; i < 8; i++) w.u8(0xFF);
        w.u16(0);
        w.u8(BszpBundle.BLEND_DEFAULT);
        w.u16(0); w.u16(0); w.u16(0); w.u16(0);
        w.u8(BszpBundle.ALPHA_OFF);
        w.f32(0.0f);
        w.u32(0); w.u32(64); w.u8(2);
        w.u8(BszpBundle.DRAW_NONE); w.u32(-1); w.u32(0); w.u8(0);
        w.u32(-1); w.u32(-1); w.u32(1); w.u8(0);
        w.u32(1); // uniform_fields
        w.str("marrow_Fog");
        w.u8(BszpBundle.TYPE_STRUCT); w.u8(fogIsArray ? 1 : 0); w.u8(0); w.u8(2);
        w.u32(0); w.u32(fogSize); w.u32(1); w.u32(fogStride);
        w.u8(0); w.str("");
        w.u32(1); // member
        w.str("density"); w.u8(BszpBundle.TYPE_FLOAT); w.u8(0);
        w.u32(memberOff); w.u32(4); w.u32(1); w.u32(0);
        w.u32(0); // draw_fields
        w.u32(0); // samplers
        w.u32(0); // vs_inputs
        w.str("#version 450\nvoid main() {}\n");
        w.str("#version 450\nvoid main() {}\n");
        for (int i = 0; i < pngCount; i++) {
            w.str("composite");
            w.str("tex" + i);
            w.u8(1); w.u8(0);
            w.blob(pngBytes);
        }
        return w.finishBszp();
    }

    private static void testSecurityBounds() {
        // elemBound must clamp stride to size so a struct array with stride > size cannot place a member past size.
        byte[] okArr = buildCustomBundle(minimalPngHeader(4, 4), 0, true, 32, 128, 28);
        check(BszpBundle.parse(okArr).passes().size() == 1, "struct array member within size accepted");
        byte[] badArr = buildCustomBundle(minimalPngHeader(4, 4), 0, true, 32, 128, 48);
        expectReject(() -> BszpBundle.parse(badArr), "struct array stride > size member bypass");
        byte[] badArrEdge = buildCustomBundle(minimalPngHeader(4, 4), 0, true, 32, 1024, 30);
        expectReject(() -> BszpBundle.parse(badArrEdge), "struct array stride > size member straddles size");

        // Cumulative decoded PNG pixel cap: 4 * 4096 * 4096 == 67_108_864 (ok), 5 * 4096 * 4096 exceeds cap.
        byte[] png4k = minimalPngHeader(4096, 4096);
        byte[] ok4 = buildCustomBundle(png4k, 4, false, 32, 0, 16);
        check(BszpBundle.parse(ok4).customTextures().size() == 4, "4x 4096x4096 PNGs at exact pixel cap");
        byte[] bomb5 = buildCustomBundle(png4k, 5, false, 32, 0, 16);
        expectReject(() -> BszpBundle.parse(bomb5), "5x 4096x4096 PNG cumulative pixel bomb");
    }

    private static boolean tryCreateDirLink(java.nio.file.Path link, java.nio.file.Path target) {
        try {
            java.nio.file.Files.createSymbolicLink(link, target);
            return true;
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException ignored) {
            // Fall through to unprivileged NTFS junction on Windows.
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("win")) {
            return false;
        }
        try {
            Process p = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true)
                .start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0 && java.nio.file.Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        } catch (java.io.IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }
    public static void main(String[] args) throws java.io.IOException {
        HostSuite.expectHostErrors();
        testValidDecode();
        testRejections();
        testSecurityBounds();
        testBsuv();
        testBsznAndPathContainment();
        System.out.println("[BszpBundleTest] OK (" + checks + " checks)");
    }
}