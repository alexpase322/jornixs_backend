package com.apv.chronotrack.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;

/** The QR image of a scan sign and its printable poster. */
@Service
public class ScanSignFileService {

    private static final int QR_PIXELS = 720;
    private static final float QR_POINTS = 330;
    private static final int LONGEST_NAME = 120;

    private static final Font TITLE = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 30);
    private static final Font STEP = FontFactory.getFont(FontFactory.HELVETICA, 15);
    private static final Font LINK = FontFactory.getFont(FontFactory.HELVETICA, 9, Color.DARK_GRAY);

    public byte[] qrPng(String url) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0,
                    Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.MARGIN, 4));
            int scale = Math.max(1, QR_PIXELS / matrix.getWidth());
            int size = matrix.getWidth() * scale;
            BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_BYTE_BINARY);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    image.setRGB(x, y, matrix.get(x / scale, y / scale) ? 0x000000 : 0xFFFFFF);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (WriterException | IOException e) {
            throw new IllegalStateException("Could not create the QR code.", e);
        }
    }

    /** One letter-size page. */
    public byte[] posterPdf(ScanSignService.Poster poster) {
        Document document = new Document(PageSize.LETTER, 50, 50, 45, 40);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfWriter.getInstance(document, out);
        document.open();
        add(document, shorten(poster.companyName()), name(poster.companyName(), 18), 0);
        add(document, "Scan to record your time", TITLE, 12);
        add(document, shorten(poster.workplaceName()), name(poster.workplaceName(), 22), 8);
        try {
            Image qr = Image.getInstance(qrPng(poster.url()));
            qr.scaleAbsolute(QR_POINTS, QR_POINTS);
            qr.setAlignment(Element.ALIGN_CENTER);
            document.add(qr);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create the sign.", e);
        }
        add(document, "1. Point your phone's camera at the code and open the link.", STEP, 6);
        add(document, "2. The first time, sign in with your Jornixs e-mail and password.", STEP, 8);
        add(document, "3. Scan when you arrive, at lunch, and when you leave.", STEP, 8);
        add(document, poster.url(), LINK, 20);
        document.close();
        return out.toByteArray();
    }

    private static void add(Document document, String text, Font font, float space) {
        Paragraph paragraph = new Paragraph(text, font);
        paragraph.setAlignment(Element.ALIGN_CENTER);
        paragraph.setSpacingBefore(space);
        document.add(paragraph);
    }

    /** Long names get a smaller font, so everything stays on one page. */
    private static Font name(String text, int size) {
        int length = shorten(text).length();
        return FontFactory.getFont(FontFactory.HELVETICA_BOLD, length > 80 ? size * 0.6f : length > 40 ? size * 0.8f : size);
    }

    private static String shorten(String text) {
        String name = text != null ? text.trim() : "";
        return name.length() > LONGEST_NAME ? name.substring(0, LONGEST_NAME - 3) + "..." : name;
    }
}
