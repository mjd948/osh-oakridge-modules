/*******************************************************************************
 * Copyright (c) 2026 Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.uff;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Immutable data models for WCO Unified File Format ({@code UFF 2.0} and {@code UFF 3.0.0})
 * cargo Non-Intrusive Inspection (NII) packages.
 */
public final class WcoUffModels {

    private static final String[] EMPTY_STRING_ARRAY = new String[0];
    private static final int MAX_INTERNED_STRINGS = 4_096;
    private static final ConcurrentHashMap<String, String> STRING_POOL = new ConcurrentHashMap<>(256);

    private WcoUffModels() {}

    static String internBounded(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String existing = STRING_POOL.get(raw);
        if (existing != null) {
            return existing;
        }
        if (STRING_POOL.size() < MAX_INTERNED_STRINGS) {
            String prev = STRING_POOL.putIfAbsent(raw, raw);
            return prev != null ? prev : raw;
        }
        return raw;
    }

    static String boundGoodsDescription(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return raw.length() <= UffSummaryRecord.MAX_GOODS_DESCRIPTION_CHARS
                ? raw
                : raw.substring(0, UffSummaryRecord.MAX_GOODS_DESCRIPTION_CHARS);
    }

    public record HemdZMapBand(
            String name,
            int paletteStart,
            int paletteEnd,
            int effectiveZStart,
            int effectiveZEnd
    ) {}

    public record XRayFileInfo(
            String fileId,
            String entryPath,
            long sizeBytes,
            String view,
            String modality,
            String scanningMode,
            List<Double> energiesMeV,
            Double horizontalPixelSizeMm,
            Double verticalPixelSizeMm,
            Double averageSpeedMmPerSec,
            String hemdEntryPath,
            long hemdSizeBytes,
            List<HemdZMapBand> zMaps
    ) {}

    public record OcrResultInfo(
            String ocrType,
            String value,
            String normalizedValue,
            Double confidence,
            String plateLocation,
            String view,
            String imageEntryPath,
            String containerType
    ) {}

    public record DeclarationInfo(
            String customsId,
            String consignorName,
            String consignorLocation,
            String consigneeName,
            String consigneeLocation,
            String hsCode,
            String goodsDescription,
            String unit,
            Double quantity
    ) {}

    public record AnnotationInfo(
            String annotationId,
            String description,
            String comment,
            Integer confidence,
            String fileUri,
            String shape,
            double top,
            double left,
            double bottom,
            double right
    ) {}

    public record RadiationFileInfo(
            String fileId,
            String entryPath,
            long sizeBytes,
            String type
    ) {}

    /**
     * Complete parsed metadata for a single {@code .uff} archive.
     */
    public record UffCaseMetadata(
            String uffUuid,
            String uffVersion,
            String archiveFileName,
            String relativePath,
            long archiveSizeBytes,
            long archiveMtimeMillis,
            String scannerId,
            String scannerManufacturer,
            String scannerModel,
            String scannerSerial,
            String scannerCaseId,
            String country,
            Double latitude,
            Double longitude,
            String scanTimestamp,
            long scanEpochMillis,
            Long scanDurationMs,
            String containerNum,
            String frontPlateNum,
            String vehicleType,
            Double containerWeightKg,
            Double vehicleWeightKg,
            Integer containerLengthFt,
            List<String> allNormalizedVehicleIds,
            List<String> allDisplayVehicleIds,
            List<OcrResultInfo> ocrResults,
            DeclarationInfo declaration,
            String manifestEntryPath,
            long manifestSizeBytes,
            List<RadiationFileInfo> radiationFiles,
            List<XRayFileInfo> xrayFiles,
            String analysisAssessment,
            String analysisResult,
            String analysisAlgorithmName,
            String analysisVendor,
            List<AnnotationInfo> annotations,
            String previewEntryPath,
            long previewSizeBytes
    ) {}

    /**
     * Compact search/index item returned to the UI during SMB browse, Vehicle ID correlation,
     * and omnibox UUID / filename lookup.
     */
    public record UffSearchMatch(
            String uffUuid,
            String uffVersion,
            String archiveFileName,
            String relativePath,
            long archiveSizeBytes,
            String scannerId,
            String scannerManufacturer,
            String scannerModel,
            String scanTimestamp,
            long scanEpochMillis,
            String containerNum,
            String frontPlateNum,
            List<String> displayVehicleIds,
            String hsCode,
            String goodsDescription,
            Double containerWeightKg,
            boolean hasPreview,
            boolean hasHemd,
            boolean hasManifestPdf,
            boolean hasRadiationN42,
            int annotationCount,
            String analysisResult,
            boolean fuzzyMatch,
            String matchedIdentifier,
            Long timeDeltaSeconds
    ) {}

    /**
     * Memory-compact (~280–340 B) index summary for a single {@code .uff} archive.
     *
     * <p>Holds only search, correlation, and status fields while omitting heavy per-image X-ray,
     * HEMD Z-map, OCR detail, full declaration address, and annotation bounding-box lists. Full
     * {@link UffCaseMetadata} is loaded lazily on demand and cached in a bounded 256-entry LRU.</p>
     */
    public record UffSummaryRecord(
            String uffUuid,
            String uffVersion,
            String archiveFileName,
            String relativePath,
            long archiveSizeBytes,
            long archiveMtimeMillis,
            String scannerId,
            String scannerManufacturer,
            String scannerModel,
            String scanTimestamp,
            long scanEpochMillis,
            String containerNum,
            String frontPlateNum,
            String[] normalizedVehicleIds,
            String[] displayVehicleIds,
            String hsCode,
            String goodsDescription,
            Double containerWeightKg,
            int flags,
            short annotationCount,
            String analysisResult
    ) {
        public static final int FLAG_HAS_PREVIEW = 1;
        public static final int FLAG_HAS_HEMD = 1 << 1;
        public static final int FLAG_HAS_MANIFEST_PDF = 1 << 2;
        public static final int FLAG_HAS_RADIATION_N42 = 1 << 3;
        public static final int MAX_GOODS_DESCRIPTION_CHARS = 256;
        public static final String UNDATED_SHARD_KEY = "undated";

        public boolean hasPreview() {
            return (flags & FLAG_HAS_PREVIEW) != 0;
        }

        public boolean hasHemd() {
            return (flags & FLAG_HAS_HEMD) != 0;
        }

        public boolean hasManifestPdf() {
            return (flags & FLAG_HAS_MANIFEST_PDF) != 0;
        }

        public boolean hasRadiationN42() {
            return (flags & FLAG_HAS_RADIATION_N42) != 0;
        }

        public int annotationCountInt() {
            return Math.max(0, (int) annotationCount);
        }

        /**
         * Monthly UTC partition key ({@code YYYY-MM}) derived from {@link #scanEpochMillis()},
         * or {@value #UNDATED_SHARD_KEY} when the archive has no valid scan timestamp.
         */
        public String shardKey() {
            if (scanEpochMillis <= 0L) {
                return UNDATED_SHARD_KEY;
            }
            try {
                OffsetDateTime dt = Instant.ofEpochMilli(scanEpochMillis).atOffset(ZoneOffset.UTC);
                int year = dt.getYear();
                if (year < 1971 || year > 2999) {
                    return UNDATED_SHARD_KEY;
                }
                return internBounded(String.format(Locale.ROOT, "%04d-%02d", year, dt.getMonthValue()));
            } catch (Exception ignored) {
                return UNDATED_SHARD_KEY;
            }
        }

        /**
         * Returns the parent directory relative path (e.g. {@code 2026/11/20/SCANNER}),
         * or empty string if the archive sits directly in the share root.
         */
        public String parentDir() {
            if (relativePath == null || relativePath.isEmpty()) {
                return "";
            }
            int slash = relativePath.lastIndexOf('/');
            return slash > 0 ? relativePath.substring(0, slash) : "";
        }

        public String metadataLruKey() {
            return uffUuid + ":" + archiveSizeBytes + ":" + archiveMtimeMillis;
        }

        public UffSummaryRecord compacted() {
            String[] normIds = (normalizedVehicleIds == null || normalizedVehicleIds.length == 0)
                    ? EMPTY_STRING_ARRAY
                    : normalizedVehicleIds;
            String[] dispIds = (displayVehicleIds == null || displayVehicleIds.length == 0)
                    ? EMPTY_STRING_ARRAY
                    : displayVehicleIds;
            short clampedAnn = annotationCount < 0 ? 0 : annotationCount;
            return new UffSummaryRecord(
                    uffUuid != null ? uffUuid : "",
                    internBounded(uffVersion),
                    archiveFileName != null ? archiveFileName : "",
                    relativePath != null ? relativePath : "",
                    archiveSizeBytes,
                    archiveMtimeMillis,
                    internBounded(scannerId),
                    internBounded(scannerManufacturer),
                    internBounded(scannerModel),
                    scanTimestamp != null ? scanTimestamp : "",
                    scanEpochMillis,
                    containerNum != null ? containerNum : "",
                    frontPlateNum != null ? frontPlateNum : "",
                    normIds,
                    dispIds,
                    hsCode != null ? hsCode : "",
                    boundGoodsDescription(goodsDescription),
                    containerWeightKg,
                    flags,
                    clampedAnn,
                    internBounded(analysisResult)
            );
        }

        public static UffSummaryRecord fromMetadata(UffCaseMetadata c) {
            boolean hasHemd = c.xrayFiles() != null
                    && c.xrayFiles().stream().anyMatch(x -> x.hemdEntryPath() != null && !x.hemdEntryPath().isEmpty());
            int bitmask = 0;
            if (c.previewEntryPath() != null && !c.previewEntryPath().isEmpty()) {
                bitmask |= FLAG_HAS_PREVIEW;
            }
            if (hasHemd) {
                bitmask |= FLAG_HAS_HEMD;
            }
            if (c.manifestEntryPath() != null && !c.manifestEntryPath().isEmpty()) {
                bitmask |= FLAG_HAS_MANIFEST_PDF;
            }
            if (c.radiationFiles() != null && !c.radiationFiles().isEmpty()) {
                bitmask |= FLAG_HAS_RADIATION_N42;
            }
            String[] normIds = (c.allNormalizedVehicleIds() == null || c.allNormalizedVehicleIds().isEmpty())
                    ? EMPTY_STRING_ARRAY
                    : c.allNormalizedVehicleIds().toArray(EMPTY_STRING_ARRAY);
            String[] dispIds = (c.allDisplayVehicleIds() == null || c.allDisplayVehicleIds().isEmpty())
                    ? EMPTY_STRING_ARRAY
                    : c.allDisplayVehicleIds().toArray(EMPTY_STRING_ARRAY);
            int rawAnnCount = c.annotations() != null ? c.annotations().size() : 0;
            short clampedAnn = (short) Math.max(0, Math.min(Short.MAX_VALUE, rawAnnCount));
            String hs = c.declaration() != null && c.declaration().hsCode() != null ? c.declaration().hsCode() : "";
            String goods = c.declaration() != null ? boundGoodsDescription(c.declaration().goodsDescription()) : "";
            return new UffSummaryRecord(
                    c.uffUuid() != null ? c.uffUuid() : "",
                    internBounded(c.uffVersion()),
                    c.archiveFileName() != null ? c.archiveFileName() : "",
                    c.relativePath() != null ? c.relativePath() : "",
                    c.archiveSizeBytes(),
                    c.archiveMtimeMillis(),
                    internBounded(c.scannerId()),
                    internBounded(c.scannerManufacturer()),
                    internBounded(c.scannerModel()),
                    c.scanTimestamp() != null ? c.scanTimestamp() : "",
                    c.scanEpochMillis(),
                    c.containerNum() != null ? c.containerNum() : "",
                    c.frontPlateNum() != null ? c.frontPlateNum() : "",
                    normIds,
                    dispIds,
                    hs,
                    goods,
                    c.containerWeightKg(),
                    bitmask,
                    clampedAnn,
                    internBounded(c.analysisResult())
            );
        }

        public UffSearchMatch toSearchMatch(boolean fuzzyMatch, String matchedIdentifier, Long refEpochMs) {
            Long deltaSec = refEpochMs != null ? (scanEpochMillis - refEpochMs) / 1000L : null;
            List<String> dispList = (displayVehicleIds == null || displayVehicleIds.length == 0)
                    ? List.of()
                    : List.of(displayVehicleIds);
            return new UffSearchMatch(
                    uffUuid,
                    uffVersion,
                    archiveFileName,
                    relativePath,
                    archiveSizeBytes,
                    scannerId,
                    scannerManufacturer,
                    scannerModel,
                    scanTimestamp,
                    scanEpochMillis,
                    containerNum,
                    frontPlateNum,
                    dispList,
                    hsCode,
                    goodsDescription,
                    containerWeightKg,
                    hasPreview(),
                    hasHemd(),
                    hasManifestPdf(),
                    hasRadiationN42(),
                    annotationCountInt(),
                    analysisResult,
                    fuzzyMatch,
                    matchedIdentifier,
                    deltaSec
            );
        }
    }
}
