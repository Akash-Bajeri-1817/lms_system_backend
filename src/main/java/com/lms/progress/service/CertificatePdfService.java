package com.lms.progress.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.lms.progress.entity.Certificate;
import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.lowagie.text.pdf.draw.LineSeparator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Generates PDF completion certificates with embedded verification QR codes using OpenPDF.
 */
@Slf4j
@Service
public class CertificatePdfService {

    @Value("${application.base-url:http://localhost:8080}")
    private String baseUrl;

    /**
     * Renders a landscape A4 certificate PDF as a byte array.
     */
    public byte[] generateCertificate(Certificate certificate)
            throws IOException, WriterException {

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4.rotate(), 60, 60, 40, 40);

        try {
            PdfWriter.getInstance(document, outputStream);
            document.open();

            Color primaryColor = new Color(79, 70, 229);
            Color goldColor = new Color(217, 174, 78);
            Color darkGray = new Color(75, 75, 75);
            Color titleDark = new Color(30, 30, 30);

            Font headerFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 28, primaryColor);
            Font subtitleFont = FontFactory.getFont(FontFactory.HELVETICA_OBLIQUE, 20, darkGray);
            Font bodyFont = FontFactory.getFont(FontFactory.HELVETICA, 14, darkGray);
            Font studentFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 34, primaryColor);
            Font courseFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 24, titleDark);
            Font labelFont = FontFactory.getFont(FontFactory.HELVETICA, 10, darkGray);
            Font valueFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 12, darkGray);

            Paragraph brand = new Paragraph("LMS PLATFORM", headerFont);
            brand.setAlignment(Element.ALIGN_CENTER);
            brand.setSpacingAfter(8f);
            document.add(brand);

            LineSeparator topLine = new LineSeparator(2f, 100f, goldColor, Element.ALIGN_CENTER, -2f);
            document.add(new Chunk(topLine));
            document.add(Chunk.NEWLINE);

            Paragraph title = new Paragraph("Certificate of Completion", subtitleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            title.setSpacingBefore(14f);
            title.setSpacingAfter(26f);
            document.add(title);

            Paragraph certifies = new Paragraph("This certifies that", bodyFont);
            certifies.setAlignment(Element.ALIGN_CENTER);
            certifies.setSpacingAfter(10f);
            document.add(certifies);

            String studentName = certificate.getStudent().getFirstName() + " "
                    + certificate.getStudent().getLastName();
            Paragraph studentParagraph = new Paragraph(studentName, studentFont);
            studentParagraph.setAlignment(Element.ALIGN_CENTER);
            studentParagraph.setSpacingAfter(12f);
            document.add(studentParagraph);

            Paragraph completedText = new Paragraph("has successfully completed", bodyFont);
            completedText.setAlignment(Element.ALIGN_CENTER);
            completedText.setSpacingAfter(10f);
            document.add(completedText);

            Paragraph courseTitle = new Paragraph(certificate.getCourse().getTitle(), courseFont);
            courseTitle.setAlignment(Element.ALIGN_CENTER);
            courseTitle.setSpacingAfter(28f);
            document.add(courseTitle);

            LineSeparator bottomLine = new LineSeparator(1f, 100f, goldColor, Element.ALIGN_CENTER, -2f);
            document.add(new Chunk(bottomLine));
            document.add(Chunk.NEWLINE);

            PdfPTable footer = new PdfPTable(3);
            footer.setWidthPercentage(100);
            footer.setSpacingBefore(16f);

            LocalDateTime issuedAt = certificate.getIssuedAt() != null
                    ? certificate.getIssuedAt()
                    : LocalDateTime.now();
            String formattedDate = issuedAt.format(DateTimeFormatter.ofPattern("MMMM dd, yyyy"));

            footer.addCell(createFooterCell("Issue Date", formattedDate, labelFont, valueFont));
            footer.addCell(createFooterCell(
                    "Certificate Number",
                    certificate.getCertificateNumber(),
                    labelFont,
                    valueFont
            ));

            String normalizedBase = baseUrl != null && baseUrl.endsWith("/")
                    ? baseUrl.substring(0, baseUrl.length() - 1)
                    : (baseUrl != null ? baseUrl : "http://localhost:8080");
            String verifyUrl = normalizedBase + "/api/progress/certificates/verify/"
                    + certificate.getCertificateNumber();
            byte[] qrBytes = generateQRCode(verifyUrl, 120, 120);
            Image qrImage = Image.getInstance(qrBytes);
            qrImage.scaleAbsolute(72f, 72f);
            qrImage.setAlignment(Element.ALIGN_CENTER);

            PdfPCell qrCell = new PdfPCell();
            qrCell.setBorder(Rectangle.NO_BORDER);
            qrCell.setHorizontalAlignment(Element.ALIGN_CENTER);
            Paragraph scanLabel = new Paragraph("Scan to verify", labelFont);
            scanLabel.setAlignment(Element.ALIGN_CENTER);
            scanLabel.setSpacingAfter(4f);
            qrCell.addElement(scanLabel);
            qrCell.addElement(qrImage);
            footer.addCell(qrCell);

            document.add(footer);
        } catch (DocumentException e) {
            throw new IOException("Failed to build certificate PDF", e);
        } finally {
            if (document.isOpen()) {
                document.close();
            }
        }

        log.info("Certificate PDF generated for: {}", certificate.getCertificateNumber());
        return outputStream.toByteArray();
    }

    private PdfPCell createFooterCell(String label, String value, Font labelFont, Font valueFont) {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.NO_BORDER);
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);

        Paragraph labelPara = new Paragraph(label, labelFont);
        labelPara.setAlignment(Element.ALIGN_CENTER);
        labelPara.setSpacingAfter(4f);
        cell.addElement(labelPara);

        Paragraph valuePara = new Paragraph(value, valueFont);
        valuePara.setAlignment(Element.ALIGN_CENTER);
        cell.addElement(valuePara);

        return cell;
    }

    private byte[] generateQRCode(String content, int width, int height)
            throws WriterException, IOException {
        QRCodeWriter qrWriter = new QRCodeWriter();
        BitMatrix bitMatrix = qrWriter.encode(content, BarcodeFormat.QR_CODE, width, height);
        BufferedImage bufferedImage = MatrixToImageWriter.toBufferedImage(bitMatrix);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(bufferedImage, "PNG", baos);
        return baos.toByteArray();
    }
}
