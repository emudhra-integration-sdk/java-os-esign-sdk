package com.emudhra.esign.pdf;

import com.emudhra.esign.Enums.ImageType;
import com.emudhra.esign.pdf.model.AppearanceSpec;
import com.emudhra.esign.pdf.model.PageTextMatch;
import com.emudhra.esign.pdf.model.PdfColor;
import com.emudhra.esign.pdf.model.PdfRect;
import com.emudhra.esign.pdf.model.PreSignResult;
import com.emudhra.esign.pdf.model.SignatureFieldSpec;

import org.apache.batik.anim.dom.SAXSVGDocumentFactory;
import org.apache.batik.bridge.BridgeContext;
import org.apache.batik.bridge.DocumentLoader;
import org.apache.batik.bridge.GVTBuilder;
import org.apache.batik.bridge.UserAgentAdapter;
import org.apache.batik.gvt.GraphicsNode;
import org.apache.batik.util.XMLResourceDescriptor;

import com.emudhra.shaded.pdfbox.Loader;
import com.emudhra.shaded.pdfbox.cos.COSArray;
import com.emudhra.shaded.pdfbox.cos.COSBase;
import com.emudhra.shaded.pdfbox.cos.COSDictionary;
import com.emudhra.shaded.pdfbox.cos.COSInteger;
import com.emudhra.shaded.pdfbox.cos.COSName;
import com.emudhra.shaded.pdfbox.pdmodel.PDDocument;
import com.emudhra.shaded.pdfbox.pdmodel.PDPage;
import com.emudhra.shaded.pdfbox.pdmodel.PDResources;
import com.emudhra.shaded.pdfbox.pdmodel.common.PDRectangle;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.digitalsignature.ExternalSigningSupport;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.digitalsignature.visible.PDFTemplateCreator;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.digitalsignature.visible.PDVisibleSigBuilder;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.digitalsignature.visible.PDVisibleSignDesigner;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.form.PDAcroForm;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.form.PDField;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.form.PDSignatureField;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import com.emudhra.shaded.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp;
import com.emudhra.esign.eSign;
import java.util.Date;
import com.emudhra.shaded.pdfbox.pdmodel.PDPageContentStream;
import com.emudhra.shaded.pdfbox.pdmodel.font.PDType1Font;
import com.emudhra.shaded.pdfbox.pdmodel.font.Standard14Fonts;
import com.emudhra.shaded.pdfbox.pdmodel.graphics.image.PDImageXObject;
import com.emudhra.shaded.pdfbox.text.PDFTextStripper;
import com.emudhra.shaded.pdfbox.text.TextPosition;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

/**
 * Single PDFBox-based implementation for all PDF operations in the eSign flow.
 * Stateless and thread-safe (no instance fields).
 */
public final class PdfEngine {

    // -----------------------------------------------------------------------
    // Document utilities
    // -----------------------------------------------------------------------

    private PDDocument loadDoc(byte[] bytes, String password) throws IOException {
        return (password != null && !password.isEmpty())
            ? Loader.loadPDF(bytes, password)
            : Loader.loadPDF(bytes);
    }

    public int getPageCount(byte[] pdfBytes) throws IOException {
        return getPageCount(pdfBytes, null);
    }

    public int getPageCount(byte[] pdfBytes, String password) throws IOException {
        try (PDDocument doc = loadDoc(pdfBytes, password)) {
            return doc.getNumberOfPages();
        }
    }

    public PdfRect getPageSize(byte[] pdfBytes, int page) throws IOException {
        return getPageSize(pdfBytes, page, null);
    }

    public PdfRect getPageSize(byte[] pdfBytes, int page, String password) throws IOException {
        try (PDDocument doc = loadDoc(pdfBytes, password)) {
            PDPage p = doc.getPage(page - 1);
            PDRectangle r = p.getMediaBox();
            return new PdfRect(r.getLowerLeftX(), r.getLowerLeftY(),
                               r.getUpperRightX(), r.getUpperRightY());
        }
    }

    public boolean isValidPdf(byte[] pdfBytes) {
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            return doc.getNumberOfPages() >= 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Repair a rebuilt PDF by doing a load + full save round-trip.
     */
    public byte[] normalizeDocument(byte[] pdfBytes) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            doc.save(baos);
            return baos.toByteArray();
        }
    }

    // -----------------------------------------------------------------------
    // Phase 1: prepareSignature — deferred-signing pattern
    // -----------------------------------------------------------------------

    /**
     * Creates a PDF incremental update with a zeroed /Contents placeholder and
     * returns the bytes to hash plus the position data for later injection.
     * Uses PDFBox's saveIncrementalForExternalSigning — the documented two-phase API.
     */
    public PreSignResult prepareSignature(byte[] pdfBytes,
                                          SignatureFieldSpec spec,
                                          int contentEstimated) throws IOException {
        return prepareSignature(pdfBytes, spec, contentEstimated, null);
    }

    public PreSignResult prepareSignature(byte[] pdfBytes,
                                          SignatureFieldSpec spec,
                                          int contentEstimated,
                                          String password) throws IOException {
        try (PDDocument doc = loadDoc(pdfBytes, password)) {
            // All-or-nothing: validate the full multi-page spec BEFORE any mutation.
            validateMultiPageSpec(spec, doc.getNumberOfPages());
            List<COSDictionary> earlierAnnots = existingAnnotations(doc);

            PDSignature sig = new PDSignature();
            sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            sig.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
            if (spec.metadata.signDate != null) sig.setSignDate(spec.metadata.signDate);
            if (spec.metadata.reason   != null && !spec.metadata.reason.isEmpty())   sig.setReason(spec.metadata.reason);
            if (spec.metadata.location != null && !spec.metadata.location.isEmpty()) sig.setLocation(spec.metadata.location);
            if (spec.metadata.signerName != null && !spec.metadata.signerName.isEmpty()) sig.setName(spec.metadata.signerName);

            SignatureOptions options = new SignatureOptions();
            options.setPreferredSignatureSize(contentEstimated);

            boolean isStandard = spec.appearance == null
                    || spec.appearance.mode == null
                    || spec.appearance.mode == com.emudhra.esign.eSign.AppearanceType.StandardSignature;

            boolean isBackgroundImage = spec.appearance != null
                    && spec.appearance.mode == com.emudhra.esign.eSign.AppearanceType.BackgroundImage;

            boolean isSignatureImage = spec.appearance != null
                    && spec.appearance.mode == com.emudhra.esign.eSign.AppearanceType.SignatureImage;

            boolean isAdvanceSignature = spec.appearance != null
                    && spec.appearance.mode == com.emudhra.esign.eSign.AppearanceType.advanceSignature;

            // These modes bypass the PNG pipeline and build native PDF content streams
            boolean useNativeAppearance = isStandard || isBackgroundImage || isSignatureImage || isAdvanceSignature;

            if (!spec.rects.isEmpty()) {
                // First widget's page; the remaining widgets are attached during de-merge.
                options.setPage(spec.pages.get(0) - 1);
            }

            doc.addSignature(sig, options);

            // coSign=false → certify the document so no further modifications are allowed.
            // coSign=true  → normal incremental signature; additional co-signers can sign later.
            if (!spec.isCoSign) {
                setMDPPermission(doc, sig, 1);
            }

            // One signature field per box, all sharing ONE /V (one digest/PKCS7/ByteRange),
            // then build the active mode's appearance on every box.
            if (!spec.rects.isEmpty()) {
                PDSignatureField field = findSignatureField(doc, sig);
                if (field != null) {
                    List<PDAnnotationWidget> widgets = placeSignatureBoxes(doc, field, spec);
                    PdfRect r0 = spec.rects.get(0);

                    // Build the active mode's shared resource ONCE (decode/rasterize a single time).
                    PDImageXObject sharedImg = null;
                    PDImageXObject sharedAdv = null;
                    PDImageXObject sharedTpl = null;
                    try {
                        if (isBackgroundImage || isSignatureImage) {
                            if (spec.appearance != null && spec.appearance.imageBytes != null
                                    && spec.appearance.imageBytes.length > 0) {
                                sharedImg = PDImageXObject.createFromByteArray(
                                        doc, spec.appearance.imageBytes, "sig");
                            }
                        } else if (isAdvanceSignature) {
                            sharedAdv = buildAdvanceXObjectOnce(doc, spec.appearance, r0);
                        } else if (!useNativeAppearance) {
                            // OneLiner / ColoredGraphic: Java2D raster template, built once.
                            sharedTpl = buildRasterTemplateOnce(doc, spec.appearance, r0);
                        }
                    } catch (Exception e) {
                        // shared-resource build failure is non-fatal; widgets fall back gracefully
                    }

                    for (int i = 0; i < widgets.size(); i++) {
                        PDAnnotationWidget widget = widgets.get(i);
                        PdfRect rect = spec.rects.get(i);
                        // Per-widget appearance failure must not abort the others or the signature.
                        try {
                            if (isStandard) {
                                buildStandardTextAppearance(doc, widget, spec.appearance, rect, spec.border);
                            } else if (isBackgroundImage) {
                                buildNativeImageAppearance(doc, widget, spec.appearance, rect, true, spec.border, sharedImg);
                            } else if (isSignatureImage) {
                                buildNativeImageAppearance(doc, widget, spec.appearance, rect, false, spec.border, sharedImg);
                            } else if (isAdvanceSignature) {
                                buildNativeAdvanceAppearance(doc, widget, spec.appearance, rect, spec.border, sharedAdv);
                            } else {
                                buildNativeRasterAppearance(doc, widget, rect, spec.border, sharedTpl);
                            }
                        } catch (Exception e) {
                            // single-widget appearance failure is non-fatal
                        }
                    }
                }
            }

            keepUnchanged(earlierAnnots);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ExternalSigningSupport externalSigning = doc.saveIncrementalForExternalSigning(baos);

            // Inject zero-filled placeholder so the output PDF is complete and parseable
            externalSigning.setSignature(new byte[contentEstimated]);

            byte[] output = baos.toByteArray();

            // Parse /ByteRange from the saved output
            long[] byteRange = parseByteRange(output);
            if (byteRange == null) {
                throw new IOException("Could not locate /ByteRange in saved PDF");
            }

            // placeholderPosition = start of hex content (byte after '<')
            int placeholderPos = (int) byteRange[1] + 1;

            // Bytes to hash = ranges excluded by ByteRange (everything except /Contents hex)
            byte[] bytesToHash = extractRangeBytes(output, byteRange);

            return new PreSignResult(placeholderPos, output.length, output, bytesToHash, byteRange);
        }
    }

    // -----------------------------------------------------------------------
    // Phase 2: injectSignature — overwrite placeholder in-place
    // -----------------------------------------------------------------------

    public byte[] injectSignature(byte[] pkcs7Bytes, PreSignResult preSign,
                                  int contentEstimated) throws IOException {
        byte[] output = Arrays.copyOf(preSign.preSignedPdfBytes, preSign.outputBufferSize);

        // Hex-encode PKCS7, uppercase, pad to placeholder length with trailing zeros
        long[] br = preSign.byteRange != null ? preSign.byteRange : parseByteRange(output);
        int hexLen = (br != null && br[2] > br[1] + 2) ?
            (int) (br[2] - br[1] - 2) : // exclude '<' and '>'
            contentEstimated * 2;

        StringBuilder hex = new StringBuilder();
        for (byte b : pkcs7Bytes) {
            hex.append(String.format("%02X", b & 0xFF));
        }
        while (hex.length() < hexLen) hex.append('0');

        byte[] hexBytes = hex.toString().getBytes(StandardCharsets.US_ASCII);
        if (hexBytes.length > hexLen) {
            throw new IOException("PKCS7 signature (" + pkcs7Bytes.length +
                " bytes) exceeds reserved placeholder (" + hexLen / 2 + " bytes)");
        }
        System.arraycopy(hexBytes, 0, output, preSign.placeholderPosition, hexBytes.length);
        return output;
    }

    // -----------------------------------------------------------------------
    // Phase 3: post-sign signature details overlay — incremental append
    // -----------------------------------------------------------------------

    /** Builds the overlay lines from the values stored in the signature dictionary. */
    public interface LineBuilder {
        List<String> build(String reason, String location, Date signedOn);
    }

    /** Font / colour / margins / sizing for the overlay text. fontSize 0 = auto-fit, leading 0 = fontSize. */
    public static final class OverlayStyle {
        final String baseFontName;
        final float[] rgb;
        final float marginLeft, marginRight, marginTop, marginBottom, fontSize, leading;
        final eSign.Coordinates position;

        public OverlayStyle(String baseFontName, float[] rgb, float marginLeft, float marginRight,
                            float marginTop, float marginBottom, float fontSize, float leading,
                            eSign.Coordinates position) {
            this.baseFontName = baseFontName;
            this.rgb = rgb;
            this.marginLeft = marginLeft;
            this.marginRight = marginRight;
            this.marginTop = marginTop;
            this.marginBottom = marginBottom;
            this.fontSize = fontSize;
            this.leading = leading;
            this.position = position != null ? position : eSign.Coordinates.TopLeft;
        }
    }

    /**
     * Draws the signer details over every box of the NEWEST signature, as a
     * separate locked, print-only Stamp annotation.
     *
     * <p>The signed field itself is never touched: rewriting a signed widget's
     * /AP is a disallowed change and Acrobat then reports the document as
     * altered. Adding an annotation is a permitted change for an approval
     * signature, so the signature stays valid. Earlier co-signers' boxes are
     * left alone — each belongs to its own signer's certificate.
     */
    public byte[] addSignatureDetailsOverlay(byte[] signedPdf, LineBuilder lineBuilder,
                                             OverlayStyle style) throws IOException {
        return addSignatureDetailsOverlay(signedPdf, lineBuilder, style, null);
    }

    /** As above, for a password-protected PDF (the password it was signed with). */
    public byte[] addSignatureDetailsOverlay(byte[] signedPdf, LineBuilder lineBuilder,
                                             OverlayStyle style, String password) throws IOException {
        try (PDDocument doc = loadDoc(signedPdf, password)) {
            PDAcroForm acroForm = doc.getDocumentCatalog().getAcroForm(null);
            if (acroForm == null) return signedPdf;

            // Newest signature = the one whose /ByteRange ends last (the latest revision).
            List<PDSignatureField> sigFields = new ArrayList<>();
            PDSignature newest = null;
            long newestEnd = -1;
            for (PDField f : acroForm.getFieldTree()) {
                if (!(f instanceof PDSignatureField)) continue;
                PDSignature s = ((PDSignatureField) f).getSignature();
                if (s == null) continue;
                sigFields.add((PDSignatureField) f);
                int[] br = s.getByteRange();
                long end = br != null && br.length == 4 ? (long) br[2] + br[3] : -1;
                if (end > newestEnd) { newestEnd = end; newest = s; }
            }
            if (newest == null) return signedPdf;
            List<COSDictionary> earlierAnnots = existingAnnotations(doc);

            PDType1Font font = new PDType1Font(Standard14Fonts.getMappedFontName(style.baseFontName));
            boolean added = false;

            for (PDSignatureField field : sigFields) {
                PDSignature sig = field.getSignature();
                if (!sig.getCOSObject().equals(newest.getCOSObject())) continue;

                Date signedOn = sig.getSignDate() != null ? sig.getSignDate().getTime() : new Date();
                List<String> lines = lineBuilder.build(sig.getReason(), sig.getLocation(), signedOn);
                if (lines == null || lines.isEmpty()) continue;

                List<PDAnnotationWidget> widgets = field.getWidgets();
                for (int i = 0; i < widgets.size(); i++) {
                    PDAnnotationWidget widget = widgets.get(i);
                    PDRectangle rect = widget.getRectangle();
                    if (rect == null || rect.getWidth() <= 0 || rect.getHeight() <= 0) continue;
                    PDPage page = pageOf(doc, widget);
                    if (page == null) continue;

                    PDAnnotationRubberStamp stamp = new PDAnnotationRubberStamp();
                    stamp.setRectangle(new PDRectangle(rect.getLowerLeftX(), rect.getLowerLeftY(),
                            rect.getWidth(), rect.getHeight()));
                    stamp.setAnnotationName("eSignDetails-" + field.getFullyQualifiedName() + "-" + i);
                    stamp.setContents("Signature details: " + field.getFullyQualifiedName());
                    stamp.setPrinted(true);
                    stamp.setReadOnly(true);
                    stamp.setLocked(true);
                    stamp.setLockedContents(true);
                    stamp.setPage(page);
                    PDAppearanceDictionary apDict = new PDAppearanceDictionary();
                    apDict.setNormalAppearance(buildOverlayStream(doc, font, lines,
                            rect.getWidth(), rect.getHeight(), style));
                    stamp.setAppearance(apDict);

                    List<com.emudhra.shaded.pdfbox.pdmodel.interactive.annotation.PDAnnotation> annots = page.getAnnotations();
                    annots.add(stamp);
                    page.setAnnotations(annots);
                    page.getCOSObject().setNeedToBeUpdated(true);
                    added = true;
                }
            }
            if (!added) return signedPdf;

            keepUnchanged(earlierAnnots);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            doc.saveIncremental(baos);
            return baos.toByteArray();
        }
    }

    /** Annotation dictionaries already on the document's pages (earlier signers' boxes, comments, ...). */
    private static List<COSDictionary> existingAnnotations(PDDocument doc) {
        List<COSDictionary> out = new ArrayList<>();
        for (PDPage p : doc.getPages()) {
            COSArray annots = p.getCOSObject().getCOSArray(COSName.ANNOTS);
            if (annots == null) continue;
            for (int i = 0; i < annots.size(); i++) {
                COSBase b = annots.getObject(i);
                if (b instanceof COSDictionary) out.add((COSDictionary) b);
            }
        }
        return out;
    }

    /**
     * Rebuilding a page's /Annots (addSignature, setAnnotations) flags every annotation in it as
     * updated, so the incremental save would re-write earlier signers' boxes. Acrobat then reports
     * those earlier signatures as "altered or corrupted". This SDK never edits an existing
     * annotation, so clear the flag: the new revision only references them.
     */
    private static void keepUnchanged(List<COSDictionary> earlierAnnots) {
        for (COSDictionary d : earlierAnnots) d.setNeedToBeUpdated(false);
    }

    private static PDPage pageOf(PDDocument doc, PDAnnotationWidget widget) throws IOException {
        if (widget.getPage() != null) return widget.getPage();
        for (PDPage p : doc.getPages()) {
            for (com.emudhra.shaded.pdfbox.pdmodel.interactive.annotation.PDAnnotation a : p.getAnnotations()) {
                if (a.getCOSObject().equals(widget.getCOSObject())) return p;
            }
        }
        return null;
    }

    private PDAppearanceStream buildOverlayStream(PDDocument doc, PDType1Font font, List<String> rawLines,
                                                  float w, float h, OverlayStyle st) throws IOException {
        List<String> lines = new ArrayList<>();
        for (String l : rawLines) lines.add(encodable(font, l));
        float availW = w - st.marginLeft - st.marginRight;
        float availH = h - st.marginTop - st.marginBottom;

        // Height-based maximum, then shrink so the widest line fits.
        float fontSize = availH / lines.size();
        for (String line : lines) {
            float lw = textWidth(font, line, fontSize);
            if (lw > availW && lw > 0) fontSize = Math.min(fontSize, fontSize * availW / lw);
        }
        fontSize = st.fontSize > 0 ? st.fontSize : Math.max(4f, Math.min(fontSize, 10f));
        float leading = st.leading > 0 ? st.leading : fontSize;

        float maxLW = 0f;
        for (String line : lines) maxLW = Math.max(maxLW, textWidth(font, line, fontSize));
        if (maxLW == 0f) maxLW = availW;
        float[] origin = textOrigin(st.position, w, h, st.marginLeft, st.marginRight,
                st.marginTop, st.marginBottom, fontSize, leading, lines.size(), maxLW);

        PDAppearanceStream ap = new PDAppearanceStream(doc);
        ap.setResources(new PDResources());
        ap.setBBox(new PDRectangle(w, h));
        try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
            // Opaque background hides the pre-sign text underneath.
            cs.setNonStrokingColor(1f, 1f, 1f);
            cs.addRect(0, 0, w, h);
            cs.fill();
            cs.setNonStrokingColor(st.rgb[0], st.rgb[1], st.rgb[2]);
            cs.beginText();
            cs.setFont(font, fontSize);
            cs.setLeading(leading);
            cs.newLineAtOffset(origin[0], origin[1]);
            for (String line : lines) {
                cs.showText(line);
                cs.newLine();
            }
            cs.endText();
        }
        return ap;
    }

    // -----------------------------------------------------------------------
    // Text layout helpers (shared by StandardSignature and the overlay)
    // -----------------------------------------------------------------------

    /** Baseline origin {x, y} of the first line for a text block anchored at {@code pos}. */
    private static float[] textOrigin(eSign.Coordinates pos, float w, float regionH,
                                      float ml, float mr, float mt, float mb,
                                      float fontSize, float leading, int n, float maxLineWidth) {
        float y;
        switch (pos != null ? pos : eSign.Coordinates.TopLeft) {
            case BottomLeft: case BottomMiddle: case BottomRight:
                y = mb + (n - 1) * leading;
                break;
            case CenterLeft: case CenterMiddle: case CenterRight:
                y = (regionH + fontSize + (n - 1) * leading) / 2f - fontSize;
                break;
            default:
                y = regionH - mt - fontSize;
        }
        float x;
        switch (pos != null ? pos : eSign.Coordinates.TopLeft) {
            case TopMiddle: case CenterMiddle: case BottomMiddle:
                x = Math.max(ml, (w - maxLineWidth) / 2f);
                break;
            case TopRight: case CenterRight: case BottomRight:
                x = Math.max(ml, w - mr - maxLineWidth);
                break;
            default:
                x = ml;
        }
        return new float[]{x, y};
    }

    private static float textWidth(PDType1Font font, String s, float fontSize) {
        try {
            return font.getStringWidth(s) / 1000f * fontSize;
        } catch (IOException | IllegalArgumentException e) {
            return 0f;
        }
    }

    /** Replaces characters the (WinAnsi) base-14 font cannot encode with '?'. */
    private static String encodable(PDType1Font font, String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            try {
                font.encode(ch);
                sb.append(ch);
            } catch (IOException | IllegalArgumentException e) {
                sb.append('?');
            }
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    /** Word-wraps each line to {@code maxWidth}; words longer than the width are split. */
    private static List<String> wrapLines(PDType1Font font, List<String> lines, float fontSize, float maxWidth) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (textWidth(font, line, fontSize) <= maxWidth) {
                out.add(line);
                continue;
            }
            StringBuilder cur = new StringBuilder();
            for (String word : line.split(" ")) {
                if (word.isEmpty()) continue;
                String candidate = cur.length() == 0 ? word : cur + " " + word;
                if (textWidth(font, candidate, fontSize) <= maxWidth) {
                    cur.setLength(0);
                    cur.append(candidate);
                    continue;
                }
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                while (textWidth(font, word, fontSize) > maxWidth && word.length() > 1) {
                    int cut = word.length() - 1;
                    while (cut > 1 && textWidth(font, word.substring(0, cut), fontSize) > maxWidth) cut--;
                    out.add(word.substring(0, cut));
                    word = word.substring(cut);
                }
                cur.append(word);
            }
            if (cur.length() > 0) out.add(cur.toString());
        }
        return out;
    }

    // -----------------------------------------------------------------------
    // Text extraction
    // -----------------------------------------------------------------------

    public List<PageTextMatch> findText(byte[] pdfBytes, String regexPattern) throws IOException {
        return findText(pdfBytes, regexPattern, null);
    }

    public List<PageTextMatch> findText(byte[] pdfBytes, String regexPattern, String password) throws IOException {
        List<PageTextMatch> results = new ArrayList<>();
        try (PDDocument doc = loadDoc(pdfBytes, password)) {
            int numPages = doc.getNumberOfPages();
            for (int p = 1; p <= numPages; p++) {
                final int pageNum = p;
                List<TextPosition> pagePositions = new ArrayList<>();
                PDFTextStripper stripper = new PDFTextStripper() {
                    @Override
                    protected void writeString(String text, List<TextPosition> textPositions) {
                        pagePositions.addAll(textPositions);
                    }
                };
                stripper.setStartPage(p);
                stripper.setEndPage(p);
                stripper.getText(doc);

                // Build full page text and character position map
                StringBuilder sb = new StringBuilder();
                for (TextPosition tp : pagePositions) sb.append(tp.getUnicode());
                String fullText = sb.toString();

                java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile(regexPattern).matcher(fullText);
                while (m.find()) {
                    int start = m.start();
                    int end   = m.end() - 1;
                    if (start >= pagePositions.size() || end >= pagePositions.size()) continue;
                    TextPosition tpStart = pagePositions.get(start);
                    TextPosition tpEnd   = pagePositions.get(end);
                    // TextPosition Y is measured from the top of the page; signature rectangles
                    // use PDF user space (origin bottom-left), so flip it: y1 = baseline, y2 = top.
                    float pageHeight = tpStart.getPageHeight();
                    float baseline = pageHeight - tpStart.getYDirAdj();
                    float textHeight = Math.max(tpStart.getHeightDir(), tpEnd.getHeightDir());
                    results.add(new PageTextMatch(pageNum,
                            tpStart.getXDirAdj(), baseline,
                            tpEnd.getXDirAdj() + tpEnd.getWidthDirAdj(),
                            baseline + textHeight));
                }
            }
        }
        return results;
    }

    // -----------------------------------------------------------------------
    // Multi-page de-merge: ONE field + N widgets sharing ONE /V
    // -----------------------------------------------------------------------

    /**
     * Validates the entire multi-page spec up-front so prepareSignature is all-or-nothing
     * (no partial mutation of the document on a bad request).
     */
    private void validateMultiPageSpec(SignatureFieldSpec spec, int pageCount) throws IOException {
        if (spec == null || spec.pages == null || spec.rects == null) {
            throw new IOException("Invalid signature spec: spec/pages/rects must not be null");
        }
        if (spec.pages.size() != spec.rects.size()) {
            throw new IOException("Invalid signature spec: pages.size (" + spec.pages.size()
                    + ") != rects.size (" + spec.rects.size() + ")");
        }
        int n = spec.pages.size();
        // No upper cap on page count: the pre-change path signed large 'All' docs successfully
        // (appearance on page 1), and resource-sharing (one shared XObject/SVG/template reused
        // across all widgets) mitigates the memory concern — a large 'All' must produce N
        // widgets, not a hard failure.
        for (int i = 0; i < n; i++) {
            Integer page = spec.pages.get(i);
            if (page == null || page < 1 || page > pageCount) {
                throw new IOException("Signature page out of range: " + page
                        + " (document has " + pageCount + " page(s))");
            }
            PdfRect r = spec.rects.get(i);
            if (r == null || r.getWidth() <= 0 || r.getHeight() <= 0) {
                throw new IOException("Invalid signature rectangle at index " + i + ": " + r);
            }
        }
    }

    /**
     * Locates the PDSignatureField that owns the given PDSignature by COS identity.
     * Mirrors the lookup idiom previously inlined in the appearance helpers.
     */
    private PDSignatureField findSignatureField(PDDocument doc, PDSignature sig) throws IOException {
        PDAcroForm acroForm = doc.getDocumentCatalog().getAcroForm(null);
        if (acroForm == null) return null;
        for (PDField field : acroForm.getFields()) {
            if (!(field instanceof PDSignatureField)) continue;
            PDSignatureField sf = (PDSignatureField) field;
            PDSignature sfSig = sf.getSignature();
            if (sfSig != null && sfSig.getCOSObject().equals(sig.getCOSObject())) {
                return sf;
            }
        }
        return null;
    }

    /**
     * Places one signature on N boxes as N merged field+widget dictionaries — one terminal
     * signature field per box — that all reference the SAME /V (one digest/PKCS7/ByteRange).
     * Box 0 is the field addSignature created; boxes 1..n-1 are new fields named
     * "&lt;name&gt;_2", "&lt;name&gt;_3", ... added to /Fields and to their page's /Annots.
     * Not one field with N /Kids widgets: Acrobat reports earlier signers of such fields as
     * "altered or corrupted" once a later signer signs.
     */
    private List<PDAnnotationWidget> placeSignatureBoxes(PDDocument doc, PDSignatureField field,
            SignatureFieldSpec spec) throws IOException {
        COSDictionary fd = field.getCOSObject();
        COSBase sigValue = fd.getDictionaryObject(COSName.V);
        String name = field.getPartialName();
        COSArray fields = doc.getDocumentCatalog().getAcroForm(null).getCOSObject().getCOSArray(COSName.FIELDS);

        List<PDAnnotationWidget> out = new ArrayList<>();
        for (int i = 0; i < spec.pages.size(); i++) {
            COSDictionary box;
            if (i == 0) {
                box = fd; // already in /Fields and on its page (addSignature)
            } else {
                box = new COSDictionary();
                box.setItem(COSName.FT, COSName.SIG);
                box.setString(COSName.T, name + "_" + (i + 1));
                box.setItem(COSName.V, sigValue);
                box.setItem(COSName.TYPE, COSName.ANNOT);
                box.setItem(COSName.SUBTYPE, COSName.WIDGET);
                box.setInt(COSName.F, 132); // Print + Locked, as addSignature sets on box 0
                fields.add(box);
            }
            PDAnnotationWidget w = new PDAnnotationWidget(box);
            PdfRect r = spec.rects.get(i);
            w.setRectangle(new PDRectangle(r.llx, r.lly, r.getWidth(), r.getHeight()));
            PDPage page = doc.getPage(spec.pages.get(i) - 1);
            box.setItem(COSName.P, page.getCOSObject());
            attachWidgetToPage(doc, page, w, null);
            out.add(w);
        }
        fields.setNeedToBeUpdated(true);
        return out;
    }

    /**
     * Adds a widget to a page's /Annots (keeping /Annots a DIRECT object), optionally first
     * removing a prior reference (the merged field dict) by COS identity. Marks both the page
     * and the widget for incremental update.
     */
    private void attachWidgetToPage(PDDocument doc, PDPage page, PDAnnotationWidget widget,
            COSDictionary removeRef) throws IOException {
        List<PDAnnotation> annots = page.getAnnotations();
        if (removeRef != null) {
            annots.removeIf(a -> a.getCOSObject() == removeRef);
        }
        boolean present = false;
        for (PDAnnotation a : annots) {
            if (a.getCOSObject() == widget.getCOSObject()) { present = true; break; }
        }
        if (!present) annots.add(widget);
        page.setAnnotations(annots);
        page.getCOSObject().setNeedToBeUpdated(true);
        widget.getCOSObject().setNeedToBeUpdated(true);
    }

    /**
     * Builds the advanceSignature background image XObject ONCE (SVG rasterised at 2× or raster
     * decoded directly), so all N widgets share a single decode. Returns null if no image.
     */
    private PDImageXObject buildAdvanceXObjectOnce(PDDocument doc, AppearanceSpec ap, PdfRect r0)
            throws IOException {
        if (ap == null) return null;
        boolean hasSvg = ap.advanceImageType == ImageType.SVG
                && ap.advanceSvgBytes != null && ap.advanceSvgBytes.length > 0;
        boolean hasImage = ap.imageBytes != null && ap.imageBytes.length > 0;
        if (hasSvg) {
            byte[] png = rasterizeSvgToPng(ap.advanceSvgBytes,
                    (int) (r0.getWidth() * 2), (int) (r0.getHeight() * 2));
            return png != null ? PDImageXObject.createFromByteArray(doc, png, "svg") : null;
        } else if (hasImage) {
            return PDImageXObject.createFromByteArray(doc, ap.imageBytes, "adv");
        }
        return null;
    }

    /**
     * Renders the OneLiner/ColoredGraphic Java2D appearance ONCE to a PNG-backed XObject that
     * every widget reuses (drawn scaled into each widget's BBox). Non-fatal: returns null on failure.
     */
    private PDImageXObject buildRasterTemplateOnce(PDDocument doc, AppearanceSpec ap, PdfRect r0) {
        try {
            int w = Math.max(10, (int) r0.getWidth());
            int h = Math.max(10, (int) r0.getHeight());
            BufferedImage img = renderAppearance(ap, w, h);
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write(img, "PNG", png);
            return PDImageXObject.createFromByteArray(doc, png.toByteArray(), "tpl");
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Per-widget appearance for the raster (OneLiner/ColoredGraphic) modes: white base, the
     * shared template image scaled into the widget BBox, then the optional border.
     */
    private void buildNativeRasterAppearance(PDDocument doc, PDAnnotationWidget widget,
            PdfRect rect, com.emudhra.esign.pdf.model.BorderSpec border,
            PDImageXObject tpl) throws IOException {
        float w = rect.getWidth();
        float h = rect.getHeight();
        widget.setRectangle(new PDRectangle(rect.llx, rect.lly, w, h));

        PDAppearanceStream apStream = new PDAppearanceStream(doc);
        apStream.setResources(new com.emudhra.shaded.pdfbox.pdmodel.PDResources());
        apStream.setBBox(new PDRectangle(w, h));

        try (PDPageContentStream cs = new PDPageContentStream(doc, apStream)) {
            cs.setNonStrokingColor(1f, 1f, 1f);
            cs.addRect(0, 0, w, h);
            cs.fill();
            if (tpl != null) {
                cs.drawImage(tpl, 0, 0, w, h);
            }
            drawBorder(cs, w, h, border);
        }

        PDAppearanceDictionary apDict = new PDAppearanceDictionary();
        apDict.getCOSObject().setDirect(true);
        apDict.setNormalAppearance(apStream);
        widget.setAppearance(apDict);
        widget.getCOSObject().setNeedToBeUpdated(true);
    }

    // -----------------------------------------------------------------------
    // StandardSignature: direct vector text appearance on the widget
    // -----------------------------------------------------------------------

    /**
     * After addSignature creates the invisible widget, this method:
     *  1. Patches the widget rect to the desired visible position
     *  2. Builds a PDAppearanceStream with real PDF text operators (no PNG/rasterization)
     *  3. Sets it as the widget's /AP /N stream
     */
    private void buildStandardTextAppearance(PDDocument doc, PDAnnotationWidget widget,
            AppearanceSpec ap, PdfRect desiredRect,
            com.emudhra.esign.pdf.model.BorderSpec border) throws IOException {
        float w = desiredRect.getWidth();
        float h = desiredRect.getHeight();

        // Restore the real rect (prepareNonVisibleSignature set it to [0 0 0 0])
        widget.setRectangle(new PDRectangle(desiredRect.llx, desiredRect.lly, w, h));

        // --- Prepare text lines ---
        String text = (ap != null && ap.layer2Text != null && !ap.layer2Text.trim().isEmpty())
                ? ap.layer2Text : "Digitally Signed.";
        PDType1Font font = new PDType1Font(Standard14Fonts.getMappedFontName(ap != null ? ap.baseFont : "Helvetica"));
        List<String> rawLines = new ArrayList<>();
        for (String l : text.split("\n")) if (!l.trim().isEmpty()) rawLines.add(encodable(font, l.trim()));

        float margin  = 3f;
        float availH  = h - 2 * margin;
        float availW  = w - 2 * margin;

        // Start from the configured/default size; wrap long lines, then shrink until all fit
        float fontSize = (ap != null && ap.fontSize > 0) ? (float) ap.fontSize : 9f;
        float leading  = fontSize * 1.5f;
        List<String> lines = wrapLines(font, rawLines, fontSize, availW);
        while (lines.size() * leading > availH && fontSize > 4.5f) {
            fontSize -= 0.5f;
            leading   = fontSize * 1.5f;
            lines = wrapLines(font, rawLines, fontSize, availW);
        }
        float maxLW = 0f;
        for (String l : lines) maxLW = Math.max(maxLW, textWidth(font, l, fontSize));
        float[] origin = textOrigin(ap != null ? ap.textPosition : null, w, h,
                margin, margin, margin, margin, fontSize, leading, lines.size(), maxLW);
        // showAadhaarOnSignature: the post-sign overlay carries the text; keep this box blank.
        boolean drawText = ap == null || !ap.blankText;

        // --- Build the /AP /N appearance stream ---
        PDAppearanceStream apStream = new PDAppearanceStream(doc);
        apStream.setResources(new com.emudhra.shaded.pdfbox.pdmodel.PDResources());
        apStream.setBBox(new PDRectangle(w, h));

        try (PDPageContentStream cs = new PDPageContentStream(doc, apStream)) {
            // White background — only when this box carries the text. A blank box
            // (showAadhaarOnSignature) must stay transparent: Acrobat, PDFium and pdf.js
            // draw form-field widgets above markup annotations, so an opaque widget hides
            // the post-sign signer-details Stamp until the user selects it.
            if (drawText) {
                cs.setNonStrokingColor(1f, 1f, 1f);
                cs.addRect(0, 0, w, h);
                cs.fill();
            }

            // Text colour
            if (ap != null && ap.fontColor != null) {
                cs.setNonStrokingColor(
                    ap.fontColor.r / 255f,
                    ap.fontColor.g / 255f,
                    ap.fontColor.b / 255f);
            } else {
                cs.setNonStrokingColor(0f, 0f, 0f);
            }

            if (drawText) {
                cs.beginText();
                cs.setFont(font, fontSize);
                cs.setLeading(leading);
                cs.newLineAtOffset(origin[0], origin[1]);
                for (String line : lines) {
                    cs.showText(line);
                    cs.newLine();
                }
                cs.endText();
            }
            drawBorder(cs, w, h, border);
        }

        PDAppearanceDictionary apDict = new PDAppearanceDictionary();
        apDict.getCOSObject().setDirect(true);
        apDict.setNormalAppearance(apStream);
        widget.setAppearance(apDict);
        widget.getCOSObject().setNeedToBeUpdated(true);
    }

    // -----------------------------------------------------------------------
    // BackgroundImage / SignatureImage: native PDImageXObject + vector text
    // -----------------------------------------------------------------------

    /**
     * Builds a native PDF appearance stream using PDImageXObject (no Java2D re-encoding).
     * fullBackground=true  → image covers the full box width; text is overlaid on the right half.
     * fullBackground=false → image on the left 45%, text on the right 55% (split layout).
     */
    private void buildNativeImageAppearance(PDDocument doc, PDAnnotationWidget widget,
            AppearanceSpec ap, PdfRect desiredRect, boolean fullBackground,
            com.emudhra.esign.pdf.model.BorderSpec border, PDImageXObject sharedImg) throws IOException {
        float w = desiredRect.getWidth();
        float h = desiredRect.getHeight();
        widget.setRectangle(new PDRectangle(desiredRect.llx, desiredRect.lly, w, h));

        boolean hasImage = sharedImg != null;
        boolean hasText  = ap != null && ap.layer2Text != null && !ap.layer2Text.trim().isEmpty();

        // Image draw width and text start X depend on layout mode
        float imgDrawW  = fullBackground ? w : (hasImage && hasText ? w * 0.45f : (hasImage ? w : 0f));
        float textX     = fullBackground ? 3f : (hasImage ? imgDrawW + 4f : 3f);
        float textAreaW = fullBackground ? (w - 6f) : (w - textX - 3f);

        String[] lines = hasText ? ap.layer2Text.split("\n") : new String[0];
        int lineCount = 0;
        for (String l : lines) if (!l.trim().isEmpty()) lineCount++;
        lineCount = Math.max(1, lineCount);

        float margin   = 3f;
        float availH   = h - 2 * margin;
        float fontSize = (ap != null && ap.fontSize > 0) ? (float) ap.fontSize : 8f;
        float leading  = fontSize * 1.5f;

        PDType1Font font = new PDType1Font(Standard14Fonts.getMappedFontName(ap != null ? ap.baseFont : "Helvetica"));

        // Shrink until all lines fit vertically
        while (lineCount * leading > availH && fontSize > 4f) {
            fontSize -= 0.5f;
            leading   = fontSize * 1.5f;
        }

        // Shrink until the widest line fits horizontally in the text area
        if (hasText && textAreaW > 10) {
            for (String line : lines) {
                if (line.trim().isEmpty()) continue;
                try {
                    float lineW = font.getStringWidth(line.trim()) / 1000f * fontSize;
                    while (lineW > textAreaW && fontSize > 4f) {
                        fontSize -= 0.5f;
                        leading   = fontSize * 1.5f;
                        lineW     = font.getStringWidth(line.trim()) / 1000f * fontSize;
                    }
                } catch (IOException ignored) {}
            }
            // Re-check height after width-driven shrink
            while (lineCount * leading > availH && fontSize > 4f) {
                fontSize -= 0.5f;
                leading   = fontSize * 1.5f;
            }
        }

        PDAppearanceStream apStream = new PDAppearanceStream(doc);
        apStream.setResources(new com.emudhra.shaded.pdfbox.pdmodel.PDResources());
        apStream.setBBox(new PDRectangle(w, h));

        final float fs = fontSize;
        final float ld = leading;

        try (PDPageContentStream cs = new PDPageContentStream(doc, apStream)) {
            // White base
            cs.setNonStrokingColor(1f, 1f, 1f);
            cs.addRect(0, 0, w, h);
            cs.fill();

            // Embed the shared image XObject (decoded once for all widgets)
            if (hasImage) {
                try {
                    cs.drawImage(sharedImg, 0, 0, imgDrawW, h);
                } catch (Exception ignored) {}
            }

            // Thin separator line for split layout
            if (!fullBackground && hasImage && hasText) {
                cs.setStrokingColor(0.75f, 0.75f, 0.75f);
                cs.moveTo(imgDrawW + 2, margin);
                cs.lineTo(imgDrawW + 2, h - margin);
                cs.stroke();
            }

            // Vector text
            if (hasText) {
                if (ap.fontColor != null) {
                    cs.setNonStrokingColor(
                        ap.fontColor.r / 255f, ap.fontColor.g / 255f, ap.fontColor.b / 255f);
                } else {
                    cs.setNonStrokingColor(0f, 0f, 0f);
                }
                cs.beginText();
                cs.setFont(font, fs);
                cs.setLeading(ld);
                cs.newLineAtOffset(textX, h - margin - fs);
                for (String line : lines) {
                    String l = line.trim();
                    cs.showText(l.isEmpty() ? " " : l);
                    cs.newLine();
                }
                cs.endText();
            }
            drawBorder(cs, w, h, border);
        }

        PDAppearanceDictionary apDict = new PDAppearanceDictionary();
        apDict.getCOSObject().setDirect(true);
        apDict.setNormalAppearance(apStream);
        widget.setAppearance(apDict);
        widget.getCOSObject().setNeedToBeUpdated(true);
    }

    // -----------------------------------------------------------------------
    // advanceSignature: full-background image + left/right vector text
    // -----------------------------------------------------------------------

    /**
     * Image (SVG or raster) fills the entire box; leftSideText on the left half,
     * rightSideText on the right half — all drawn as native PDF operators on top.
     */
    private void buildNativeAdvanceAppearance(PDDocument doc, PDAnnotationWidget widget,
            AppearanceSpec ap, PdfRect desiredRect,
            com.emudhra.esign.pdf.model.BorderSpec border, PDImageXObject sharedAdv) throws IOException {
        float w = desiredRect.getWidth();
        float h = desiredRect.getHeight();
        widget.setRectangle(new PDRectangle(desiredRect.llx, desiredRect.lly, w, h));

        boolean hasLeft  = ap != null && ap.leftSideText  != null && !ap.leftSideText.trim().isEmpty();
        boolean hasRight = ap != null && ap.rightSideText != null && !ap.rightSideText.trim().isEmpty();

        String[] leftLines  = hasLeft  ? ap.leftSideText.split("\n")  : new String[0];
        String[] rightLines = hasRight ? ap.rightSideText.split("\n") : new String[0];

        int leftCount  = 0; for (String l : leftLines)  if (!l.trim().isEmpty()) leftCount++;
        int rightCount = 0; for (String l : rightLines) if (!l.trim().isEmpty()) rightCount++;
        int lineCount  = Math.max(Math.max(leftCount, rightCount), 1);

        float margin    = 3f;
        float halfW     = w / 2f;
        float availH    = h - 2 * margin;
        float colW      = halfW - 2 * margin;   // max width per text column

        float fontSize = (ap != null && ap.fontSize > 0) ? (float) ap.fontSize : 8f;
        float leading  = fontSize * 1.5f;

        PDType1Font font = new PDType1Font(Standard14Fonts.getMappedFontName(ap != null ? ap.baseFont : "Helvetica"));

        // Shrink for height
        while (lineCount * leading > availH && fontSize > 4f) {
            fontSize -= 0.5f;
            leading   = fontSize * 1.5f;
        }

        // Shrink for width — check every line in both columns
        List<String> allLines = new ArrayList<>();
        for (String l : leftLines)  if (!l.trim().isEmpty()) allLines.add(l.trim());
        for (String l : rightLines) if (!l.trim().isEmpty()) allLines.add(l.trim());
        for (String line : allLines) {
            try {
                float lw = font.getStringWidth(line) / 1000f * fontSize;
                while (lw > colW && fontSize > 4f) {
                    fontSize -= 0.5f;
                    leading   = fontSize * 1.5f;
                    lw        = font.getStringWidth(line) / 1000f * fontSize;
                }
            } catch (IOException ignored) {}
        }
        // Re-check height after width-driven shrink
        while (lineCount * leading > availH && fontSize > 4f) {
            fontSize -= 0.5f;
            leading   = fontSize * 1.5f;
        }

        final float fs = fontSize;
        final float ld = leading;

        PDAppearanceStream apStream = new PDAppearanceStream(doc);
        apStream.setResources(new com.emudhra.shaded.pdfbox.pdmodel.PDResources());
        apStream.setBBox(new PDRectangle(w, h));

        try (PDPageContentStream cs = new PDPageContentStream(doc, apStream)) {
            // White base
            cs.setNonStrokingColor(1f, 1f, 1f);
            cs.addRect(0, 0, w, h);
            cs.fill();

            // Draw the shared background image XObject (SVG rasterised / raster decoded once)
            if (sharedAdv != null) {
                try {
                    cs.drawImage(sharedAdv, 0, 0, w, h);
                } catch (Exception ignored) {}
            }

            // Left-side text (left half, left-aligned)
            if (hasLeft) {
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.beginText();
                cs.setFont(font, fs);
                cs.setLeading(ld);
                cs.newLineAtOffset(margin, h - margin - fs);
                for (String line : leftLines) {
                    String l = line.trim();
                    cs.showText(l.isEmpty() ? " " : l);
                    cs.newLine();
                }
                cs.endText();
            }

            // Right-side text (right half, left-aligned within that half)
            if (hasRight) {
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.beginText();
                cs.setFont(font, fs);
                cs.setLeading(ld);
                cs.newLineAtOffset(halfW + margin, h - margin - fs);
                for (String line : rightLines) {
                    String l = line.trim();
                    cs.showText(l.isEmpty() ? " " : l);
                    cs.newLine();
                }
                cs.endText();
            }
            drawBorder(cs, w, h, border);
        }

        PDAppearanceDictionary apDict = new PDAppearanceDictionary();
        apDict.getCOSObject().setDirect(true);
        apDict.setNormalAppearance(apStream);
        widget.setAppearance(apDict);
        widget.getCOSObject().setNeedToBeUpdated(true);
    }

    /**
     * Rasterises an SVG byte array to PNG at the given pixel dimensions using Batik.
     * Rendered at the requested size for crisp appearance in the PDF.
     */
    private byte[] rasterizeSvgToPng(byte[] svgBytes, int w, int h) {
        try {
            String parser = XMLResourceDescriptor.getXMLParserClassName();
            SAXSVGDocumentFactory factory = new SAXSVGDocumentFactory(parser);
            org.w3c.dom.svg.SVGDocument svgDoc = (org.w3c.dom.svg.SVGDocument)
                    factory.createDocument(null, new ByteArrayInputStream(svgBytes));
            org.apache.batik.bridge.UserAgent ua = new UserAgentAdapter();
            DocumentLoader loader = new DocumentLoader(ua);
            BridgeContext ctx = new BridgeContext(ua, loader);
            ctx.setDynamicState(BridgeContext.STATIC);
            GraphicsNode gvtRoot = new GVTBuilder().build(ctx, svgDoc);

            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING,    RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);

            double scaleX = w / gvtRoot.getBounds().getWidth();
            double scaleY = h / gvtRoot.getBounds().getHeight();
            double scale  = Math.min(scaleX, scaleY);
            g.scale(scale, scale);
            gvtRoot.paint(g);
            g.dispose();

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(img, "PNG", baos);
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    // -----------------------------------------------------------------------
    // Appearance template creation (Java2D → PNG → PDVisibleSignDesigner)
    // -----------------------------------------------------------------------

    private InputStream buildAppearanceTemplate(PDDocument doc, SignatureFieldSpec spec,
                                                 byte[] pdfBytes) throws Exception {
        if (spec.rects.isEmpty()) return null;
        PdfRect rect = spec.rects.get(0);
        int w = Math.max(10, (int) rect.getWidth());
        int h = Math.max(10, (int) rect.getHeight());
        int pageNum = spec.pages.get(0); // 1-based

        BufferedImage img = renderAppearance(spec.appearance, w, h);

        // Convert to PNG
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", pngOut);
        byte[] pngBytes = pngOut.toByteArray();

        // Page height needed to flip Y axis
        PDPage page = doc.getPage(pageNum - 1);
        PDRectangle pageBox = page.getMediaBox();
        float pageH = pageBox.getHeight();

        PDVisibleSignDesigner designer = new PDVisibleSignDesigner(doc,
                new ByteArrayInputStream(pngBytes), pageNum);
        designer.xAxis(rect.llx)
                .yAxis(pageH - rect.ury)   // PDF Y=0 is bottom; flip
                .width(w)
                .height(h)
                .signatureFieldName("sig");

        return new PDFTemplateCreator(new PDVisibleSigBuilder()).buildPDF(designer);
    }

    /**
     * Renders the signature appearance to a BufferedImage using Java2D.
     * All 6 modes are handled here.
     */
    private BufferedImage renderAppearance(AppearanceSpec ap, int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        try {
            switch (ap.mode) {
                case StandardSignature:  renderStandard(g, ap, w, h);     break;
                case OneLiner:           renderOneLiner(g, ap, w, h);     break;
                case SignatureImage:     renderSigImage(g, ap, w, h);     break;
                case advanceSignature:   renderAdvance(g, ap, w, h);      break;
                case ColoredGraphic:     renderColoredGraphic(g, ap, w, h); break;
                case BackgroundImage:    renderBackground(g, ap, w, h);   break;
                default:                 renderStandard(g, ap, w, h);     break;
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    private void renderStandard(Graphics2D g, AppearanceSpec ap, int w, int h) {
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);

        Color textColor = ap.fontColor != null
            ? new Color(ap.fontColor.r, ap.fontColor.g, ap.fontColor.b) : Color.BLACK;

        // Dynamic font size scaled to box height
        int fontSize = ap.fontSize > 0 ? ap.fontSize : Math.max(6, Math.min(11, h / 4));
        g.setFont(new Font("Times New Roman", Font.ITALIC, fontSize));
        FontMetrics fm = g.getFontMetrics();
        int lineH = fm.getHeight();
        int margin = Math.max(2, (int)(h * 0.06f));

        if (ap.layer2Text != null && !ap.layer2Text.isEmpty()) {
            g.setColor(textColor);
            int y = margin + fm.getAscent();
            for (String raw : ap.layer2Text.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (y + fm.getDescent() > h) break;
                g.drawString(line, margin, y);
                y += lineH;
            }
        }
    }

    private void renderOneLiner(Graphics2D g, AppearanceSpec ap, int w, int h) {
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(Color.BLACK);
        int fontSize = ap.fontSize > 0 ? ap.fontSize : 10;
        g.setFont(new Font("Times New Roman", Font.ITALIC, fontSize));
        FontMetrics fm = g.getFontMetrics();
        String text = ap.oneLinerText != null ? ap.oneLinerText : "";
        g.drawString(text, 3, (h + fm.getAscent() - fm.getDescent()) / 2);
    }

    private void renderSigImage(Graphics2D g, AppearanceSpec ap, int w, int h) throws IOException {
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        if (ap.imageBytes != null && ap.imageBytes.length > 0) {
            BufferedImage sigImg = ImageIO.read(new ByteArrayInputStream(ap.imageBytes));
            if (sigImg != null) {
                // Image on left half, text on right half
                int imgW = w / 2;
                g.drawImage(sigImg, 0, 0, imgW, h, null);
            }
        }
        // Text on right half
        g.setColor(Color.BLACK);
        g.setFont(new Font("Times New Roman", Font.ITALIC, 7));
        FontMetrics fm = g.getFontMetrics();
        int x = w / 2 + 2;
        int y = fm.getHeight();
        if (ap.layer2Text != null) {
            for (String line : ap.layer2Text.split("\n")) {
                if (y > h) break;
                g.drawString(line, x, y);
                y += fm.getHeight();
            }
        }
    }

    private void renderAdvance(Graphics2D g, AppearanceSpec ap, int w, int h) throws Exception {
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);

        if (ap.advanceImageType == ImageType.SVG && ap.advanceSvgBytes != null) {
            // Render SVG via Batik
            String parser = XMLResourceDescriptor.getXMLParserClassName();
            SAXSVGDocumentFactory factory = new SAXSVGDocumentFactory(parser);
            org.w3c.dom.svg.SVGDocument svgDoc = (org.w3c.dom.svg.SVGDocument)
                    factory.createDocument(null, new ByteArrayInputStream(ap.advanceSvgBytes));
            org.apache.batik.bridge.UserAgent ua = new UserAgentAdapter();
            DocumentLoader loader = new DocumentLoader(ua);
            BridgeContext ctx = new BridgeContext(ua, loader);
            ctx.setDynamicState(BridgeContext.STATIC);
            GraphicsNode gvtRoot = new GVTBuilder().build(ctx, svgDoc);
            // Scale to fit left half
            int imgW = w / 2;
            double scaleX = imgW / gvtRoot.getBounds().getWidth();
            double scaleY = h / gvtRoot.getBounds().getHeight();
            double scale = Math.min(scaleX, scaleY);
            g.scale(scale, scale);
            gvtRoot.paint(g);
            g.scale(1.0 / scale, 1.0 / scale);
        } else if (ap.imageBytes != null && ap.imageBytes.length > 0) {
            BufferedImage sigImg = ImageIO.read(new ByteArrayInputStream(ap.imageBytes));
            if (sigImg != null) {
                g.drawImage(sigImg, 0, 0, w / 2, h, null);
            }
        }

        // Right side text
        g.setColor(Color.BLACK);
        g.setFont(new Font("Times New Roman", Font.ITALIC, 7));
        FontMetrics fm = g.getFontMetrics();
        int x = w / 2 + 2;
        int y = fm.getHeight();
        if (ap.leftSideText != null) {
            for (String line : ap.leftSideText.split("\n")) {
                if (y > h) break;
                g.drawString(line, x, y);
                y += fm.getHeight();
            }
        }
        if (ap.rightSideText != null) {
            y = fm.getHeight();
            int rx = w - 2;
            for (String line : ap.rightSideText.split("\n")) {
                if (y > h) break;
                int tw = fm.stringWidth(line);
                g.drawString(line, rx - tw, y);
                y += fm.getHeight();
            }
        }
    }

    private void renderColoredGraphic(Graphics2D g, AppearanceSpec ap, int w, int h) {
        // White background
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);

        // Left colored bar
        int barW = Math.max(4, w / 12);
        int[] lb = ap.leftBorderRgb != null ? ap.leftBorderRgb : new int[]{222, 35, 2};
        g.setColor(new Color(lb[0], lb[1], lb[2]));
        g.fillRect(0, 0, barW, h);

        // Right colored bar
        int[] rb = ap.rightBorderRgb != null ? ap.rightBorderRgb : new int[]{148, 0, 211};
        g.setColor(new Color(rb[0], rb[1], rb[2]));
        g.fillRect(w - barW, 0, barW, h);

        // Text in center
        g.setColor(Color.BLACK);
        g.setFont(new Font("Times New Roman", Font.ITALIC, 8));
        FontMetrics fm = g.getFontMetrics();
        int lineH = fm.getHeight();
        int y = lineH;
        int cx = barW + 2;
        if (ap.layer2Text != null) {
            for (String line : ap.layer2Text.split("\n")) {
                if (y > h) break;
                g.drawString(line, cx, y);
                y += lineH;
            }
        }
    }

    private void renderBackground(Graphics2D g, AppearanceSpec ap, int w, int h) throws IOException {
        if (ap.imageBytes != null && ap.imageBytes.length > 0) {
            BufferedImage bg = ImageIO.read(new ByteArrayInputStream(ap.imageBytes));
            if (bg != null) {
                g.drawImage(bg, 0, 0, w, h, null);
            } else {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, w, h);
            }
        } else {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
        }
        // Overlay text
        g.setColor(Color.BLACK);
        int fontSize = ap.fontSize > 0 ? ap.fontSize : 8;
        g.setFont(new Font("Times New Roman", Font.ITALIC, fontSize));
        FontMetrics fm = g.getFontMetrics();
        int y = fm.getHeight();
        if (ap.layer2Text != null) {
            for (String line : ap.layer2Text.split("\n")) {
                if (y > h) break;
                g.drawString(line, 3, y);
                y += fm.getHeight();
            }
        }
    }

    // -----------------------------------------------------------------------
    // MDP (certification) helper
    // -----------------------------------------------------------------------

    /**
     * Applies DocMDP (certification) to the document.
     * accessPermissions: 1 = no changes, 2 = form fill, 3 = annotations + form fill.
     * Must be called after addSignature() and before saveIncrementalForExternalSigning().
     */
    private void setMDPPermission(PDDocument doc, PDSignature sig, int accessPermissions) {
        try {
            com.emudhra.shaded.pdfbox.cos.COSDictionary transformParameters =
                    new com.emudhra.shaded.pdfbox.cos.COSDictionary();
            transformParameters.setItem(com.emudhra.shaded.pdfbox.cos.COSName.TYPE,
                    com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("TransformParams"));
            transformParameters.setInt(com.emudhra.shaded.pdfbox.cos.COSName.P, accessPermissions);
            transformParameters.setName(com.emudhra.shaded.pdfbox.cos.COSName.V, "1.2");
            transformParameters.setBoolean(
                    com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("Document"), true);

            com.emudhra.shaded.pdfbox.cos.COSDictionary referenceDict =
                    new com.emudhra.shaded.pdfbox.cos.COSDictionary();
            referenceDict.setItem(com.emudhra.shaded.pdfbox.cos.COSName.TYPE,
                    com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("SigRef"));
            referenceDict.setItem(com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("TransformMethod"),
                    com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("DocMDP"));
            referenceDict.setItem(com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("TransformParams"),
                    transformParameters);

            com.emudhra.shaded.pdfbox.cos.COSArray referenceArray =
                    new com.emudhra.shaded.pdfbox.cos.COSArray();
            referenceArray.add(referenceDict);
            sig.getCOSObject().setItem(
                    com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("Reference"), referenceArray);

            com.emudhra.shaded.pdfbox.cos.COSDictionary permsDict =
                    new com.emudhra.shaded.pdfbox.cos.COSDictionary();
            permsDict.setItem(com.emudhra.shaded.pdfbox.cos.COSName.getPDFName("DocMDP"), sig);
            doc.getDocumentCatalog().getCOSObject().setItem(
                    com.emudhra.shaded.pdfbox.cos.COSName.PERMS, permsDict);
        } catch (Exception ignored) {}
    }

    // -----------------------------------------------------------------------
    // Border helper
    // -----------------------------------------------------------------------

    private void drawBorder(PDPageContentStream cs, float w, float h,
            com.emudhra.esign.pdf.model.BorderSpec border) throws IOException {
        if (border == null || border.colored) return;
        float bw = Math.max(border.lineWidth, 0.25f);
        com.emudhra.esign.pdf.model.PdfColor bc = border.color != null
            ? border.color : new com.emudhra.esign.pdf.model.PdfColor(255, 0, 0);
        cs.setStrokingColor(bc.r / 255f, bc.g / 255f, bc.b / 255f);
        cs.setLineWidth(bw);
        cs.addRect(bw / 2f, bw / 2f, w - bw, h - bw);
        cs.stroke();
    }

    // -----------------------------------------------------------------------
    // ByteRange parsing helpers
    // -----------------------------------------------------------------------

    /**
     * Scans the PDF bytes (as ASCII text) for "/ByteRange [a b c d ]" and returns
     * the four long values, or null if not found.
     */
    private long[] parseByteRange(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int idx = text.lastIndexOf("/ByteRange");
        if (idx < 0) return null;
        int bracketOpen = text.indexOf('[', idx);
        if (bracketOpen < 0) return null;
        int bracketClose = text.indexOf(']', bracketOpen);
        if (bracketClose < 0) return null;
        String[] parts = text.substring(bracketOpen + 1, bracketClose).trim().split("\\s+");
        if (parts.length < 4) return null;
        try {
            return new long[]{
                Long.parseLong(parts[0].trim()),
                Long.parseLong(parts[1].trim()),
                Long.parseLong(parts[2].trim()),
                Long.parseLong(parts[3].trim())
            };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Extracts the bytes covered by /ByteRange into a single concatenated array.
     */
    private byte[] extractRangeBytes(byte[] pdf, long[] byteRange) {
        int offset0 = (int) byteRange[0];
        int len0    = (int) byteRange[1];
        int offset1 = (int) byteRange[2];
        int len1    = (int) byteRange[3];

        byte[] result = new byte[len0 + len1];
        System.arraycopy(pdf, offset0, result, 0,    len0);
        System.arraycopy(pdf, offset1, result, len0, len1);
        return result;
    }

    private static String nvl(String s) {
        return s != null ? s : "";
    }
}
