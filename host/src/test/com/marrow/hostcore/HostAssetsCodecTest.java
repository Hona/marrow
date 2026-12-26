package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unit tests for {@link HostAssetsCodec} ({@code MLC2} v2 and {@code MSPR} v1). */
public final class HostAssetsCodecTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        testLocaleTagNormalization();
        testMlc2EncodingAndValidation();
        testMsprAliasesAndBundle();
        System.out.println("HostAssetsCodecTest: OK (" + checks + " checks)");
    }

    private static void testLocaleTagNormalization() {
        check("en_us".equals(HostAssetsCodec.normalizeLocaleTag("en_us")), "en_us unchanged");
        check("de_de".equals(HostAssetsCodec.normalizeLocaleTag("DE_de")), "lowercased");
        check("0123456789abcdef".equals(HostAssetsCodec.normalizeLocaleTag("0123456789ABCDEF")), "16-byte tag ok");
        check(HostAssetsCodec.normalizeLocaleTag(null) == null, "null rejected");
        check(HostAssetsCodec.normalizeLocaleTag("") == null, "empty rejected");
        check(HostAssetsCodec.normalizeLocaleTag("0123456789abcdef0") == null, "17-byte tag rejected");
        check(HostAssetsCodec.normalizeLocaleTag("en us") == null, "space rejected");
        check(HostAssetsCodec.normalizeLocaleTag("en\u0000us") == null, "nul rejected");
        check(HostAssetsCodec.normalizeLocaleTag("en_\u00e9") == null, "non-ascii rejected");
    }

    private static void testMlc2EncodingAndValidation() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("block.minecraft.wheat", "Weizenpflanzen");
        map.put("entity.minecraft.cow", "Kuh");
        map.put("effect.minecraft.speed", "Schnelligkeit");
        map.put("potion.potency.1", "II");
        map.put("unicode.sample", "\u5c0f\u9ea6");

        byte[] de = HostAssetsCodec.encodeMlc2SingleLocale("DE_DE", map);
        check(de != null && HostAssetsCodec.hasValidMlc2Header(de, HostAssetsCodec.MLC2_MAX_BYTES), "de_de valid");
        ByteBuffer bb = ByteBuffer.wrap(de).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == HostAssetsCodec.MLC2_MAGIC, "MLC2 magic");
        check(bb.getInt(4) == 2, "MLC2 version");
        check(bb.getInt(8) == 1, "locale_count=1");
        check(bb.getInt(12) == HostAssetsCodec.MLC2_NO_DEFAULT, "non-en_us has NO_DEFAULT");
        check(bb.getInt(16) == 5, "total_entries=5");
        byte[] tag = new byte[16];
        bb.position(24);
        bb.get(tag);
        check("de_de".equals(new String(tag, 0, 5, StandardCharsets.US_ASCII)), "tag=de_de");
        check(tag[5] == 0 && tag[15] == 0, "tag zero-padded");

        int entriesOff = 48;
        int poolOff = entriesOff + 5 * 16;
        long prev = 0L;
        int foundWheat = 0;
        for (int i = 0; i < 5; i++) {
            int eo = entriesOff + i * 16;
            long h = bb.getLong(eo);
            if (i > 0) {
                check(Long.compareUnsigned(prev, h) < 0, "strictly ascending unsigned hash");
            }
            prev = h;
            int vo = bb.getInt(eo + 8);
            int vl = bb.getInt(eo + 12);
            String val = new String(de, poolOff + vo, vl, StandardCharsets.UTF_8);
            if (h == Xxh64.hash("block.minecraft.wheat")) {
                check("Weizenpflanzen".equals(val), "wheat translation matches");
                foundWheat++;
            }
        }
        check(foundWheat == 1, "wheat present once");

        byte[] en = HostAssetsCodec.encodeMlc2SingleLocale("en_us", Map.of("a", "b"));
        check(en != null && ByteBuffer.wrap(en).order(ByteOrder.LITTLE_ENDIAN).getInt(12) == 0, "en_us default_idx=0");

        byte[] empty = HostAssetsCodec.encodeMlc2SingleLocale("en_us", Map.of());
        check(empty != null && empty.length == 48 && HostAssetsCodec.hasValidMlc2Header(empty, 1024), "empty valid");

        check(HostAssetsCodec.encodeMlc2SingleLocale("en_us", map, 64) == null, "over budget returns null");
        check(!HostAssetsCodec.hasValidMlc2Header(new byte[10], 1024), "truncated rejected");
        byte[] trailing = new byte[empty.length + 1];
        System.arraycopy(empty, 0, trailing, 0, empty.length);
        check(!HostAssetsCodec.hasValidMlc2Header(trailing, 1024), "trailing byte rejected");
    }

    private static void testMsprAliasesAndBundle() {
        List<String> heart = HostAssetsCodec.aliasesForResource("minecraft", "textures/gui/sprites/hud/heart/full.png");
        check(heart.equals(List.of(
            "minecraft:textures/gui/sprites/hud/heart/full.png",
            "assets/minecraft/textures/gui/sprites/hud/heart/full.png",
            "minecraft:hud/heart/full"
        )), "gui sprite aliases");

        List<String> water = HostAssetsCodec.aliasesForResource("minecraft", "textures/block/water_still.png");
        check(water.equals(List.of(
            "minecraft:textures/block/water_still.png",
            "assets/minecraft/textures/block/water_still.png",
            "minecraft:block/water_still"
        )), "fluid block aliases");

        List<String> fluid = HostAssetsCodec.aliasesForResource("mymod", "textures/fluid/oil_still.png");
        check(fluid.contains("mymod:fluid/oil_still"), "fluid dir alias");

        List<String> tcIron = HostAssetsCodec.aliasesForResource(
            "tconstruct", "textures/block/fluid/molten/ore/iron/still.png");
        check(tcIron.equals(List.of(
            "tconstruct:textures/block/fluid/molten/ore/iron/still.png",
            "assets/tconstruct/textures/block/fluid/molten/ore/iron/still.png",
            "tconstruct:block/fluid/molten/ore/iron/still"
        )), "nested block fluid sprite aliases");

        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/water_still.png"), "water_still animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/lava_flow.png"), "lava_flow animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/thatch_flowing.png"), "thatch_flowing animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/fluid/molten/ore/iron/still.png"), "nested still animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/fluid/molten/ore/iron/flow.png"), "nested flow animated");
        check(HostAssetsCodec.isAnimatedFluidPath("textures/block/fluid/molten/ore/iron/flowing.png"), "nested flowing animated");
        check(!HostAssetsCodec.isAnimatedFluidPath("textures/gui/sprites/hud/heart/full.png"), "heart not animated");
        check(!HostAssetsCodec.isAnimatedFluidPath("textures/block/stone.png"), "stone not animated");
        check(!HostAssetsCodec.isAnimatedFluidPath("textures/block/water_still.png.mcmeta"), "mcmeta not animated");
        check(!HostAssetsCodec.isAnimatedFluidPath(null), "null not animated");

        check("textures/block/fluid/molten/ore/iron/still.png".equals(
            HostAssetsCodec.spritePathToTexturePath("block/fluid/molten/ore/iron/still")), "spritePath -> texturePath");
        check("textures/block/water_still.png".equals(
            HostAssetsCodec.spritePathToTexturePath("textures/block/water_still.png")), "already texturePath");
        check("textures/block/custom.png".equals(
            HostAssetsCodec.spritePathToTexturePath("block/custom.png")), "png suffix preserved");
        check(HostAssetsCodec.spritePathToTexturePath(null) == null, "null spritePath rejected");
        check(HostAssetsCodec.spritePathToTexturePath("") == null, "empty spritePath rejected");
        check(HostAssetsCodec.spritePathToTexturePath("block/../secret") == null, "traversal spritePath rejected");

        byte[] pngA = new byte[] { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4 };
        byte[] pngB = new byte[] { (byte) 0x89, 'P', 'N', 'G', 9, 8 };
        HostAssetsCodec.SpriteBundleBuilder b = new HostAssetsCodec.SpriteBundleBuilder(7, 4096);
        check(b.add("minecraft", "textures/gui/sprites/hud/heart/full.png", pngA, 0), "add heart");
        check(!b.add("minecraft", "textures/gui/sprites/hud/heart/full.png", pngB, 0), "duplicate skipped");
        check(b.add("minecraft", "textures/block/water_still.png", pngB,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME | HostAssetsCodec.MSPR_FLAG_PACK_OVERRIDE), "add water");
        check(!b.add("minecraft", "textures/gui/bad.png", pngA, 0x80), "unknown flag rejected");
        check(b.blobCount() == 2 && b.entryCount() == 6, "deduped 2 blobs, 6 aliases");

        byte[] raw = b.build();
        check(HostAssetsCodec.hasValidMsprHeader(raw, 4096), "MSPR valid");
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == HostAssetsCodec.MSPR_MAGIC, "MSPR magic");
        check(bb.getInt(4) == 1, "MSPR version");
        check(bb.getInt(8) == 6, "entry_count=6");
        check(bb.getInt(12) == 2, "blob_count=2");
        check(bb.getInt(16) == pngA.length + pngB.length, "shared pool bytes");
        check(bb.getInt(20) == 7, "epoch=7");

        long prev = 0L;
        int heartMatches = 0;
        int heartOff = -1;
        for (int i = 0; i < 6; i++) {
            int eo = 24 + i * 24;
            long h = bb.getLong(eo);
            if (i > 0) {
                check(Long.compareUnsigned(prev, h) < 0, "MSPR strictly ascending hash");
            }
            prev = h;
            check(bb.getInt(eo + 20) == 0, "reserved=0");
            if (h == Xxh64.hash("minecraft:hud/heart/full")
                || h == Xxh64.hash("minecraft:textures/gui/sprites/hud/heart/full.png")) {
                int off = bb.getInt(eo + 8);
                if (heartOff < 0) {
                    heartOff = off;
                } else {
                    check(heartOff == off, "aliases share one PNG blob offset");
                }
                check(bb.getInt(eo + 12) == pngA.length, "heart len");
                heartMatches++;
            }
        }
        check(heartMatches == 2, "both heart aliases found");

        // Budget enforcement skips oversized entries without corrupting prior entries.
        HostAssetsCodec.SpriteBundleBuilder tight = new HostAssetsCodec.SpriteBundleBuilder(1, 24 + 3 * 24 + 8);
        check(tight.add("minecraft", "textures/gui/sprites/hud/a.png", pngA, 0), "fits exact budget");
        check(!tight.add("minecraft", "textures/gui/sprites/hud/b.png", pngB, 0), "exceeds budget");
        check(tight.skippedOverBudget() == 1, "skippedOverBudget=1");
        check(HostAssetsCodec.hasValidMsprHeader(tight.build(), 4096), "tight bundle still valid");

        // Zero epoch rejected.
        byte[] badEpoch = raw.clone();
        ByteBuffer.wrap(badEpoch).order(ByteOrder.LITTLE_ENDIAN).putInt(20, 0);
        check(!HostAssetsCodec.hasValidMsprHeader(badEpoch, 4096), "zero epoch rejected");

        // Issue #1050: packFrameDims, peekPngDimensions, and explicit animated frame-0 dims in MSPR.
        check(HostAssetsCodec.packFrameDims(7, 5) == (7 | (5 << 16)), "packFrameDims 7x5");
        check(HostAssetsCodec.packFrameDims(65535, 65535) == 0xFFFF_FFFF, "packFrameDims max u16");
        check(HostAssetsCodec.packFrameDims(0, 5) == 0, "packFrameDims zero w");
        check(HostAssetsCodec.packFrameDims(7, 0) == 0, "packFrameDims zero h");
        check(HostAssetsCodec.packFrameDims(-1, 5) == 0, "packFrameDims neg w");
        check(HostAssetsCodec.packFrameDims(65536, 1) == 0, "packFrameDims overflow w");
        check(HostAssetsCodec.packFrameDims(1, 65536) == 0, "packFrameDims overflow h");

        byte[] ihdr = new byte[] {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 'I', 'H', 'D', 'R',
            0, 0, 0, 7, 0, 0, 0, 10
        };
        check(HostAssetsCodec.peekPngDimensions(ihdr) == ((7L << 32) | 10L), "peekPngDimensions 7x10");
        check(HostAssetsCodec.peekPngDimensions(null) == 0L, "peekPngDimensions null");
        check(HostAssetsCodec.peekPngDimensions(pngA) == 0L, "peekPngDimensions short");
        byte[] badIhdr = ihdr.clone();
        badIhdr[16] = (byte) 0x80; // negative signed width
        check(HostAssetsCodec.peekPngDimensions(badIhdr) == 0L, "peekPngDimensions high-bit w rejected");
        byte[] zeroIhdr = ihdr.clone();
        zeroIhdr[23] = 0;
        check(HostAssetsCodec.peekPngDimensions(zeroIhdr) == 0L, "peekPngDimensions zero h rejected");

        HostAssetsCodec.SpriteBundleBuilder anim = new HostAssetsCodec.SpriteBundleBuilder(9, 4096);
        check(!anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr, 0, 7, 5),
            "frameDims without FIRST_FRAME rejected");
        check(!anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 7, 0), "half-zero frameDims rejected");
        check(!anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 70000, 5), "oversized frameDims rejected");
        check(anim.add("minecraft", "textures/gui/sprites/hud/arrow.png", ihdr,
            HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, 7, 5), "animated 7x5 added");
        byte[] animRaw = anim.build();
        check(HostAssetsCodec.hasValidMsprHeader(animRaw, 4096), "animated MSPR valid");
        ByteBuffer abb = ByteBuffer.wrap(animRaw).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 3; i++) {
            int eo = 24 + i * 24;
            check(abb.getInt(eo + 16) == HostAssetsCodec.MSPR_FLAG_FIRST_FRAME, "anim flag set");
            check(abb.getInt(eo + 20) == (7 | (5 << 16)), "anim frameDims packed");
        }
    }
}
