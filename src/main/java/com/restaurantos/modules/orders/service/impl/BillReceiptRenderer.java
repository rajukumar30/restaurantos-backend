package com.restaurantos.modules.orders.service.impl;

import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Component;
import java.io.*;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import com.restaurantos.modules.gst.GstAmounts;
import com.restaurantos.modules.gst.GstDto;
import com.restaurantos.modules.gst.Gstin;

/** Pure PDF rendering; every billed item is included, with page breaks as needed. */
@Component
public class BillReceiptRenderer {
    public byte[] render(String billNumber, String tableName, List<String> items, BigDecimal total) throws IOException {
        return render(billNumber,tableName,items,total,false);
    }

    byte[] render(String billNumber, String location, List<String> items, BigDecimal total, boolean pickup) throws IOException {
        return document(List.of(new Line(true,16,"ORVILO - PAID RECEIPT"), reference(pickup,billNumber), place(pickup,location)),
                items, List.of(new Line(true,13,"TOTAL PAID: INR " + total)), "ORVILO - RECEIPT CONTINUED", reference(pickup,billNumber));
    }

    /** A GST tax invoice, or a bill of supply for a restaurant under the composition scheme. */
    byte[] renderInvoice(GstDto.Invoice invoice, String billNumber, String location, List<String> items, boolean pickup) throws IOException {
        var profile = invoice.profile();
        var amounts = invoice.amounts();
        boolean composition = profile.scheme() == GstDto.Scheme.COMPOSITION;
        String title = composition ? "BILL OF SUPPLY" : "TAX INVOICE";
        var number = new Line(true,11,(composition ? "Bill of supply no: " : "Invoice no: ") + invoice.number());
        var header = new ArrayList<Line>();
        header.add(new Line(true,16,title));
        if (composition) header.add(new Line(false,10,"Composition taxable person, not eligible to collect tax on supplies"));
        wrap(profile.legalName()).forEach(text -> header.add(new Line(true,12,text)));
        wrap(profile.address()).forEach(text -> header.add(new Line(false,10,text)));
        header.add(new Line(false,10,"GSTIN: " + profile.gstin() + "   State: " + Gstin.state(profile.gstin())
                + " (" + profile.gstin().substring(0,2) + ")"));
        header.add(number);
        header.add(new Line(false,10,"Date: " + DATE.format(invoice.issuedAt())));
        header.add(reference(pickup,billNumber));
        header.add(place(pickup,location));
        header.add(new Line(false,10,"Restaurant service (SAC " + GstDto.SAC + ")"
                + (composition || !profile.pricesIncludeTax() ? "" : " - item prices include GST")));
        var footer = new ArrayList<Line>();
        if (!composition) {
            String half = profile.rate().divide(BigDecimal.TWO).stripTrailingZeros().toPlainString();
            footer.add(new Line(false,10,"Taxable value: INR " + GstAmounts.rupees(amounts.taxable())));
            footer.add(new Line(false,10,"CGST @ " + half + "%: INR " + GstAmounts.rupees(amounts.cgst())));
            footer.add(new Line(false,10,Gstin.localTax(profile.gstin()) + " @ " + half + "%: INR " + GstAmounts.rupees(amounts.sgst())));
        }
        footer.add(new Line(true,13,"TOTAL PAID: INR " + GstAmounts.rupees(amounts.total())));
        footer.add(new Line(false,9,"Computer-generated " + (composition ? "bill of supply" : "invoice") + "."));
        return document(header,items,footer,title + " CONTINUED",number);
    }

    private record Line(boolean bold, int size, String text) {}
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm").withZone(ZoneId.of("Asia/Kolkata"));
    private static Line reference(boolean pickup, String number) { return new Line(false,11,(pickup ? "Pickup: " : "Bill: ") + number); }
    private static Line place(boolean pickup, String location) { return new Line(false,11,(pickup ? "Branch: " : "Table: ") + location); }

    /** Legal details must never be cut short, so long text continues on the next line. */
    private static List<String> wrap(String text) {
        var lines = new ArrayList<String>();
        String rest = text.trim();
        while (rest.length() > 75) {
            int cut = rest.lastIndexOf(' ',75);
            if (cut <= 0) cut = 75;
            lines.add(rest.substring(0,cut));
            rest = rest.substring(cut).trim();
        }
        lines.add(rest);
        return lines;
    }

    private byte[] document(List<Line> header, List<String> items, List<Line> footer, String continuedTitle, Line continuedReference)
        throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            PDPageContentStream stream = newPage(document);
            try {
                float y = 790;
                for (Line line : header) y = write(stream,line.bold() ? bold : regular,line.size(),y,line.text());
                y -= 12;
                for (String item : items) {
                    if (y < 100) {
                        stream.close();
                        stream = newPage(document);
                        y = write(stream,bold,12,790,continuedTitle);
                        y = write(stream,regular,10,y,continuedReference.text());
                        y -= 12;
                    }
                    y = write(stream,regular,10,y,item);
                }
                // Keep the totals together on one page.
                if (y < 69 + 21 * footer.size()) {
                    stream.close();
                    stream = newPage(document);
                    y = 790;
                }
                y -= 15;
                for (Line line : footer) y = write(stream,line.bold() ? bold : regular,line.size(),y,line.text());
            } finally {
                stream.close();
            }
            document.save(output);
            return output.toByteArray();
        }
    }
    private PDPageContentStream newPage(PDDocument document) throws IOException {
        PDPage page = new PDPage(PDRectangle.A4);
        document.addPage(page);
        return new PDPageContentStream(document,page);
    }
    private float write(PDPageContentStream stream, PDType1Font font, int size, float y, String value)
        throws IOException {
        String safe = value.replaceAll("[^\\x20-\\x7E]", "?");
        if (safe.length() > 95) safe = safe.substring(0,92) + "...";
        stream.beginText();
        stream.setFont(font,size);
        stream.newLineAtOffset(45,y);
        stream.showText(safe);
        stream.endText();
        return y - 21;
    }
}
