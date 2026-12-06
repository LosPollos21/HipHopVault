package de.vault.hiphop.next;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.oned.UPCEReader;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

/** Pure, offline decoder for the retail barcodes typically printed on records and CDs. */
final class BarcodeDecoder {
    private static final Map<DecodeHintType, Object> HINTS = new EnumMap<>(DecodeHintType.class);

    static {
        HINTS.put(DecodeHintType.POSSIBLE_FORMATS, Arrays.asList(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8,
                BarcodeFormat.UPC_A, BarcodeFormat.UPC_E));
        HINTS.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
    }

    private static final int MAX_PIXELS = 4_194_304;

    private BarcodeDecoder() {}

    static String decode(byte[] luma, int width, int height) {
        long pixels = (long) width * height;
        if (luma == null || width < 32 || height < 32 || pixels > MAX_PIXELS
                || luma.length < pixels) return null;
        MultiFormatReader reader = new MultiFormatReader();
        reader.setHints(HINTS);
        String code = read(reader, luma, width, height);
        if (code != null) return code;

        // Camera callbacks are in sensor orientation, regardless of how the preview is displayed.
        // Try the perpendicular axis too, so portrait phones can read barcodes held normally.
        byte[] rotated = new byte[(int) pixels];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                rotated[x * height + (height - 1 - y)] = luma[y * width + x];
            }
        }
        return read(reader, rotated, height, width);
    }

    private static String read(MultiFormatReader reader, byte[] luma, int width, int height) {
        PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(luma, width, height,
                0, 0, width, height, false);
        try {
            Result match = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(source)));
            String code = match.getText();
            if (match.getBarcodeFormat() == BarcodeFormat.UPC_E) {
                code = UPCEReader.convertUPCEtoUPCA(code);
            }
            return normalizeGtin(code);
        } catch (NotFoundException noRetailBarcode) {
            return null;
        } finally {
            reader.reset();
        }
    }

    /** Returns the digits only, or null if the code is not a valid GTIN. Never drops leading zeros. */
    static String normalizeGtin(String raw) {
        if (raw == null || raw.length() > 40) return null;
        StringBuilder digits = new StringBuilder(14);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
            else if (!Character.isWhitespace(c) && c != '-') return null;
        }
        int n = digits.length();
        if (n != 8 && n != 12 && n != 13 && n != 14) return null;
        int sum = 0;
        for (int i = n - 2, weight = 3; i >= 0; i--, weight = 4 - weight) {
            sum += weight * (digits.charAt(i) - '0');
        }
        return digits.charAt(n - 1) - '0' == (10 - sum % 10) % 10 ? digits.toString() : null;
    }
}
