package org.sensorhub.impl.utils.rad.cambio;

import gov.sandia.specutils.*;
import org.sensorhub.impl.utils.rad.RADHelper;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

public class CambioConverter {

    private static final String DATA_TEMP_DIR_PROPERTY = "oscar.data.tmpdir";
    public static final int MAX_INPUT_BYTES = 32 * 1024 * 1024;
    public static final int MAX_OUTPUT_BYTES = 32 * 1024 * 1024;
    public static final int ORTEC_CHN_HEADER_BYTES = 32;
    public static final int MAX_CHN_CHANNELS = 65_536;
    private static final Pattern SAFE_EXTENSION_BODY = Pattern.compile("^[a-zA-Z0-9]{1,8}$");

    static {
        SpecUtilsNativeLoader.load();
    }

    public CambioConverter() {
    }

    public Set<String> getSupportedInputFormats() {
        Set<String> formats = new LinkedHashSet<>();
        formats.add("n42");
        formats.add("N42_2006");
        formats.add("N42_2012");
        formats.add("Spc");
        formats.add("Exploranium");
        formats.add("Pcf");
        formats.add("Chn");
        formats.add("SpeIaea");
        formats.add("TxtOrCsv");
        formats.add("Cnf");
        formats.add("TracsMps");
        formats.add("Aram");
        formats.add("SPMDailyFile");
        formats.add("AmptekMca");
        formats.add("MicroRaider");
        formats.add("RadiaCode");
        formats.add("OrtecListMode");
        formats.add("LsrmSpe");
        formats.add("Tka");
        formats.add("MultiAct");
        formats.add("Phd");
        formats.add("Lzs");
        formats.add("ScanDataXml");
        formats.add("Json");
        formats.add("CaenHexagonGXml");
        return formats;
    }

    public Set<String> getSupportedOutputFormats() {
        Set<String> formats = new LinkedHashSet<>();
        formats.add("Txt");
        formats.add("Csv");
        formats.add("Pcf");
        formats.add("n42");
        formats.add("N42_2006");
        formats.add("N42_2012");
        formats.add("Chn");
        formats.add("SpcBinaryInt");
        formats.add("SpcBinaryFloat");
        formats.add("SpcAscii");
        formats.add("ExploraniumGr130v0");
        formats.add("ExploraniumGr135v2");
        formats.add("SpeIaea");
        formats.add("Cnf");
        formats.add("Tka");
        formats.add("HtmlD3");
        return formats;
    }

    public SpectrumInfo readSpectrumInfo(File inputFile) throws CambioException {
        return readSpectrumInfo(inputFile, ParserType.Auto);
    }

    public SpectrumInfo readSpectrumInfo(File inputFile, ParserType parserType) throws CambioException {
        try {
            validateInputFileBeforeJni(inputFile, parserType);
        } catch (IOException | IllegalArgumentException e) {
            throw new CambioException("Invalid spectrum input file: " + e.getMessage(), e);
        }
        SpecFile specFile = new SpecFile();
        try {
            if (!specFile.load_file(inputFile.getAbsolutePath(), parserType, "")) {
                throw new CambioException("Failed to load spectrum file: " + inputFile.getAbsolutePath());
            }
            return extractSpectrumInfo(specFile, inputFile.getName());
        } finally {
            specFile.delete();
        }
    }

    public SpectrumInfo readSpectrumInfo(InputStream inputStream, String filename) throws CambioException {
        return readSpectrumInfo(inputStream, filename, ParserType.Auto);
    }

    public SpectrumInfo readSpectrumInfo(InputStream inputStream, String filename, ParserType parserType) throws CambioException {
        File tempFile = null;
        try {
            tempFile = createTempFile(inputStream, filename);
            return readSpectrumInfo(tempFile, parserType);
        } catch (IOException e) {
            throw new CambioException("Failed to read spectrum from stream", e);
        } finally {
            deleteTempFile(tempFile);
        }
    }

    public ConversionResult convert(ConversionRequest request) throws CambioException {
        File tempInputFile = null;
        SpecFile specFile = null;

        try {
            File inputFile;
            if (request.getInputFile() != null) {
                inputFile = request.getInputFile();
            } else {
                tempInputFile = createTempFile(request.getInputStream(), request.getInputFilename());
                inputFile = tempInputFile;
            }

            validateInputFileBeforeJni(inputFile, request.getInputFormat());

            specFile = new SpecFile();
            if (!specFile.load_file(inputFile.getAbsolutePath(), request.getInputFormat(), "")) {
                return new ConversionResult.Builder()
                        .successful(false)
                        .errorMessage("Failed to load spectrum file: " + inputFile.getAbsolutePath())
                        .outputFormat(request.getOutputFormat())
                        .build();
            }

            SpectrumInfo spectrumInfo = extractSpectrumInfo(specFile, inputFile.getName());
            List<String> warnings = extractWarnings(specFile);

            if (request.getOutputFile() != null) {
                writeToFile(specFile, request);
                return new ConversionResult.Builder()
                        .successful(true)
                        .outputFile(request.getOutputFile())
                        .outputFormat(request.getOutputFormat())
                        .spectrumInfo(spectrumInfo)
                        .warnings(warnings)
                        .build();
            } else {
                byte[] outputBytes = writeToBytes(specFile, request);
                return new ConversionResult.Builder()
                        .successful(true)
                        .outputBytes(outputBytes)
                        .outputFormat(request.getOutputFormat())
                        .spectrumInfo(spectrumInfo)
                        .warnings(warnings)
                        .build();
            }
        } catch (CambioException ce) {
            throw ce;
        } catch (Exception e) {
            throw new CambioException("Conversion failed: " + e.getMessage(), e);
        } finally {
            if (specFile != null) {
                specFile.delete();
            }
            deleteTempFile(tempInputFile);
        }
    }

    public byte[] convertToN42(File inputFile) throws CambioException {
        return convertToN42(inputFile, ParserType.Auto);
    }

    public byte[] convertToN42(File inputFile, ParserType inputFormat) throws CambioException {
        ConversionRequest request = new ConversionRequest.Builder()
                .inputFile(inputFile)
                .inputFormat(inputFormat)
                .outputFormat(SaveSpectrumAsType.N42_2012)
                .build();

        ConversionResult result = convert(request);
        if (!result.isSuccessful()) {
            throw new CambioException("Conversion to N42 failed: " + result.getErrorMessage());
        }
        return result.getOutputBytes();
    }

    public byte[] convertToN42(InputStream inputStream, String filename) throws CambioException {
        if (!SpecUtilsNativeLoader.isAvailable())
            throw new CambioException("SpecUtils native library is not loaded. Cambio conversion unavailable.");
        return convertToN42(inputStream, filename, ParserType.Auto);
    }

    public byte[] convertToN42(InputStream inputStream, String filename, ParserType inputFormat) throws CambioException {
        ConversionRequest request = new ConversionRequest.Builder()
                .inputStream(inputStream, filename)
                .inputFormat(inputFormat)
                .outputFormat(SaveSpectrumAsType.N42_2012)
                .build();

        ConversionResult result = convert(request);
        if (!result.isSuccessful()) {
            throw new CambioException("Conversion to N42 failed: " + result.getErrorMessage());
        }
        return result.getOutputBytes();
    }

    public void convertToN42File(File inputFile, File outputFile) throws CambioException {
        convertToN42File(inputFile, outputFile, ParserType.Auto);
    }

    public void convertToN42File(File inputFile, File outputFile, ParserType inputFormat) throws CambioException {
        ConversionRequest request = new ConversionRequest.Builder()
                .inputFile(inputFile)
                .inputFormat(inputFormat)
                .outputFormat(SaveSpectrumAsType.N42_2012)
                .outputFile(outputFile)
                .build();

        ConversionResult result = convert(request);
        if (!result.isSuccessful()) {
            throw new CambioException("Conversion to N42 file failed: " + result.getErrorMessage());
        }
    }

    private SpectrumInfo extractSpectrumInfo(SpecFile specFile, String filename) {
        List<String> detectorNames = new ArrayList<>();
        StringVector names = specFile.detector_names();
        for (int i = 0; i < names.size(); i++) {
            detectorNames.add(names.get(i));
        }

        List<Integer> detectorNumbers = new ArrayList<>();
        IntVector numbers = specFile.detector_numbers();
        for (int i = 0; i < numbers.size(); i++) {
            detectorNumbers.add(numbers.get(i));
        }

        List<String> remarks = new ArrayList<>();
        StringVector remarksVector = specFile.remarks();
        for (int i = 0; i < remarksVector.size(); i++) {
            remarks.add(remarksVector.get(i));
        }

        List<String> parseWarnings = new ArrayList<>();
        StringVector warningsVector = specFile.parse_warnings();
        for (int i = 0; i < warningsVector.size(); i++) {
            parseWarnings.add(warningsVector.get(i));
        }

        return new SpectrumInfo.Builder()
                .uuid(specFile.uuid())
                .filename(filename)
                .instrumentType(specFile.instrument_type())
                .manufacturer(specFile.manufacturer())
                .instrumentModel(specFile.instrument_model())
                .instrumentId(specFile.instrument_id())
                .detectorType(specFile.detector_type().toString())
                .locationName(specFile.measurement_location_name())
                .latitude(specFile.mean_latitude())
                .longitude(specFile.mean_longitude())
                .hasGpsInfo(specFile.has_gps_info())
                .gammaLiveTime(specFile.gamma_live_time())
                .gammaRealTime(specFile.gamma_real_time())
                .gammaCountSum(specFile.gamma_count_sum())
                .neutronCountSum(specFile.neutron_counts_sum())
                .containsNeutrons(specFile.contained_neutron())
                .numMeasurements(specFile.num_measurements())
                .numGammaChannels(specFile.num_gamma_channels())
                .detectorNames(detectorNames)
                .detectorNumbers(detectorNumbers)
                .remarks(remarks)
                .parseWarnings(parseWarnings)
                .build();
    }

    private List<String> extractWarnings(SpecFile specFile) {
        List<String> warnings = new ArrayList<>();
        StringVector warningsVector = specFile.parse_warnings();
        for (int i = 0; i < warningsVector.size(); i++) {
            warnings.add(warningsVector.get(i));
        }
        return warnings;
    }

    private void writeToFile(SpecFile specFile, ConversionRequest request) throws CambioException {
        try {
            if (request.getSampleNumbers() != null && request.getDetectorNumbers() != null) {
                IntVector sampleNums = new IntVector();
                for (Integer num : request.getSampleNumbers()) {
                    sampleNums.add(num);
                }
                IntVector detNums = new IntVector();
                for (Integer num : request.getDetectorNumbers()) {
                    detNums.add(num);
                }
                specFile.write_to_file(request.getOutputFile().getAbsolutePath(), sampleNums, detNums, request.getOutputFormat());
            } else {
                specFile.write_to_file(request.getOutputFile().getAbsolutePath(), request.getOutputFormat());
            }
        } catch (Exception e) {
            throw new CambioException("Failed to write output file: " + e.getMessage(), e);
        }
    }

    private byte[] writeToBytes(SpecFile specFile, ConversionRequest request) throws CambioException {
        File tempOutputFile = null;
        try {
            String extension = getExtensionForFormat(request.getOutputFormat());
            tempOutputFile = createDataTempFile("cambio_output_", extension);
            // SpecUtils won't overwrite existing files, so delete the temp file first
            tempOutputFile.delete();

            if (request.getSampleNumbers() != null && request.getDetectorNumbers() != null) {
                IntVector sampleNums = new IntVector();
                for (Integer num : request.getSampleNumbers()) {
                    sampleNums.add(num);
                }
                IntVector detNums = new IntVector();
                for (Integer num : request.getDetectorNumbers()) {
                    detNums.add(num);
                }
                specFile.write_to_file(tempOutputFile.getAbsolutePath(), sampleNums, detNums, request.getOutputFormat());
            } else {
                specFile.write_to_file(tempOutputFile.getAbsolutePath(), request.getOutputFormat());
            }

            long outputSize = Files.size(tempOutputFile.toPath());
            if (outputSize > MAX_OUTPUT_BYTES) {
                throw new CambioException("Converted spectrum output (" + outputSize
                        + " B) exceeds maximum allowed size of " + MAX_OUTPUT_BYTES + " B");
            }
            return Files.readAllBytes(tempOutputFile.toPath());
        } catch (IOException e) {
            throw new CambioException("Failed to write output to bytes: " + e.getMessage(), e);
        } finally {
            deleteTempFile(tempOutputFile);
        }
    }

    private String getExtensionForFormat(SaveSpectrumAsType format) {
        if (format == SaveSpectrumAsType.N42_2006 || format == SaveSpectrumAsType.N42_2012) {
            return ".n42";
        } else if (format == SaveSpectrumAsType.Pcf) {
            return ".pcf";
        } else if (format == SaveSpectrumAsType.Csv) {
            return ".csv";
        } else if (format == SaveSpectrumAsType.Txt) {
            return ".txt";
        } else if (format == SaveSpectrumAsType.Chn) {
            return ".chn";
        } else if (format == SaveSpectrumAsType.SpcBinaryInt || format == SaveSpectrumAsType.SpcBinaryFloat || format == SaveSpectrumAsType.SpcAscii) {
            return ".spc";
        } else if (format == SaveSpectrumAsType.SpeIaea) {
            return ".spe";
        } else if (format == SaveSpectrumAsType.Cnf) {
            return ".cnf";
        } else if (format == SaveSpectrumAsType.Tka) {
            return ".tka";
        } else if (format == SaveSpectrumAsType.HtmlD3) {
            return ".html";
        } else {
            return ".dat";
        }
    }

    /**
     * Returns {@code true} when the first non-whitespace byte (after an optional UTF-8 BOM)
     * is {@code '<'}, indicating an XML payload regardless of declared filename or MIME type.
     */
    public static boolean looksLikeXml(byte[] data) {
        if (data == null || data.length == 0) {
            return false;
        }
        int offset = 0;
        if (data.length >= 3
                && (data[0] & 0xFF) == 0xEF
                && (data[1] & 0xFF) == 0xBB
                && (data[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        while (offset < data.length && (data[offset] == ' ' || data[offset] == '\t'
                || data[offset] == '\r' || data[offset] == '\n')) {
            offset++;
        }
        return offset < data.length && data[offset] == '<';
    }

    /**
     * Strictly validates an ORTEC Maestro binary {@code .chn} spectrum payload:
     * 32-byte header with little-endian signed {@code int16} type {@code == -1},
     * {@code 1 <= numChannels <= 65_536}, and total size in {@code [32 + 4 * numChannels, 32 MiB]}.
     */
    public static void validateOrtecChnBytes(byte[] data) {
        if (data == null || data.length < ORTEC_CHN_HEADER_BYTES) {
            throw new IllegalArgumentException("ORTEC CHN file is truncated (requires at least 32-byte header)");
        }
        if (data.length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("ORTEC CHN file exceeds maximum allowed size of " + MAX_INPUT_BYTES + " bytes");
        }
        validateOrtecChnHeaderAndSize(data, data.length);
    }

    /**
     * Strictly validates an ORTEC Maestro binary {@code .chn} file on disk before JNI ingestion.
     */
    public static void validateOrtecChnFile(File inputFile) throws IOException {
        if (inputFile == null || !inputFile.isFile()) {
            throw new IOException("ORTEC CHN file does not exist");
        }
        long fileSize = Files.size(inputFile.toPath());
        if (fileSize < ORTEC_CHN_HEADER_BYTES) {
            throw new IllegalArgumentException("ORTEC CHN file is truncated (requires at least 32-byte header)");
        }
        if (fileSize > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("ORTEC CHN file exceeds maximum allowed size of " + MAX_INPUT_BYTES + " bytes");
        }
        byte[] header = new byte[ORTEC_CHN_HEADER_BYTES];
        try (InputStream in = Files.newInputStream(inputFile.toPath())) {
            int off = 0;
            while (off < header.length) {
                int n = in.read(header, off, header.length - off);
                if (n < 0) {
                    throw new IllegalArgumentException("ORTEC CHN file is truncated (requires at least 32-byte header)");
                }
                off += n;
            }
        }
        validateOrtecChnHeaderAndSize(header, fileSize);
    }

    private static void validateOrtecChnHeaderAndSize(byte[] header, long totalBytes) {
        short type = (short) ((header[0] & 0xFF) | ((header[1] & 0xFF) << 8));
        if (type != -1) {
            throw new IllegalArgumentException("Invalid ORTEC CHN header magic type (expected -1, got " + type + ")");
        }
        int numChannels = (header[30] & 0xFF) | ((header[31] & 0xFF) << 8);
        if (numChannels < 1 || numChannels > MAX_CHN_CHANNELS) {
            throw new IllegalArgumentException("Invalid ORTEC CHN channel count: " + numChannels
                    + " (must be in 1.." + MAX_CHN_CHANNELS + ")");
        }
        long minRequiredBytes = ORTEC_CHN_HEADER_BYTES + 4L * numChannels;
        if (totalBytes < minRequiredBytes) {
            throw new IllegalArgumentException("ORTEC CHN file size (" + totalBytes
                    + " B) is smaller than declared " + numChannels + " channels (" + minRequiredBytes + " B)");
        }
    }

    /**
     * Pre-JNI validation gate executed before passing any untrusted file to native {@code SpecUtils}:
     * enforces {@value #MAX_INPUT_BYTES}-byte size cap, XXE/DOCTYPE validation whenever the payload
     * begins with XML ({@code '<'}), and ORTEC {@code .chn} header/size validation.
     */
    public static void validateInputFileBeforeJni(File inputFile, ParserType parserType) throws IOException {
        if (inputFile == null || !inputFile.isFile()) {
            throw new IOException("Spectrum input file does not exist");
        }
        long fileSize = Files.size(inputFile.toPath());
        if (fileSize <= 0L) {
            throw new IOException("Spectrum input file is empty");
        }
        if (fileSize > MAX_INPUT_BYTES) {
            throw new IOException("Spectrum input file (" + fileSize
                    + " B) exceeds maximum allowed size of " + MAX_INPUT_BYTES + " B");
        }

        byte[] probe = new byte[(int) Math.min(fileSize, 4096L)];
        try (InputStream in = Files.newInputStream(inputFile.toPath())) {
            int off = 0;
            while (off < probe.length) {
                int n = in.read(probe, off, probe.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
        }

        if (looksLikeXml(probe)) {
            byte[] allBytes = Files.readAllBytes(inputFile.toPath());
            RADHelper.validateSpectroscopicXml(allBytes);
            return;
        }

        String lowerName = inputFile.getName().toLowerCase(Locale.ROOT);
        if (parserType == ParserType.Chn || lowerName.endsWith(".chn")) {
            validateOrtecChnFile(inputFile);
        }
    }

    static String sanitizeTempExtension(String filename) throws IOException {
        if (filename == null || filename.isBlank()) {
            return "";
        }
        if (filename.indexOf('\0') >= 0) {
            throw new IOException("Invalid spectrum filename: contains null byte");
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0) {
            if (filename.indexOf('/') >= 0 || filename.indexOf('\\') >= 0) {
                throw new IOException("Invalid spectrum filename: path separator without safe extension");
            }
            return "";
        }
        String extBody = filename.substring(dot + 1);
        if (!SAFE_EXTENSION_BODY.matcher(extBody).matches()) {
            throw new IOException("Invalid spectrum file extension: must match ^[a-zA-Z0-9]{1,8}$");
        }
        switch (extBody.toLowerCase(Locale.ROOT)) {
            case "n42": return ".n42";
            case "spe": return ".spe";
            case "chn": return ".chn";
            case "xml": return ".xml";
            case "pcf": return ".pcf";
            case "spc": return ".spc";
            case "cnf": return ".cnf";
            case "tka": return ".tka";
            case "txt": return ".txt";
            case "csv": return ".csv";
            case "phd": return ".phd";
            case "mca": return ".mca";
            case "dat": return ".dat";
            case "bin": return ".bin";
            case "json": return ".json";
            case "lis": return ".lis";
            case "lzs": return ".lzs";
            case "mps": return ".mps";
            case "aram": return ".aram";
            case "htm": return ".htm";
            case "html": return ".html";
            case "tmp": return ".tmp";
            default: return ".bin";
        }
    }

    public File createTempFile(InputStream inputStream, String filename) throws IOException {
        if (inputStream == null) {
            throw new IOException("Spectrum input stream is null");
        }
        String extension = sanitizeTempExtension(filename);
        File tempFile = createDataTempFile("cambio_input_", extension);
        boolean completed = false;
        try (FileOutputStream fos = new FileOutputStream(tempFile)) {
            byte[] buffer = new byte[8192];
            long totalBytes = 0L;
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                totalBytes += bytesRead;
                if (totalBytes > MAX_INPUT_BYTES) {
                    throw new IOException("Spectrum input stream exceeds maximum allowed size of "
                            + MAX_INPUT_BYTES + " bytes");
                }
                fos.write(buffer, 0, bytesRead);
            }
            completed = true;
            return tempFile;
        } finally {
            if (!completed) {
                deleteTempFile(tempFile);
            }
        }
    }

    static File createDataTempFile(String prefix, String extension) throws IOException {
        String safeExtension = (extension == null || extension.isEmpty()) ? "" : sanitizeTempExtension("f" + extension);
        Path tempDir = dataTempDirectory().toPath().toRealPath();
        Path created = Files.createTempFile(tempDir, prefix, safeExtension).toAbsolutePath().normalize();
        if (!created.startsWith(tempDir)) {
            Files.deleteIfExists(created);
            throw new IOException("Temporary file resolved outside managed data temp directory");
        }
        return created.toFile();
    }

    static File dataTempDirectory() throws IOException {
        String configured = System.getProperty(DATA_TEMP_DIR_PROPERTY);
        boolean managed = configured != null;
        if (managed && configured.isBlank())
            throw new IOException(DATA_TEMP_DIR_PROPERTY + " must not be blank");
        String selected = managed ? configured : System.getProperty("java.io.tmpdir");
        if (selected == null || selected.isBlank())
            throw new IOException("temporary directory is not configured");

        Path requested = Path.of(selected);
        if (managed && !requested.isAbsolute())
            throw new IOException(DATA_TEMP_DIR_PROPERTY + " must be absolute");

        Path normalized = requested.toAbsolutePath().normalize();
        Path real = normalized.toRealPath();
        if (managed && !normalized.equals(real))
            throw new IOException(DATA_TEMP_DIR_PROPERTY + " must not contain symbolic links or aliases");
        if (!Files.isDirectory(real) || !Files.isWritable(real))
            throw new IOException("temporary directory must be an existing writable directory");
        if (managed) {
            String nativeTemp = System.getProperty("java.io.tmpdir");
            if (nativeTemp != null && !nativeTemp.isBlank()
                && real.equals(Path.of(nativeTemp).toAbsolutePath().normalize().toRealPath()))
                throw new IOException(DATA_TEMP_DIR_PROPERTY + " must differ from java.io.tmpdir");
        }
        return real.toFile();
    }

    private void deleteTempFile(File tempFile) {
        if (tempFile != null && tempFile.exists()) {
            tempFile.delete();
        }
    }
}
