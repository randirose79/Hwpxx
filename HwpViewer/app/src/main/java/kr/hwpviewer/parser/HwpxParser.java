package kr.hwpviewer.parser;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.Writer;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/** HWPX(OWPML, zip+XML) 문서 → HTML */
final class HwpxParser {
    private final ZipFile zip;
    private final Set<String> files = new HashSet<>();
    private final DocConverter.ImageSink sink;
    private final Map<String, String> charCss = new HashMap<>();
    private final Map<String, String> paraCss = new HashMap<>();
    private final Map<String, String> fillColor = new HashMap<>();
    private final Map<String, String> fillBorder = new HashMap<>();
    private final Map<String, String> binHref = new HashMap<>();
    private final Map<String, String> imgUrl = new HashMap<>();
    private final Map<String, int[]> imgSize = new HashMap<>();
    private final StringBuilder notes = new StringBuilder();
    private int noteNo = 0;
    private int depth = 0;
    private final DocumentBuilder builder;

    private final boolean page;
    private final Map<String, Integer> paraAlign = new HashMap<>();
    private long paraTop = 0;   // 문단 기준 개체의 기준점(문단이 원래 시작할 자리)
    private long apTop = 0;     // 문단 상자의 실제 위치
    private boolean inFloat = false;
    private long pw = 59528, ph = 84188, ml = 8504, mr = 8504, mt = 5668, mb = 4252, mh = 4252, mf = 4252, mg = 0;

    HwpxParser(File file, DocConverter.ImageSink sink, boolean pageMode) throws Exception {
        this.sink = sink;
        this.page = pageMode;
        try {
            zip = new ZipFile(file);
        } catch (Exception e) {
            throw new HwpException("HWPX 문서가 아니거나 손상된 파일입니다.");
        }
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (!e.isDirectory()) files.add(e.getName());
        }
        if (!files.contains("Contents/header.xml") && findSections().isEmpty()) {
            zip.close();
            throw new HwpException("HWPX 문서가 아니거나 손상된 파일입니다.");
        }
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        f.setExpandEntityReferences(false);
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) { }
        builder = f.newDocumentBuilder();
    }

    private Element parse(String path) {
        ZipEntry e = zip.getEntry(path);
        if (e == null) return null;
        try (InputStream in = zip.getInputStream(e)) {
            Document doc = builder.parse(in);
            return doc.getDocumentElement();
        } catch (Exception ex) {
            return null;
        }
    }

    private byte[] read(String path) {
        ZipEntry e = path == null ? null : zip.getEntry(path);
        if (e == null) return null;
        try (InputStream in = zip.getInputStream(e)) {
            long sz = e.getSize();
            ByteArrayOutputStream out = new ByteArrayOutputStream(sz > 0 && sz < (64 << 20) ? (int) sz : 65536);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } catch (Exception ex) {
            return null;
        }
    }

    private static String local(Node n) {
        String s = n.getNodeName();
        int i = s.indexOf(':');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    private static List<Element> all(Element root, String name) {
        List<Element> r = new ArrayList<>();
        NodeList nl = root.getElementsByTagName("*");
        for (int i = 0; i < nl.getLength(); i++) {
            Element e = (Element) nl.item(i);
            if (local(e).equals(name)) r.add(e);
        }
        return r;
    }

    private static Element first(Element root, String name) {
        NodeList nl = root.getElementsByTagName("*");
        for (int i = 0; i < nl.getLength(); i++) {
            if (local(nl.item(i)).equals(name)) return (Element) nl.item(i);
        }
        return null;
    }

    private static List<Element> kids(Element e) {
        List<Element> r = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE) r.add((Element) n);
        }
        return r;
    }

    private static Element kid(Element e, String name) {
        for (Element k : kids(e)) if (local(k).equals(name)) return k;
        return null;
    }

    private static long num(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }

    private List<String> findSections() {
        TreeMap<Integer, String> m = new TreeMap<>();
        Pattern p = Pattern.compile("^Contents/section(\\d+)\\.xml$", Pattern.CASE_INSENSITIVE);
        for (String k : files) {
            Matcher mt = p.matcher(k);
            if (mt.find()) m.put(Integer.parseInt(mt.group(1)), k);
        }
        return new ArrayList<>(m.values());
    }

    private boolean anchored = true; // 줄 배치 정보가 있는 구역: 문단을 저장된 위치에 고정

    private String pageOpenHtml() {
        if (!anchored) {
            // 줄 배치 정보가 없는 문서(다른 프로그램이 만든 HWP 등): 여백 안에서 흐름 배치
            return "<div class=\"page\" style=\"width:" + Html.px(pw) + "px;height:" + Html.px(ph) + "px;padding:"
                    + Html.px(mt + mh) + "px " + Html.px(mr) + "px " + Html.px(mb + mf) + "px " + Html.px(ml + mg) + "px\">";
        }
        return "<div class=\"page\" style=\"width:" + Html.px(pw) + "px;height:" + Html.px(ph) + "px\">";
    }

    /** 쪽 보기: 문단을 한글이 저장한 세로 위치(본문 기준 HWPUNIT)에 그대로 놓는다 → 오차가 쌓이지 않음 */
    private String apOpen(long vert) {
        return "<div class=\"ap\" style=\"top:" + Html.px(mt + mh + vert) + "px;left:" + Html.px(ml + mg) + "px;width:"
                + Html.px(pw - ml - mr - mg) + "px\">";
    }

    /** 띄운 개체 좌표(종이 기준)를 현재 문단 상자 기준으로 바꾸기 위한 원점 */
    private long[] floatOrigin() {
        return page && anchored ? new long[]{ml + mg, mt + mh + apTop} : new long[]{0, 0};
    }

    private void readPage(Element sec) {
        Element pp = first(sec, "pagePr");
        if (pp == null) return;
        long w = num(pp.getAttribute("width")), h = num(pp.getAttribute("height"));
        if (w >= 7200 && h >= 7200) {
            pw = w; ph = h;
            String ls = pp.getAttribute("landscape").toUpperCase(Locale.ROOT);
            if ((ls.equals("NARROWLY") || ls.equals("1")) && pw < ph) { pw = h; ph = w; }
        }
        Element m = kid(pp, "margin");
        if (m != null) {
            ml = num(m.getAttribute("left")); mr = num(m.getAttribute("right"));
            mt = num(m.getAttribute("top")); mb = num(m.getAttribute("bottom"));
            mh = num(m.getAttribute("header")); mf = num(m.getAttribute("footer")); mg = num(m.getAttribute("gutter"));
        }
    }

    private static List<Element> segs(Element p) {
        Element lsa = kid(p, "linesegarray");
        List<Element> r = new ArrayList<>();
        if (lsa != null) for (Element k : kids(lsa)) if (local(k).equals("lineseg")) r.add(k);
        return r;
    }

    void write(Writer w) throws Exception {
        try {
            parseHeader();
            parseManifest();
            List<String> sections = findSections();
            if (sections.isEmpty()) throw new HwpException("본문을 찾을 수 없습니다.");
            StringBuilder out = new StringBuilder(256 * 1024);
            boolean headDone = false;
            int count = 0;
            for (String s : sections) {
                Element sec = parse(s);
                if (sec == null) continue;
                readPage(sec);
                if (!headDone) { w.write(Html.head(page, Html.px(pw))); headDone = true; }
                anchored = false;
                for (Element p : kids(sec)) if (local(p).equals("p") && !segs(p).isEmpty()) { anchored = true; break; }
                if (page) out.append(pageOpenHtml());
                else if (count > 0) out.append("<hr class=\"sec\">");
                count++;
                long prevLast = -1, lastBottom = 0, prevEnd = 0, prevLineH = 0;
                for (Element p : kids(sec)) {
                    if (!local(p).equals("p")) continue;
                    if (page && anchored) {
                        List<Element> sg = segs(p);
                        long top = lastBottom;
                        long anchor = lastBottom;
                        if (!sg.isEmpty()) {
                            Element f = sg.get(0), l = sg.get(sg.size() - 1);
                            long first = num(f.getAttribute("vertpos")), last = num(l.getAttribute("vertpos"));
                            if (prevLast >= 0 && (first <= prevLast || first < prevEnd - Math.max(1000, prevLineH / 2))) { out.append("</div>").append(pageOpenHtml()); anchor = 0; }
                            if (prevLast < 0) anchor = 0;
                            top = first;
                            lastBottom = last + num(l.getAttribute("vertsize")) + num(l.getAttribute("spacing"));
                            prevEnd = last + num(l.getAttribute("vertsize"));
                            prevLineH = num(l.getAttribute("vertsize"));
                            prevLast = last;
                        }
                        paraTop = Math.min(top, anchor);
                        apTop = top;
                        out.append(apOpen(top));
                        renderP(p, out, "");
                        out.append("</div>");
                    } else {
                        renderP(p, out, "");
                    }
                    if (out.length() > 128 * 1024) { w.append(out); out.setLength(0); }
                }
                if (page) out.append("</div>");
            }
            if (count == 0) throw new HwpException("본문을 읽을 수 없습니다.");
            if (notes.length() > 0) out.append("<div class=\"notes\">").append(notes).append("</div>");
            w.append(out);
            w.write(Html.TAIL);
            w.flush();
        } finally {
            try { zip.close(); } catch (Exception ignored) { }
        }
    }

    // ───────────────────────── header.xml ─────────────────────────

    private void parseHeader() {
        Element h = parse("Contents/header.xml");
        if (h == null) return;

        Map<String, String> hangulFaces = new HashMap<>();
        for (Element ff : all(h, "fontface")) {
            if (!"HANGUL".equalsIgnoreCase(ff.getAttribute("lang"))) continue;
            for (Element font : kids(ff)) if (local(font).equals("font")) hangulFaces.put(font.getAttribute("id"), font.getAttribute("face"));
        }

        for (Element cp : all(h, "charPr")) {
            StringBuilder s = new StringBuilder();
            long height = num(cp.getAttribute("height"));
            if (height > 0 && height != 1000) s.append("font-size:").append(Html.num(height / 1000.0)).append("em;");
            String color = cp.getAttribute("textColor");
            if (color.startsWith("#") && color.length() == 7 && !color.equals("#000000")) s.append("color:").append(color).append(';');
            boolean ul = false, st = false;
            for (Element k : kids(cp)) {
                String n = local(k);
                if (n.equals("bold")) s.append("font-weight:bold;");
                else if (n.equals("italic")) s.append("font-style:italic;");
                else if (n.equals("underline")) ul = !"NONE".equalsIgnoreCase(k.getAttribute("type")) && !k.getAttribute("type").isEmpty();
                else if (n.equals("strikeout")) {
                    String shape = k.getAttribute("shape");
                    st = !shape.isEmpty() && !"NONE".equalsIgnoreCase(shape) && !"3D".equalsIgnoreCase(shape);
                } else if (n.equals("supscript")) s.append("vertical-align:super;font-size:.7em;");
                else if (n.equals("subscript")) s.append("vertical-align:sub;font-size:.7em;");
                else if (n.equals("fontRef")) {
                    if (Html.isSerif(hangulFaces.get(k.getAttribute("hangul")))) s.append("font-family:serif;");
                }
            }
            Element spc = kid(cp, "spacing");
            if (page && spc != null) {
                long v = num(spc.getAttribute("hangul"));
                if (v != 0) s.append("letter-spacing:").append(Html.num(v / 100.0)).append("em;");
            }
            if (ul && st) s.append("text-decoration:underline line-through;");
            else if (ul) s.append("text-decoration:underline;");
            else if (st) s.append("text-decoration:line-through;");
            charCss.put(cp.getAttribute("id"), s.length() == 0 ? "<span>" : "<span style=\"" + s + "\">");
        }

        for (Element pp : all(h, "paraPr")) {
            StringBuilder s = new StringBuilder();
            Element al = first(pp, "align");
            String a = al != null ? al.getAttribute("horizontal").toUpperCase(Locale.ROOT) : "JUSTIFY";
            int code = a.equals("LEFT") ? 1 : a.equals("RIGHT") ? 2 : a.equals("CENTER") ? 3 : 0;
            s.append("text-align:").append(Html.alignCss(code)).append(';');
            Element left = first(pp, "left");
            Element ind = first(pp, "intent");
            long lv = left != null ? Math.min(240, Math.max(0, num(left.getAttribute("value")) / 150)) : 0;
            long iv = ind != null ? Math.max(-240, Math.min(240, num(ind.getAttribute("value")) / 150)) : 0;
            if (lv > 0) s.append("margin-left:").append(lv).append("px;");
            if (iv != 0) s.append("text-indent:").append(iv).append("px;");
            if (iv < 0) s.append("padding-left:").append(-iv).append("px;");
            paraCss.put(pp.getAttribute("id"), s.toString());
            paraAlign.put(pp.getAttribute("id"), code);
        }

        for (Element bf : all(h, "borderFill")) {
            StringBuilder bc = new StringBuilder();
            for (String side : new String[]{"left", "right", "top", "bottom"}) {
                Element b = kid(bf, side + "Border");
                if (b == null) continue;
                bc.append("border-").append(side).append(':').append(Html.borderCss(lineType(b.getAttribute("type")),
                        mm(b.getAttribute("width")), b.getAttribute("color").startsWith("#") ? b.getAttribute("color") : "#000000")).append(';');
            }
            fillBorder.put(bf.getAttribute("id"), bc.toString());
            Element wb = first(bf, "winBrush");
            if (wb == null) continue;
            String c = wb.getAttribute("faceColor");
            if (c.startsWith("#") && c.length() == 7 && !c.equalsIgnoreCase("#FFFFFF")) fillColor.put(bf.getAttribute("id"), c);
        }
    }

    private static int lineType(String t) {
        switch (t.toUpperCase(Locale.ROOT)) {
            case "NONE": case "": return 0;
            case "DASH": return 2;
            case "DOT": return 3;
            case "DASH_DOT": return 4;
            case "DASH_DOT_DOT": return 5;
            case "LONG_DASH": return 6;
            case "CIRCLE": return 7;
            case "DOUBLE_SLIM": case "SLIM_THICK": case "THICK_SLIM": case "SLIM_THICK_SLIM": return 8;
            default: return 1;
        }
    }

    private static double mm(String w) {
        try { return Double.parseDouble(w.replace("mm", "").trim()); } catch (Exception e) { return 0.12; }
    }

    private void parseManifest() {
        Element m = parse("Contents/content.hpf");
        if (m == null) return;
        for (Element it : all(m, "item")) {
            String id = it.getAttribute("id"), href = it.getAttribute("href");
            if (!id.isEmpty() && !href.isEmpty()) binHref.put(id, href);
        }
    }

    // ───────────────────────── 본문 ─────────────────────────

    private void renderP(Element p, StringBuilder o) { renderP(p, o, ""); }

    private void renderP(Element p, StringBuilder o, String extra) {
        if (depth > 30) return;
        depth++;
        String pid = p.getAttribute("paraPrIDRef");
        List<Element> sg = page ? segs(p) : new ArrayList<Element>();
        if (!sg.isEmpty() && isPureText(p)) {
            renderLines(p, sg, o, extra, paraAlign.containsKey(pid) ? paraAlign.get(pid) : 0);
            depth--;
            return;
        }
        String css = paraCss.get(pid);
        String st = (page && !sg.isEmpty() ? "" : (css != null ? css : "")) + extra;
        if (!sg.isEmpty()) {
            Element f = sg.get(0);
            st += "margin-left:" + Html.px(num(f.getAttribute("horzpos"))) + "px;width:" + Html.px(num(f.getAttribute("horzsize")))
                    + "px;min-height:" + Html.px(num(f.getAttribute("vertsize"))) + "px;";
            if (css != null) { int i = css.indexOf("text-align:"); if (i >= 0) st += css.substring(i, css.indexOf(';', i) + 1); }
        }
        o.append("<div class=\"p\"").append(st.isEmpty() ? "" : " style=\"" + st + "\"").append('>');
        int mark = o.length();
        for (Element k : kids(p)) {
            String n = local(k);
            if (n.equals("run")) renderRun(k, o);
            else if (!n.equals("linesegarray")) renderObject(k, o);
        }
        if (o.length() == mark) o.append("<br>");
        o.append("</div>");
        depth--;
    }

    /** 글자만 있는 문단인지 (줄 시작 위치를 글자 수로 그대로 맞출 수 있는 경우) */
    private static boolean isPureText(Element p) {
        for (Element k : kids(p)) {
            String n = local(k);
            if (n.equals("linesegarray")) continue;
            if (!n.equals("run")) return false;
            for (Element r : kids(k)) {
                if (!local(r).equals("t")) return false;
                for (Element x : kids(r)) {
                    String xn = local(x);
                    if (!(xn.equals("nbSpace") || xn.equals("fwSpace") || xn.equals("hyphen") || xn.equals("lineBreak"))) return false;
                }
            }
        }
        return true;
    }

    private void renderLines(Element p, List<Element> sg, StringBuilder o, String extra, int alignCode) {
        int n = sg.size();
        int[] st = new int[n];
        long[] vt = new long[n], h = new long[n], col = new long[n], wd = new long[n];
        for (int k = 0; k < n; k++) {
            Element e = sg.get(k);
            st[k] = (int) num(e.getAttribute("textpos"));
            vt[k] = num(e.getAttribute("vertpos"));
            h[k] = num(e.getAttribute("vertsize")) + num(e.getAttribute("spacing"));
            col[k] = num(e.getAttribute("horzpos"));
            wd[k] = num(e.getAttribute("horzsize"));
        }
        String align = Html.alignCss(alignCode);
        boolean just = align.equals("justify");
        o.append("<div class=\"p\"").append(extra.isEmpty() ? "" : " style=\"" + extra + "\"").append('>');
        final int[] li = {0}, idx = {0};
        final boolean[] prevSpace = {true};
        Runnable openLine = () -> {
            int k = li[0];
            long hh = (k + 1 < n && vt[k + 1] > vt[k]) ? vt[k + 1] - vt[k] : h[k];
            long hp = Math.max(1, Html.px(hh));
            o.append("<div class=\"ln\" style=\"margin-left:").append(Html.px(col[k])).append("px;width:")
                    .append(Math.max(1, Html.px(wd[k]))).append("px;line-height:").append(hp).append("px;min-height:")
                    .append(hp).append("px;text-align:").append(align).append(';');
            if (just && k < n - 1) o.append("text-align-last:justify;");
            o.append("\">");
        };
        openLine.run();
        for (Element run : kids(p)) {
            if (!local(run).equals("run")) continue;
            String open = charCss.get(run.getAttribute("charPrIDRef"));
            if (open == null) open = "<span>";
            for (Element t : kids(run)) {
                StringBuilder chars = new StringBuilder();
                collect(t, chars);
                boolean inSpan = false;
                for (int i = 0; i < chars.length(); i++) {
                    while (li[0] + 1 < n && st[li[0] + 1] <= idx[0]) {
                        if (inSpan) { o.append("</span>"); inSpan = false; }
                        o.append("</div>");
                        li[0]++;
                        if (depth == 1 && anchored && vt[li[0]] < vt[li[0] - 1]) {
                            o.append("</div></div></div>").append(pageOpenHtml()).append(apOpen(vt[li[0]])).append("<div class=\"p\">");
                            apTop = vt[li[0]];
                            paraTop = 0;
                        }
                        openLine.run();
                        prevSpace[0] = true;
                    }
                    char c = chars.charAt(i);
                    idx[0]++;
                    if (c == '\n') continue;
                    if (!inSpan) { o.append(open); inSpan = true; }
                    if (c == ' ') { o.append(prevSpace[0] ? '\u00A0' : ' '); prevSpace[0] = true; }
                    else { Html.esc(o, c); prevSpace[0] = false; }
                }
                if (inSpan) o.append("</span>");
            }
        }
        if (depth == 1 && anchored) {
            for (int q = li[0] + 1; q < n; q++) {
                if (vt[q] < vt[q - 1]) {
                    o.append("</div></div></div>").append(pageOpenHtml()).append(apOpen(vt[q])).append("<div class=\"p\">");
                    apTop = vt[q];
                    paraTop = 0;
                    li[0] = q;
                    openLine.run();
                }
            }
        }
        o.append("</div></div>");
    }

    private static void collect(Element t, StringBuilder sb) {
        for (Node x = t.getFirstChild(); x != null; x = x.getNextSibling()) {
            if (x.getNodeType() == Node.TEXT_NODE || x.getNodeType() == Node.CDATA_SECTION_NODE) sb.append(x.getNodeValue());
            else if (x.getNodeType() == Node.ELEMENT_NODE) {
                String n = local(x);
                if (n.equals("nbSpace")) sb.append('\u00A0');
                else if (n.equals("fwSpace")) sb.append(' ');
                else if (n.equals("hyphen")) sb.append('-');
                else if (n.equals("lineBreak")) sb.append('\n');
            }
        }
    }

    private void renderRun(Element run, StringBuilder o) {
        String open = charCss.get(run.getAttribute("charPrIDRef"));
        if (open == null) open = "<span>";
        boolean inSpan = false;
        for (Element k : kids(run)) {
            String n = local(k);
            if (n.equals("t")) {
                if (!inSpan) { o.append(open); inSpan = true; }
                renderText(k, o);
            } else if (n.equals("secPr") || n.equals("linesegarray")) {
                // 구역 정의 등은 표시하지 않음
            } else {
                if (inSpan) { o.append("</span>"); inSpan = false; }
                renderObject(k, o);
            }
        }
        if (inSpan) o.append("</span>");
    }

    private void renderText(Element t, StringBuilder o) {
        for (Node n = t.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.TEXT_NODE || n.getNodeType() == Node.CDATA_SECTION_NODE) {
                String s = n.getNodeValue();
                for (int i = 0; i < s.length(); i++) Html.esc(o, s.charAt(i));
            } else if (n.getNodeType() == Node.ELEMENT_NODE) {
                String name = local(n);
                if (name.equals("tab")) o.append("    ");
                else if (name.equals("lineBreak")) o.append("<br>");
                else if (name.equals("nbSpace")) o.append(" ");
                else if (name.equals("fwSpace")) o.append(' ');
                else if (name.equals("hyphen")) o.append('-');
                else renderText((Element) n, o);
            }
        }
    }

    /** 표·그림·수식·각주 및 글상자 등 기타 개체 */
    private static int rel(String v, boolean horz) {
        v = v.toUpperCase(Locale.ROOT);
        if (v.equals("PAPER")) return 0;
        if (v.equals("PAGE")) return 1;
        if (horz) return v.equals("COLUMN") ? 2 : 3;
        return 2;
    }

    private static int align(String v) {
        v = v.toUpperCase(Locale.ROOT);
        return v.equals("CENTER") ? 1 : (v.equals("BOTTOM") || v.equals("RIGHT")) ? 2 : 0;
    }

    private void renderObject(Element e, StringBuilder o) {
        Element pos = kid(e, "pos");
        if (page && !inFloat && depth == 1 && pos != null) {
            String tac = pos.getAttribute("treatAsChar");
            Element sz = kid(e, "sz");
            long w = sz != null ? num(sz.getAttribute("width")) : 0, h = sz != null ? num(sz.getAttribute("height")) : 0;
            if ((tac.equals("0") || tac.equalsIgnoreCase("false")) && w > 0) {
                String wrap = e.getAttribute("textWrap").toUpperCase(Locale.ROOT);
                o.append(Html.floatCss(new long[]{pw, ph, ml, mr, mt, mb, mh, mf, mg}, floatOrigin(),
                        rel(pos.getAttribute("vertRelTo"), false), align(pos.getAttribute("vertAlign")),
                        rel(pos.getAttribute("horzRelTo"), true), align(pos.getAttribute("horzAlign")),
                        num(pos.getAttribute("vertOffset")), num(pos.getAttribute("horzOffset")), w, h, paraTop,
                        wrap.equals("BEHIND_TEXT") ? 2 : wrap.equals("IN_FRONT_OF_TEXT") ? 3 : wrap.equals("TOP_AND_BOTTOM") ? 1 : 0));
                inFloat = true;
                try { renderObjectBody(e, o); } finally { inFloat = false; }
                o.append("</div>");
                return;
            }
        }
        if (page && depth > 1 && pos != null) {
            String tac = pos.getAttribute("treatAsChar");
            String wrap = e.getAttribute("textWrap").toUpperCase(Locale.ROOT);
            Element sz = kid(e, "sz");
            long w = sz != null ? num(sz.getAttribute("width")) : 0;
            if ((tac.equals("0") || tac.equalsIgnoreCase("false")) && w > 0 && (wrap.equals("BEHIND_TEXT") || wrap.equals("IN_FRONT_OF_TEXT"))) {
                o.append(Html.cellFloatCss(num(pos.getAttribute("horzOffset")), num(pos.getAttribute("vertOffset")), w,
                        wrap.equals("BEHIND_TEXT") ? 2 : 3, align(pos.getAttribute("horzAlign")), 0));
                inFloat = true;
                try { renderObjectBody(e, o); } finally { inFloat = false; }
                o.append("</div>");
                return;
            }
        }
        renderObjectBody(e, o);
    }

    private void renderObjectBody(Element e, StringBuilder o) {
        String n = local(e);
        switch (n) {
            case "tbl": renderTable(e, o); return;
            case "pic": renderPic(e, o); return;
            case "equation": {
                Element sc = kid(e, "script");
                String s = sc != null ? sc.getTextContent().trim() : "";
                if (!s.isEmpty()) o.append("<span class=\"eq\">").append(Html.equation(s)).append("</span>");
                return;
            }
            case "footNote":
            case "endNote": {
                noteNo++;
                o.append("<sup class=\"fn\">").append(noteNo).append(")</sup>");
                StringBuilder nb = new StringBuilder("<div class=\"note\"><b>").append(noteNo).append(")</b>");
                for (Element p : all(e, "p")) if (p.getParentNode() != null && local(p.getParentNode()).equals("subList")) renderP(p, nb);
                nb.append("</div>");
                notes.append(nb);
                return;
            }
            case "header": case "footer": case "pageNum": case "pageHiding": case "fieldBegin": case "fieldEnd":
            case "bookmark": case "colPr": case "autoNum": case "newNum": case "hiddenComment":
                return;
            case "p": renderP(e, o); return;
            default:
                for (Element k : kids(e)) renderObject(k, o);
        }
    }

    private void renderPic(Element pic, StringBuilder o) {
        Element img = first(pic, "img");
        String ref = img != null ? img.getAttribute("binaryItemIDRef") : "";
        String url = ref.isEmpty() ? null : imageUrl(ref);
        if (url == null) {
            o.append("<span class=\"miss\">그림</span>");
            return;
        }
        long w = 0, h = 0;
        Element cur = kid(pic, "curSz");
        if (cur != null) { w = num(cur.getAttribute("width")); h = num(cur.getAttribute("height")); }
        if (w <= 0) {
            Element sz = kid(pic, "sz");
            if (sz != null) { w = num(sz.getAttribute("width")); h = num(sz.getAttribute("height")); }
        }
        Element clip = kid(pic, "imgClip");
        o.append("<div class=\"obj\">");
        Html.img(o, url, imgSize.get(ref), w, h,
                clip != null ? num(clip.getAttribute("left")) : 0, clip != null ? num(clip.getAttribute("top")) : 0,
                clip != null ? num(clip.getAttribute("right")) : 0, clip != null ? num(clip.getAttribute("bottom")) : 0, page);
        o.append("</div>");
    }

    private String imageUrl(String id) {
        if (imgUrl.containsKey(id)) return imgUrl.get(id);
        String href = binHref.get(id);
        byte[] data = null;
        if (href != null) {
            if (files.contains(href)) data = read(href);
            else if (files.contains("Contents/" + href)) { href = "Contents/" + href; data = read(href); }
        }
        if (data == null) {
            for (String k : files) {
                if (k.startsWith("BinData/") && k.substring(8).startsWith(id + ".")) { href = k; data = read(k); break; }
            }
        }
        String url = null;
        String mime = Html.imageMime(data);
        if (mime == null && TiffToBmp.isTiff(data)) {
            byte[] bmp = TiffToBmp.convert(data);
            if (bmp != null) {
                url = sink.put(href.substring(href.lastIndexOf('/') + 1).replaceAll("\\.[^.]*$", "") + ".bmp", "image/bmp", bmp);
                imgSize.put(id, Html.imageSize(bmp));
            }
        } else if (mime == null && WmfToSvg.isWmf(data)) {
            byte[] svg = WmfToSvg.convert(data);
            if (svg != null) {
                String name = href.substring(href.lastIndexOf('/') + 1).replaceAll("\\.[^.]*$", "") + ".svg";
                url = sink.put(name, "image/svg+xml", svg);
            }
        } else if (mime != null) {
            String name = href.substring(href.lastIndexOf('/') + 1);
            url = sink.put(name, mime, data);
            imgSize.put(id, Html.imageSize(data));
        }
        imgUrl.put(id, url);
        return url;
    }

    private void renderTable(Element tbl, StringBuilder o) {
        Element capEl = kid(tbl, "caption");
        StringBuilder cap = new StringBuilder();
        if (capEl != null) { Element sl = kid(capEl, "subList"); if (sl != null) for (Element p : kids(sl)) if (local(p).equals("p")) renderP(p, cap); }
        boolean capTop = capEl != null && "TOP".equalsIgnoreCase(capEl.getAttribute("side"));
        if (cap.length() > 0 && capTop) o.append("<div class=\"cap\">").append(cap).append("</div>");
        renderTableBody(tbl, o);
        if (cap.length() > 0 && !capTop) o.append("<div class=\"cap\">").append(cap).append("</div>");
    }

    private void renderTableBody(Element tbl, StringBuilder o) {
        o.append("<div class=\"tw\"><table");
        Element tsz = kid(tbl, "sz");
        long tableW = tsz != null ? num(tsz.getAttribute("width")) : 0;
        if (page && tableW > 0) o.append(" style=\"width:").append(Html.px(tableW)).append("px\"");
        o.append('>');
        if (page) {
            List<long[]> spec = new ArrayList<>();
            int cols = (int) Math.max(1, num(tbl.getAttribute("colCnt")));
            for (Element tr : kids(tbl)) {
                if (!local(tr).equals("tr")) continue;
                int seq = 0;
                for (Element tc : kids(tr)) {
                    if (!local(tc).equals("tc")) continue;
                    Element ad = kid(tc, "cellAddr"), sp = kid(tc, "cellSpan"), cz = kid(tc, "cellSz");
                    long col = ad != null ? num(ad.getAttribute("colAddr")) : seq;
                    long cs = sp != null ? Math.max(1, num(sp.getAttribute("colSpan"))) : 1;
                    spec.add(new long[]{col, cs, cz != null ? num(cz.getAttribute("width")) : 0});
                    cols = (int) Math.max(cols, col + cs);
                    seq += cs;
                }
            }
            Html.colgroup(o, Html.columnWidths(cols, spec, tableW));
        }
        for (Element tr : kids(tbl)) {
            if (!local(tr).equals("tr")) continue;
            o.append("<tr>");
            for (Element tc : kids(tr)) {
                if (!local(tc).equals("tc")) continue;
                o.append("<td");
                Element span = kid(tc, "cellSpan");
                if (span != null) {
                    long cs = num(span.getAttribute("colSpan")), rs = num(span.getAttribute("rowSpan"));
                    if (cs > 1) o.append(" colspan=\"").append(cs).append('"');
                    if (rs > 1) o.append(" rowspan=\"").append(rs).append('"');
                }
                StringBuilder st = new StringBuilder();
                Element sz = kid(tc, "cellSz");
                long w = sz != null ? num(sz.getAttribute("width")) : 0;
                long hgt = sz != null ? num(sz.getAttribute("height")) : 0;
                if (page) {
                    if (w > 0) st.append("width:").append(Html.px(w)).append("px;");
                    if (hgt > 0) st.append("height:").append(Html.px(hgt)).append("px;");
                    Element cm = "0".equals(tc.getAttribute("hasMargin")) ? kid(tbl, "inMargin") : kid(tc, "cellMargin");
                    if (cm == null) cm = kid(tbl, "inMargin");
                    if (cm != null) st.append("padding:").append(Html.px(num(cm.getAttribute("top")))).append("px ")
                            .append(Html.px(num(cm.getAttribute("right")))).append("px ")
                            .append(Html.px(num(cm.getAttribute("bottom")))).append("px ")
                            .append(Html.px(num(cm.getAttribute("left")))).append("px;");
                    Element sl = kid(tc, "subList");
                    String va = sl != null ? sl.getAttribute("vertAlign").toUpperCase(Locale.ROOT) : "";
                    st.append("vertical-align:").append(va.equals("CENTER") ? "middle" : va.equals("BOTTOM") ? "bottom" : "top").append(';');
                } else if (w > 0) st.append("min-width:").append(Math.min(Html.px(w), 700) / 2).append("px;")
                        .append("width:").append(Html.px(w)).append("px;");
                String bg = fillColor.get(tc.getAttribute("borderFillIDRef"));
                if (bg != null) st.append("background:").append(bg).append(';');
                String bd = fillBorder.get(tc.getAttribute("borderFillIDRef"));
                st.append(bd != null ? bd : "border:1px solid #000;");
                if (st.length() > 0) o.append(" style=\"").append(st).append('"');
                o.append('>');
                Element sub = kid(tc, "subList");
                // 칸 높이: 저장값은 최소 높이 → 줄 배치 정보로 구한 내용 높이와 비교
                long content = -1;
                boolean allEmpty = true;
                if (sub != null) for (Element p : kids(sub)) {
                    if (!local(p).equals("p")) continue;
                    List<Element> sg = segs(p);
                    if (!sg.isEmpty()) {
                        Element l = sg.get(sg.size() - 1);
                        content = Math.max(content, num(l.getAttribute("vertpos")) + num(l.getAttribute("vertsize")));
                    }
                    if (!p.getTextContent().trim().isEmpty() || first(p, "pic") != null || first(p, "tbl") != null) allEmpty = false;
                }
                boolean box = page && hgt > 0 && (content >= 0 || allEmpty);
                if (box) {
                    Element cm2 = "0".equals(tc.getAttribute("hasMargin")) ? kid(tbl, "inMargin") : kid(tc, "cellMargin");
                    long padV = cm2 != null ? Html.px(num(cm2.getAttribute("top"))) + Html.px(num(cm2.getAttribute("bottom"))) : 0;
                    long innerH = Math.max(0, Html.px(hgt) - padV - 1);
                    if (content >= 0) innerH = Math.max(innerH, Html.px(content));
                    String va2 = sub != null ? sub.getAttribute("vertAlign").toUpperCase(Locale.ROOT) : "";
                    o.append("<div class=\"cb\" style=\"height:").append(innerH).append("px;justify-content:")
                            .append(va2.equals("CENTER") ? "center" : va2.equals("BOTTOM") ? "flex-end" : "flex-start").append("\">");
                }
                boolean allSeg = sub != null;
                if (sub != null) for (Element p : kids(sub)) if (local(p).equals("p") && segs(p).isEmpty()) { allSeg = false; break; }
                if (box && allSeg) {
                    // 칸 안 문단을 저장된 세로 위치에 고정
                    o.setLength(o.lastIndexOf("<div class=\"cb\""));
                    Element cm3 = "0".equals(tc.getAttribute("hasMargin")) ? kid(tbl, "inMargin") : kid(tc, "cellMargin");
                    long padV3 = cm3 != null ? Html.px(num(cm3.getAttribute("top"))) + Html.px(num(cm3.getAttribute("bottom"))) : 0;
                    double inner = Math.max(Math.max(0, Html.px(hgt) - padV3 - 1), content / 75.0);
                    String va3 = sub.getAttribute("vertAlign").toUpperCase(Locale.ROOT);
                    double off = Math.max(0, va3.equals("CENTER") ? (inner - content / 75.0) / 2 : va3.equals("BOTTOM") ? inner - content / 75.0 : 0);
                    o.append("<div class=\"cb\" style=\"height:").append(Html.num(inner)).append("px;display:block;position:relative\">");
                    for (Element p : kids(sub)) {
                        if (!local(p).equals("p")) continue;
                        o.append("<div class=\"cp\" style=\"top:").append(Html.num(off + num(segs(p).get(0).getAttribute("vertpos")) / 75.0)).append("px\">");
                        renderP(p, o);
                        o.append("</div>");
                    }
                } else if (sub != null) for (Element p : kids(sub)) if (local(p).equals("p")) renderP(p, o);
                if (box) o.append("</div>");
                o.append("</td>");
            }
            o.append("</tr>");
        }
        o.append("</table></div>");
    }
}
