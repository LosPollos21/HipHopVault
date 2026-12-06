package de.vault.hiphop.next;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class BarcodeDecoderTest {
    @Test public void decodesRetailCodesFromCameraLuma() throws Exception {
        assertBarcode("4006381333931", BarcodeFormat.EAN_13, "4006381333931");
        assertBarcode("96385074", BarcodeFormat.EAN_8, "96385074");
        assertBarcode("036000291452", BarcodeFormat.UPC_A, "036000291452");
        assertBarcode("04252614", BarcodeFormat.UPC_E, "042100005264");
    }

    private static void assertBarcode(String printed, BarcodeFormat format, String expected) throws Exception {
        BitMatrix barcode = new MultiFormatWriter().encode(printed, format, 400, 180,
                Collections.singletonMap(EncodeHintType.MARGIN, 32));
        int w = barcode.getWidth(), h = barcode.getHeight();
        byte[] horizontal = new byte[w * h], vertical = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                byte shade = (byte) (barcode.get(x, y) ? 16 : 235);
                horizontal[y * w + x] = shade;
                vertical[x * h + (h - 1 - y)] = shade;
            }
        }
        assertEquals(format.toString(), expected, BarcodeDecoder.decode(horizontal, w, h));
        assertEquals(format + " rotated", expected, BarcodeDecoder.decode(vertical, h, w));
    }

    @Test public void manualCodePreservesLeadingZerosAndChecksDigits() {
        assertEquals("036000291452", BarcodeDecoder.normalizeGtin(" 0 36000-29145 2 "));
        assertEquals("4006381333931", BarcodeDecoder.normalizeGtin("4006381333931"));
        assertEquals("04006381333931", BarcodeDecoder.normalizeGtin("04006381333931"));
        assertNull(BarcodeDecoder.normalizeGtin("036000291451"));
        assertNull(BarcodeDecoder.normalizeGtin("4006.381.333.931"));
        assertNull(BarcodeDecoder.normalizeGtin("03600029145"));
    }

    @Test public void ignoresCorruptAndUnrelatedFrames() {
        assertNull(BarcodeDecoder.decode(null, 120, 60));
        assertNull(BarcodeDecoder.decode(new byte[15], 120, 60));
        byte[] flat = new byte[120 * 60];
        Arrays.fill(flat, (byte) 235);
        assertNull(BarcodeDecoder.decode(flat, 120, 60));
    }
}
