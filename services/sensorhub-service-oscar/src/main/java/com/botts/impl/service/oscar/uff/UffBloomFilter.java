/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import com.botts.impl.service.oscar.uff.WcoUffModels.UffSummaryRecord;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;

/**
 * Fixed-size {@code 32 KiB} ({@code 262,144}-bit, {@code k = 4}) per-shard Bloom filter for
 * zero-false-negative pruning of cold monthly Cargo UFF shards.
 *
 * <p>Each record inserts {@code "u:" + uffUuid} plus every 3-character substring trigram of every
 * normalized vehicle/container ID ({@code "t:" + trigram}). By the Pigeonhole Principle, any
 * single-character OCR edit (substitution, insertion, or deletion) on an identifier of length
 * {@code >= 6} preserves at least one of its first 3 or last 3 characters intact, guaranteeing
 * {@code 100%} recall for exact, substring ({@code len >= 3}), and 1-edit fuzzy OCR searches.</p>
 */
public final class UffBloomFilter {

    public static final int BYTE_SIZE = 32 * 1024;
    public static final int BIT_SIZE = BYTE_SIZE * 8; // 262,144 bits (power of two)
    public static final int HASH_FUNCTIONS = 4;

    private static final int LONG_WORDS = BYTE_SIZE / Long.BYTES; // 4,096
    private static final int BIT_MASK = BIT_SIZE - 1;

    private final long[] words;

    public UffBloomFilter() {
        this.words = new long[LONG_WORDS];
    }

    private UffBloomFilter(long[] words) {
        this.words = words;
    }

    public static UffBloomFilter matchAll() {
        long[] allOnes = new long[LONG_WORDS];
        Arrays.fill(allOnes, -1L);
        return new UffBloomFilter(allOnes);
    }

    public void add(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        long h1 = hash64(key, 0x9E3779B97F4A7C15L);
        long h2 = hash64(key, 0xC2B2AE3D27D4EB4FL) | 1L;
        for (int i = 0; i < HASH_FUNCTIONS; i++) {
            int bit = (int) ((h1 + (long) i * h2) & BIT_MASK);
            words[bit >>> 6] |= (1L << (bit & 63));
        }
    }

    public boolean mightContain(String key) {
        if (key == null || key.isEmpty()) {
            return true;
        }
        long h1 = hash64(key, 0x9E3779B97F4A7C15L);
        long h2 = hash64(key, 0xC2B2AE3D27D4EB4FL) | 1L;
        for (int i = 0; i < HASH_FUNCTIONS; i++) {
            int bit = (int) ((h1 + (long) i * h2) & BIT_MASK);
            if ((words[bit >>> 6] & (1L << (bit & 63))) == 0L) {
                return false;
            }
        }
        return true;
    }

    public void addSummaryRecord(UffSummaryRecord record) {
        if (record == null) {
            return;
        }
        if (record.uffUuid() != null && !record.uffUuid().isEmpty()) {
            add("u:" + record.uffUuid().toLowerCase(Locale.ROOT));
        }
        if (record.archiveFileName() != null && !record.archiveFileName().isEmpty()) {
            String fileUuid = WcoUffParser.extractUffUuidFromInput(record.archiveFileName());
            if (!fileUuid.isEmpty() && !fileUuid.equalsIgnoreCase(record.uffUuid())) {
                add("u:" + fileUuid);
            }
        }
        String[] normIds = record.normalizedVehicleIds();
        if (normIds != null) {
            for (String normId : normIds) {
                if (normId == null || normId.length() < 3) {
                    continue;
                }
                int maxStart = normId.length() - 3;
                for (int i = 0; i <= maxStart; i++) {
                    add("t:" + normId.substring(i, i + 3));
                }
            }
        }
    }

    public boolean mightContainUuid(String uuid) {
        if (uuid == null || uuid.isEmpty()) {
            return true;
        }
        return mightContain("u:" + uuid.toLowerCase(Locale.ROOT));
    }

    public boolean mightContainTrigram(String trigram) {
        if (trigram == null || trigram.length() != 3) {
            return true;
        }
        return mightContain("t:" + trigram);
    }

    /**
     * Exact / substring ({@code contains}) check: every 3-character trigram of {@code normQuery}
     * must be present in the shard's Bloom filter. Returns {@code true} without pruning for
     * queries shorter than 3 characters.
     */
    public boolean mightContainAllTrigrams(String normQuery) {
        if (normQuery == null || normQuery.length() < 3) {
            return true;
        }
        int maxStart = normQuery.length() - 3;
        for (int i = 0; i <= maxStart; i++) {
            if (!mightContainTrigram(normQuery.substring(i, i + 3))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Combined exact + {@code contains} + 1-edit OCR fuzzy check for normalized vehicle IDs of
     * length {@code >= 6}. Any 1-character substitution, insertion, or deletion preserves either
     * the first 3 or last 3 characters verbatim (Pigeonhole Principle), so checking
     * {@code first3 || last3} guarantees zero false negatives for both exact/contains and fuzzy
     * matches.
     */
    public boolean mightContainFuzzyVehicleId(String normQuery) {
        if (normQuery == null || normQuery.length() < 3) {
            return true;
        }
        if (normQuery.length() < 6) {
            return mightContainAllTrigrams(normQuery);
        }
        String first3 = normQuery.substring(0, 3);
        String last3 = normQuery.substring(normQuery.length() - 3);
        return mightContainTrigram(first3) || mightContainTrigram(last3);
    }

    public byte[] toBytes() {
        byte[] out = new byte[BYTE_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        for (long word : words) {
            buf.putLong(word);
        }
        return out;
    }

    public static UffBloomFilter fromBytes(byte[] bytes) {
        if (bytes == null || bytes.length != BYTE_SIZE) {
            return matchAll();
        }
        long[] words = new long[LONG_WORDS];
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < LONG_WORDS; i++) {
            words[i] = buf.getLong();
        }
        return new UffBloomFilter(words);
    }

    public String toBase64() {
        return Base64.getEncoder().encodeToString(toBytes());
    }

    public static UffBloomFilter fromBase64(String b64) {
        if (b64 == null || b64.isBlank()) {
            return matchAll();
        }
        try {
            return fromBytes(Base64.getDecoder().decode(b64.trim()));
        } catch (IllegalArgumentException ignored) {
            return matchAll();
        }
    }

    private static long hash64(String s, long seed) {
        long h = seed ^ (s.length() * 0x9E3779B97F4A7C15L);
        for (int i = 0; i < s.length(); i++) {
            long c = s.charAt(i);
            h ^= c;
            h *= 0xBF58476D1CE4E5B9L;
            h = Long.rotateLeft(h, 27);
        }
        h ^= (h >>> 30);
        h *= 0xBF58476D1CE4E5B9L;
        h ^= (h >>> 27);
        h *= 0x94D049BB133111EBL;
        h ^= (h >>> 31);
        return h;
    }
}
