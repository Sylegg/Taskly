package com.taskly.booking;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;

final class VietQrImage {
    private VietQrImage() {}

    static String png(String original, long remaining, long requested) {
        try {
            String payload = remaining == requested ? original : withAmount(original, remaining);
            var bits = new QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 400, 400,
                    Map.of(EncodeHintType.CHARACTER_SET, "UTF-8"));
            var image = new BufferedImage(bits.getWidth(), bits.getHeight(), BufferedImage.TYPE_BYTE_BINARY);
            for (int y = 0; y < bits.getHeight(); y++) {
                for (int x = 0; x < bits.getWidth(); x++) image.setRGB(x,y,bits.get(x,y)?0xff000000:0xffffffff);
            }
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", bytes);
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (Exception invalid) {
            // Exact transfer instructions remain available if the provider QR cannot be rendered.
            return null;
        }
    }

    static String withAmount(String original,long amount) {
        String digits = Long.toString(amount);
        String replacement = "54" + String.format(Locale.ROOT,"%02d",digits.length()) + digits;
        var result = new StringBuilder();
        boolean replaced = false;
        for (int offset=0; offset+4<=original.length();) {
            String tag=original.substring(offset,offset+2);
            int length=Integer.parseInt(original.substring(offset+2,offset+4));
            int end=offset+4+length;
            if (end>original.length()) throw new IllegalArgumentException("Invalid VietQR field");
            if ("63".equals(tag)) {
                if (!replaced || length!=4 || end!=original.length()) throw new IllegalArgumentException("Invalid VietQR checksum");
                result.append("6304");
                return result + String.format(Locale.ROOT,"%04X",crc(result.toString()));
            }
            if ("54".equals(tag)) {
                if (replaced) throw new IllegalArgumentException("Duplicate VietQR amount");
                result.append(replacement);
                replaced=true;
            } else result.append(original,offset,end);
            offset=end;
        }
        throw new IllegalArgumentException("Missing VietQR checksum");
    }

    private static int crc(String value) {
        int checksum=0xffff;
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            checksum ^= (b & 0xff) << 8;
            for (int bit=0; bit<8; bit++) checksum=((checksum<<1)^((checksum&0x8000)!=0?0x1021:0))&0xffff;
        }
        return checksum;
    }
}
