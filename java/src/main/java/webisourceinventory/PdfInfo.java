package webisourceinventory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Reads the one fact about a PDF that needs no PDF library: how many pages it has. */
public final class PdfInfo {
    private static final Pattern PAGE_OBJECT = Pattern.compile("/Type\\s*/Page(?![A-Za-z])");
    private static final Pattern STREAM_BODY = Pattern.compile("stream\\r?\\n(.*?)\\r?\\nendstream", Pattern.DOTALL);

    private PdfInfo() {
    }

    /** Number of pages, or null when the bytes are not a PDF or no page object was found. */
    public static Integer pageCount(byte[] pdf) {
        var text = new String(pdf, StandardCharsets.ISO_8859_1);
        if (!text.startsWith("%PDF")) {
            return null;
        }

        var pages = count(text);
        if (pages > 0) {
            return pages;
        }

        // Newer PDFs keep their objects inside compressed streams.
        var streams = STREAM_BODY.matcher(text);
        while (streams.find()) {
            var inflated = inflate(streams.group(1).getBytes(StandardCharsets.ISO_8859_1));
            if (inflated != null) {
                pages += count(new String(inflated, StandardCharsets.ISO_8859_1));
            }
        }

        return pages > 0 ? pages : null;
    }

    private static int count(String text) {
        var m = PAGE_OBJECT.matcher(text);
        var n = 0;
        while (m.find()) {
            n++;
        }

        return n;
    }

    /** The zlib-inflated bytes, or null when the stream is not deflate data (an image, a font): it cannot hold page objects. */
    private static byte[] inflate(byte[] data) {
        var inflater = new Inflater();
        try {
            inflater.setInput(data);
            var out = new ByteArrayOutputStream();
            var buffer = new byte[8192];
            while (!inflater.finished()) {
                var n = inflater.inflate(buffer);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }

                out.write(buffer, 0, n);
            }

            return out.toByteArray();
        } catch (DataFormatException ex) {
            return null;
        } finally {
            inflater.end();
        }
    }
}
