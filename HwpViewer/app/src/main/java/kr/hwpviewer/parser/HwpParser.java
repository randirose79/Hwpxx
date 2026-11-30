package kr.hwpviewer.parser;

import java.io.File;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** HWP 5.0 바이너리 문서 → HTML */
final class HwpParser {
    // DocInfo 태그
    private static final int T_ID_MAPPINGS = 17, T_BIN_DATA = 18, T_FACE_NAME = 19, T_BORDER_FILL = 20,
            T_CHAR_SHAPE = 21, T_PARA_SHAPE = 25;
    // BodyText 태그
    private static final int T_PARA_HEADER = 66, T_PARA_TEXT = 67, T_PARA_CHAR_SHAPE = 68, T_CTRL_HEADER = 71,
            T_LIST_HEADER = 72, T_TABLE = 77, T_PARA_LINE_SEG = 69, T_PAGE_DEF = 73, T_SHAPE_PICTURE = 85, T_EQEDIT = 88;

    static final class Rec {
        final int tag, level;
        final byte[] d;
        final List<Rec> kids = new ArrayList<>();
        Rec(int tag, int level, byte[] d) { this.tag = tag; this.level = level; this.d = d; }
    }

    private static final class CharShape {
        double pt = 10; int ratio = 100, spacing; boolean bold, italic, underline, strike, sup, sub; int color; String face;
    }

    private static final class ParaShape { int align, left, indent; }

    private static final class Cell {
        int col, row, cs = 1, rs = 1, fill = -1, valign; long w, h; int[] pad = new int[4]; String border;
        final List<Rec> paras = new ArrayList<>();
    }

    private final CfbReader cfb;
    private final DocConverter.ImageSink sink;
    private final boolean compressed;
    private final List<CharShape> charShapes = new ArrayList<>();
    private final List<ParaShape> paraShapes = new ArrayList<>();
    private final List<Integer> fills = new ArrayList<>();
    private final List<String> fillBorders = new ArrayList<>(); // 칸 테두리 CSS (border-left~bottom)
    private final List<String> binNames = new ArrayList<>();
    private final List<String> faces = new ArrayList<>();
    private final Map<Integer, String> spanCss = new HashMap<>();
    private final Map<Integer, String> imgUrl = new HashMap<>();
    private final Map<Integer, int[]> imgSize = new HashMap<>();
    private static final int T_SHAPE_COMPONENT = 76;
    private final StringBuilder notes = new StringBuilder();
    private int noteNo = 0;
    private int depth = 0;

    // 쪽 보기 상태 (HWPUNIT). 기본값: A4, 한글 기본 여백
    private final boolean page;
    private long paraTop = 0;   // 문단 기준 개체의 기준점(문단이 원래 시작할 자리)
    private long apTop = 0;     // 문단 상자의 실제 위치
    private long curLineVt = 0;  // 지금 그리는 (맨 바깥) 줄의 세로 위치
    private boolean dropAfter = false; // 맨 바깥 문단에서 지금 줄 뒤에 쪽이 넘어가는 줄이 있는지(=한글이 표를 나눈 흔적)
    private long tableTopHint = -1; // 표가 놓일 세로 위치(본문 기준). 쪽 나눔 계산용, 모르면 -1
    private final List<String> pendingParts = new ArrayList<>(); // 다음 쪽들로 넘어갈 표 조각
    private long cellW = 0;          // 지금 그리는 표 칸의 안쪽 폭
    private boolean paraHasText = true;
    private boolean inFloat = false;
    private long pw = 59528, ph = 84188, ml = 8504, mr = 8504, mt = 5668, mb = 4252, mh = 4252, mf = 4252, mg = 0;

    HwpParser(File file, DocConverter.ImageSink sink, boolean pageMode) throws Exception {
        this.sink = sink;
        this.page = pageMode;
        cfb = new CfbReader(file);
        byte[] fh = cfb.get("FileHeader");
        if (fh == null || fh.length < 40 || !new String(fh, 0, 17, "US-ASCII").equals("HWP Document File")) {
            throw new HwpException("올바른 HWP 5.0 문서가 아닙니다.");
        }
        int flags = Bin.i32(fh, 36);
        if ((flags & 2) != 0) throw new HwpException("암호가 설정된 문서는 열 수 없습니다.");
        if ((flags & 4) != 0 && !cfb.has("BodyText/Section0")) {
            throw new HwpException("배포용(열람 제한) 문서는 지원하지 않습니다.");
        }
        compressed = (flags & 1) != 0;
    }

    private byte[] stream(String name) throws HwpException {
        byte[] raw = cfb.get(name);
        if (raw == null) return null;
        return compressed ? Bin.inflate(raw) : raw;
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

    /** 새 쪽 열기. 앞 쪽에서 넘어온 표 조각이 있으면 새 쪽 맨 위에 놓는다(여러 쪽이면 쪽을 더 연다) */
    private String pageBreakHtml() {
        StringBuilder b = new StringBuilder(pageOpenHtml());
        while (!pendingParts.isEmpty()) {
            b.append(apOpen(0)).append(pendingParts.remove(0)).append("</div>");
            if (!pendingParts.isEmpty()) b.append("</div>").append(pageOpenHtml());
        }
        return b.toString();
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

    /** 문단의 줄 배치 정보: {첫 줄 세로 위치, 마지막 줄 아래 끝(줄 간격 포함), 마지막 줄 세로 위치, 마지막 줄 아래 끝(줄 간격 제외)} */
    private static long[] segInfo(Rec p) {
        for (Rec k : p.kids) {
            if (k.tag != T_PARA_LINE_SEG || k.d.length < 36) continue;
            int n = k.d.length / 36, l = (n - 1) * 36;
            long last = Bin.i32(k.d, l + 4);
            return new long[]{Bin.i32(k.d, 4), last + Bin.i32(k.d, l + 8) + Bin.i32(k.d, l + 20), last, last + Bin.i32(k.d, l + 8)};
        }
        return null;
    }

    /** 문단 단위로 변환하며 조금씩 Writer로 흘려보내 메모리 사용을 억제한다 */
    void write(Writer w) throws Exception {
        byte[] di = stream("DocInfo");
        if (di != null) parseDocInfo(readRecords(di));
        di = null;

        StringBuilder out = new StringBuilder(256 * 1024);
        boolean headDone = false;
        int sections = 0;
        for (int i = 0; i < 1000; i++) {
            String name = "BodyText/Section" + i;
            if (!cfb.has(name)) break;
            byte[] sec = stream(name);
            if (sec == null) break;
            List<Rec> recs = readRecords(sec);
            sec = null;
            for (Rec r : recs) {
                if (r.tag == T_PAGE_DEF && r.d.length >= 40) {
                    byte[] d = r.d;
                    pw = Bin.u32(d, 0); ph = Bin.u32(d, 4); ml = Bin.u32(d, 8); mr = Bin.u32(d, 12);
                    mt = Bin.u32(d, 16); mb = Bin.u32(d, 20); mh = Bin.u32(d, 24); mf = Bin.u32(d, 28); mg = Bin.u32(d, 32);
                    if ((Bin.i32(d, 36) & 1) != 0 && pw < ph) { long t = pw; pw = ph; ph = t; }
                    if (pw < 7200 || ph < 7200) { pw = 59528; ph = 84188; }
                    break;
                }
            }
            if (!headDone) { w.write(Html.head(page, Html.px(pw))); headDone = true; }
            Rec root = tree(recs);
            recs = null;

            long prevLast = -1, lastBottom = 0, prevEnd = 0, prevLineH = 0;
            anchored = false;
            for (Rec r : root.kids) if (r.tag == T_PARA_HEADER && segInfo(r) != null) { anchored = true; break; }
            if (page) out.append(pageOpenHtml());
            else if (sections > 0) out.append("<hr class=\"sec\">");
            for (Rec r : root.kids) {
                if (r.tag != T_PARA_HEADER) continue;
                if (page && anchored) {
                    long[] si = segInfo(r);
                    long top = lastBottom;
                    long anchor = lastBottom;
                    if (si != null) {
                        // 새 쪽: 위로 되돌아가거나, 앞 문단이 차지한 자리 안에서 시작하는 경우
                        // (앞 문단의 마지막 줄 높이 절반 이상 겹치면 같은 쪽일 수 없음: 쪽을 꽉 채운 표 다음 문단 등)
                        if (prevLast >= 0 && (si[0] <= prevLast || si[0] < prevEnd - Math.max(1000, prevLineH / 2))) {
                            out.append("</div>").append(pageBreakHtml());
                            anchor = 0;
                        }
                        if (prevLast < 0) anchor = 0;
                        top = si[0];
                        lastBottom = si[1];
                        prevLast = si[2];
                        prevEnd = si[3];
                        prevLineH = si[3] - si[2];
                    }
                    // 위아래 자리 차지 개체 때문에 아래로 밀린 문단도, 개체 위치는 원래 시작 자리 기준
                    paraTop = Math.min(top, anchor);
                    apTop = top;
                    out.append(apOpen(top));
                    renderPara(r, out, "");
                    out.append("</div>");
                } else {
                    renderPara(r, out, "");
                }
                if (out.length() > 128 * 1024) { w.append(out); out.setLength(0); }
            }
            while (page && !pendingParts.isEmpty()) out.append("</div>").append(pageBreakHtml());
            if (page) out.append("</div>");
            sections++;
        }
        if (sections == 0) throw new HwpException("본문을 찾을 수 없습니다.");
        if (notes.length() > 0) out.append("<div class=\"notes\">").append(notes).append("</div>");
        w.append(out);
        w.write(Html.TAIL);
        w.flush();
    }

    // ───────────────────────── 레코드 ─────────────────────────

    static List<Rec> readRecords(byte[] b) {
        List<Rec> list = new ArrayList<>();
        int p = 0;
        while (p + 4 <= b.length) {
            int h = Bin.i32(b, p);
            p += 4;
            int tag = h & 0x3FF, level = (h >>> 10) & 0x3FF, size = (h >>> 20) & 0xFFF;
            if (size == 0xFFF) {
                if (p + 4 > b.length) break;
                size = Bin.i32(b, p);
                p += 4;
            }
            if (size < 0 || p + size > b.length) size = Math.max(0, b.length - p);
            list.add(new Rec(tag, level, Arrays.copyOfRange(b, p, p + size)));
            p += size;
        }
        return list;
    }

    static Rec tree(List<Rec> list) {
        Rec root = new Rec(-1, -1, new byte[0]);
        Deque<Rec> stack = new ArrayDeque<>();
        stack.push(root);
        for (Rec r : list) {
            while (stack.peek().level >= r.level) stack.pop();
            stack.peek().kids.add(r);
            stack.push(r);
        }
        return root;
    }

    // ───────────────────────── DocInfo ─────────────────────────

    private void parseDocInfo(List<Rec> recs) {
        int hangulFonts = Integer.MAX_VALUE;
        int faceIdx = 0;
        for (Rec r : recs) {
            byte[] d = r.d;
            switch (r.tag) {
                case T_ID_MAPPINGS:
                    if (d.length >= 8) hangulFonts = Bin.i32(d, 4);
                    break;
                case T_BIN_DATA: {
                    int attr = Bin.u16(d, 0);
                    int type = attr & 0xF;
                    String name = null;
                    if (type == 1 || type == 2) {
                        int id = Bin.u16(d, 2);
                        String ext = Bin.wstr(d, 6, Bin.u16(d, 4));
                        name = String.format(Locale.US, "BinData/BIN%04X.%s", id, ext);
                    }
                    binNames.add(name);
                    break;
                }
                case T_FACE_NAME:
                    if (faceIdx++ < hangulFonts) faces.add(Bin.wstr(d, 3, Bin.u16(d, 1)));
                    break;
                case T_BORDER_FILL: {
                    int color = -1;
                    if (d.length >= 40 && (Bin.i32(d, 32) & 1) != 0) color = Bin.i32(d, 36);
                    fills.add(color);
                    // 4방향 테두리: 종류(1)·굵기(1)·색(4) × 왼·오·위·아래
                    StringBuilder bc = new StringBuilder();
                    String[] side = {"left", "right", "top", "bottom"};
                    for (int q = 0; q < 4 && d.length >= 2 + q * 6 + 6; q++) {
                        bc.append("border-").append(side[q]).append(':')
                                .append(Html.border(Bin.u8(d, 2 + q * 6), Bin.u8(d, 3 + q * 6), Bin.i32(d, 4 + q * 6))).append(';');
                    }
                    fillBorders.add(bc.toString());
                    break;
                }
                case T_CHAR_SHAPE: {
                    CharShape c = new CharShape();
                    if (d.length >= 56) {
                        int face = Bin.u16(d, 0);
                        c.face = face < faces.size() ? faces.get(face) : null;
                        int base = Bin.i32(d, 42);
                        if (base > 0) c.pt = base / 100.0;
                        int a = Bin.i32(d, 46);
                        c.italic = (a & 1) != 0;
                        c.bold = (a & 2) != 0;
                        c.underline = ((a >> 2) & 3) == 1;
                        c.sup = (a & (1 << 15)) != 0;
                        c.sub = (a & (1 << 16)) != 0;
                        // 취소선: 여부(18~20) + 모양(26~29). 모양이 범위 밖(다른 프로그램이 저장한 값)이면 무시
                        c.strike = ((a >> 18) & 7) != 0 && ((a >> 26) & 15) <= 12;
                        if (((a >> 4) & 15) > 12) c.underline = false;
                        c.color = Bin.i32(d, 52);
                        c.ratio = Bin.u8(d, 14);
                        c.spacing = (byte) Bin.u8(d, 21);
                    }
                    charShapes.add(c);
                    break;
                }
                case T_PARA_SHAPE: {
                    ParaShape p = new ParaShape();
                    int a = Bin.i32(d, 0);
                    p.align = (a >> 2) & 7;
                    p.left = Bin.i32(d, 4);
                    p.indent = Bin.i32(d, 12);
                    paraShapes.add(p);
                    break;
                }
                default:
                    break;
            }
        }
    }

    // ───────────────────────── 본문 ─────────────────────────

    private void renderParas(List<Rec> recs, StringBuilder o) {
        for (Rec r : recs) if (r.tag == T_PARA_HEADER) renderPara(r, o);
    }

    private String paraAttr(int id, String extra) {
        if (id < 0 || id >= paraShapes.size()) return extra.isEmpty() ? "" : " style=\"" + extra + "\"";
        ParaShape p = paraShapes.get(id);
        StringBuilder s = new StringBuilder(" style=\"text-align:").append(Html.alignCss(p.align)).append(';');
        long left = Math.min(240, Math.max(0, p.left / 150));
        if (left > 0) s.append("margin-left:").append(left).append("px;");
        long ind = Math.max(-240, Math.min(240, p.indent / 150));
        if (ind != 0) s.append("text-indent:").append(ind).append("px;");
        if (ind < 0) s.append("padding-left:").append(-ind).append("px;");
        return s.append(extra).append('"').toString();
    }

    private String spanOpen(int id) {
        String css = spanCss.get(id);
        if (css == null) {
            StringBuilder s = new StringBuilder();
            if (id >= 0 && id < charShapes.size()) {
                CharShape c = charShapes.get(id);
                if (Math.abs(c.pt - 10) > 0.05) s.append("font-size:").append(Html.num(c.pt / 10.0)).append("em;");
                if (c.bold) s.append("font-weight:bold;");
                if (c.italic) s.append("font-style:italic;");
                if (c.underline && c.strike) s.append("text-decoration:underline line-through;");
                else if (c.underline) s.append("text-decoration:underline;");
                else if (c.strike) s.append("text-decoration:line-through;");
                if ((c.color & 0xFFFFFF) != 0) s.append("color:").append(Html.colorRef(c.color)).append(';');
                if (Html.isSerif(c.face)) s.append("font-family:serif;");
                if (page && c.spacing != 0) s.append("letter-spacing:").append(Html.num(c.spacing / 100.0)).append("em;");
                if (page && c.ratio > 0 && c.ratio != 100) {
                    // 장평: 글자 폭만 줄이고, 줄어든 만큼 오른쪽 여백을 당김(\u0000 자리는 닫을 때 계산)
                    s.append("display:inline-block;transform:scaleX(").append(Html.num(c.ratio / 100.0))
                            .append(");transform-origin:0 0;margin-right:\u0000;");
                }
                if (c.sup) s.append("vertical-align:super;font-size:.7em;");
                else if (c.sub) s.append("vertical-align:sub;font-size:.7em;");
            }
            css = s.length() == 0 ? "<span>" : "<span style=\"" + s + "\">";
            spanCss.put(id, css);
        }
        return css;
    }

    private static boolean isExtended(int c) {
        return c == 1 || c == 2 || c == 3 || c == 11 || c == 12 || (c >= 14 && c <= 18) || (c >= 21 && c <= 23);
    }

    private static boolean isSingle(int c) {
        return c == 0 || c == 10 || c == 13 || (c >= 24 && c <= 31);
    }

    private void renderPara(Rec p, StringBuilder o) { renderPara(p, o, ""); }

    private void renderPara(Rec p, StringBuilder o, String extra) {
        if (depth > 30) return; // 비정상적으로 깊은 중첩 방지
        depth++;
        int ps = p.d.length >= 10 ? Bin.u16(p.d, 8) : -1;
        Rec text = null, cs = null, segRec = null;
        List<Rec> ctrls = new ArrayList<>();
        for (Rec k : p.kids) {
            if (k.tag == T_PARA_TEXT) text = k;
            else if (k.tag == T_PARA_CHAR_SHAPE) cs = k;
            else if (k.tag == T_CTRL_HEADER) ctrls.add(k);
            else if (k.tag == T_PARA_LINE_SEG) segRec = k;
        }
        int[] pos = new int[0], ids = new int[0];
        if (cs != null) {
            int n = cs.d.length / 8;
            pos = new int[n];
            ids = new int[n];
            for (int i = 0; i < n; i++) { pos[i] = Bin.i32(cs.d, i * 8); ids[i] = Bin.i32(cs.d, i * 8 + 4); }
        }

        // 쪽 보기: 한글이 저장해 둔 줄 배치(줄 시작 글자, 위치, 폭, 높이)를 그대로 사용
        int nSeg = page && segRec != null ? segRec.d.length / 36 : 0;
        Line ln = null;
        if (nSeg > 0) {
            ln = new Line(nSeg, ps >= 0 && ps < paraShapes.size() ? paraShapes.get(ps).align : 0);
            for (int k = 0; k < nSeg; k++) {
                byte[] d = segRec.d;
                int b = k * 36;
                ln.st[k] = Bin.i32(d, b);
                ln.vt[k] = Bin.i32(d, b + 4);
                ln.h[k] = Bin.i32(d, b + 8) + Bin.i32(d, b + 20);
                ln.col[k] = Bin.i32(d, b + 24);
                ln.wd[k] = Bin.i32(d, b + 28);
            }
            o.append("<div class=\"p\"").append(extra.isEmpty() ? "" : " style=\"" + extra + "\"").append('>');
        } else {
            o.append("<div class=\"p\"").append(paraAttr(ps, extra)).append('>');
        }
        int mark = o.length();
        Span sp = new Span();
        boolean prevSpace = true;
        boolean savedHasText = paraHasText;
        paraHasText = false;
        if (text != null) {
            for (int q = 0; q + 1 < text.d.length; q += 2) {
                int ch = Bin.u16(text.d, q);
                if (ch < 32) { if (!isSingle(ch)) q += 14; continue; }
                if (ch != ' ' && ch != 0x3000) { paraHasText = true; break; }
            }
        }
        int cur = Integer.MIN_VALUE;
        int csi = 0, ci = 0, li = 0;
        if (ln != null) { ln.open(o, 0); if (depth == 1) { curLineVt = ln.vt[0]; dropAfter = ln.dropAfter(0); } }
        byte[] t = text != null ? text.d : new byte[0];
        int len = t.length / 2;
        for (int i = 0; i < len; ) {
            if (ln != null) {
                while (li + 1 < nSeg && ln.st[li + 1] <= i) {
                    if (sp.open) { sp.close(o); cur = Integer.MIN_VALUE; }
                    o.append("</div>");
                    li++;
                    if (depth == 1 && anchored && ln.vt[li] < ln.vt[li - 1]) {
                        // 문단 중간에서 쪽이 넘어감
                        o.append("</div></div></div>").append(pageBreakHtml()).append(apOpen(ln.vt[li])).append("<div class=\"p\">");
                        apTop = ln.vt[li];
                        paraTop = 0;
                    }
                    ln.open(o, li);
                    if (depth == 1) { curLineVt = ln.vt[li]; dropAfter = ln.dropAfter(li); }
                    prevSpace = true;
                }
            }
            char c = (char) Bin.u16(t, i * 2);
            if (c < 32) {
                if (isSingle(c)) {
                    if (c == 10) { if (ln == null) o.append("<br>"); i++; continue; }
                    if (c == 30) c = '\u00A0';
                    else if (c == 31) c = ' ';
                    else if (c == 24) c = '-';
                    else { i++; continue; }
                } else if (c == 9) {
                    o.append("\u00A0\u00A0\u00A0\u00A0");
                    prevSpace = true;
                    i += 8;
                    continue;
                } else if (isExtended(c)) {
                    Rec ctrl = ci < ctrls.size() ? ctrls.get(ci++) : null;
                    if (sp.open) { sp.close(o); cur = Integer.MIN_VALUE; }
                    renderCtrl(ctrl, o);
                    i += 8;
                    continue;
                } else {
                    i += 8; // 기타 인라인 컨트롤
                    continue;
                }
            }
            while (csi + 1 < pos.length && pos[csi + 1] <= i) csi++;
            int shape = pos.length > 0 ? ids[csi] : -1;
            if (shape != cur || !sp.open) {
                if (sp.open) sp.close(o);
                sp.open(o, shape);
                cur = shape;
            }
            sp.add(c);
            if (ln != null && c == ' ') {
                // 연속 공백·줄 앞 공백이 사라지지 않도록
                o.append(prevSpace ? '\u00A0' : ' ');
                prevSpace = true;
            } else {
                if (Character.isHighSurrogate(c) || Character.isLowSurrogate(c)) o.append(c);
                else Html.esc(o, c);
                prevSpace = false;
            }
            i++;
        }
        if (sp.open) sp.close(o);
        paraHasText = savedHasText;
        // 글자 없이 문단 끝 표시만 다음 쪽으로 넘어간 경우에도 쪽을 넘김
        if (ln != null && depth == 1 && anchored) {
            for (int q = li + 1; q < nSeg; q++) {
                if (ln.vt[q] < ln.vt[q - 1]) {
                    o.append("</div></div></div>").append(pageBreakHtml()).append(apOpen(ln.vt[q])).append("<div class=\"p\">");
                    apTop = ln.vt[q];
                    paraTop = 0;
                    ln.open(o, q);
                    li = q;
                }
            }
        }
        if (ln != null) o.append("</div>");
        else if (o.length() == mark) o.append("<br>");
        o.append("</div>");
        depth--;
    }

    /** 글자 모양 구간(span). 장평이 있으면 줄어든 폭만큼 오른쪽 여백을 닫을 때 계산해 넣는다 */
    private final class Span {
        boolean open;
        int ph = -1;
        double em, ratio = 1;

        void open(StringBuilder o, int shape) {
            String tag = spanOpen(shape);
            int z = tag.indexOf('\u0000');
            ph = z >= 0 ? o.length() + z : -1;
            ratio = (z >= 0 && shape >= 0 && shape < charShapes.size()) ? charShapes.get(shape).ratio / 100.0 : 1;
            em = 0;
            o.append(tag);
            open = true;
        }

        void add(char c) { if (ph >= 0) em += Html.charEm(c); }

        void close(StringBuilder o) {
            if (ph >= 0 && ph < o.length() && o.charAt(ph) == '\u0000') o.replace(ph, ph + 1, Html.num(-(1 - ratio) * em) + "em");
            o.append("</span>");
            open = false;
            ph = -1;
        }
    }

    /** 쪽 보기용 한 문단의 줄 배치 */
    private static final class Line {
        final int[] st; final long[] vt, h, col, wd; final int n; final String align; final boolean just;
        Line(int n, int a) {
            this.n = n;
            st = new int[n]; vt = new long[n]; h = new long[n]; col = new long[n]; wd = new long[n];
            align = Html.alignCss(a);
            just = align.equals("justify");
        }
        boolean dropAfter(int k) {
            for (int q = k + 1; q < n; q++) if (vt[q] < vt[q - 1]) return true;
            return false;
        }

        void open(StringBuilder o, int k) {
            long hh = (k + 1 < n && vt[k + 1] > vt[k]) ? vt[k + 1] - vt[k] : h[k];
            long hp = Math.max(1, Html.px(hh));
            o.append("<div class=\"ln\" style=\"margin-left:").append(Html.px(col[k]))
                    .append("px;width:").append(Math.max(1, Html.px(wd[k])))
                    .append("px;line-height:").append(hp).append("px;min-height:").append(hp)
                    .append("px;text-align:").append(align).append(';');
            if (just && k < n - 1) o.append("text-align-last:justify;");
            o.append("\">");
        }
    }

    /** 칸 안 문단들의 줄 배치로 구한 내용 높이 + 위아래 여백 (HWPUNIT). 정보가 없으면 0 */
    private static long rowContent(Cell cell) {
        long content = -1;
        for (Rec pr : cell.paras) { long[] si = segInfo(pr); if (si != null) content = Math.max(content, si[3]); }
        return content < 0 ? 0 : content + cell.pad[2] + cell.pad[3] + 75;
    }

    /** 글자도 개체도 없는 빈 문단인지 */
    private static boolean isEmptyPara(Rec p) {
        for (Rec k : p.kids) {
            if (k.tag == T_CTRL_HEADER) return false;
            if (k.tag == T_PARA_TEXT) {
                for (int q = 0; q + 1 < k.d.length; q += 2) {
                    int ch = Bin.u16(k.d, q);
                    if (ch >= 32 && ch != ' ') return false;
                }
            }
        }
        return true;
    }

    private static String ctrlId(byte[] d) {
        int id = Bin.i32(d, 0);
        return new String(new char[]{(char) ((id >>> 24) & 0xff), (char) ((id >>> 16) & 0xff),
                (char) ((id >>> 8) & 0xff), (char) (id & 0xff)});
    }

    private void renderCtrl(Rec c, StringBuilder o) {
        if (c == null || c.d.length < 4) return;
        String id = ctrlId(c.d);
        // 쪽 보기: "글자처럼 취급"이 아닌 표·그림·글상자는 한글과 같은 위치에 띄워서 표시
        if (page && !inFloat && depth == 1 && c.d.length >= 24 && (id.equals("tbl ") || id.equals("gso "))
                && (Bin.i32(c.d, 4) & 1) == 0 && Bin.u32(c.d, 16) > 0) {
            int a = Bin.i32(c.d, 4);
            o.append(Html.floatCss(new long[]{pw, ph, ml, mr, mt, mb, mh, mf, mg}, floatOrigin(),
                    (a >> 3) & 3, (a >> 5) & 7, (a >> 8) & 3, (a >> 10) & 7,
                    Bin.i32(c.d, 8), Bin.i32(c.d, 12), Bin.u32(c.d, 16), Bin.u32(c.d, 20), paraTop, (a >> 21) & 7));
            int vRel = (a >> 3) & 3;
            long vOff = Bin.i32(c.d, 8);
            tableTopHint = -1; // 띄운 표는 나누지 않음
            inFloat = true;
            try { renderCtrlBody(c, o, id); } finally { inFloat = false; tableTopHint = -1; }
            o.append("</div>");
            return;
        }
        if (page && depth > 1 && c.d.length >= 24 && (id.equals("tbl ") || id.equals("gso "))
                && (Bin.i32(c.d, 4) & 1) == 0) {
            int a = Bin.i32(c.d, 4), wrap = (a >> 21) & 7;
            // 글 뒤로·앞으로는 항상, 어울림은 감쌀 글이 없을 때만 띄움 (자리 차지는 흐름대로)
            if (wrap == 2 || wrap == 3 || (wrap == 0 && !paraHasText)) {
                o.append(Html.cellFloatCss(Bin.i32(c.d, 12), Bin.i32(c.d, 8), Bin.u32(c.d, 16), wrap, (a >> 10) & 7, cellW));
                inFloat = true;
                try { renderCtrlBody(c, o, id); } finally { inFloat = false; }
                o.append("</div>");
                return;
            }
        }
        if (page && anchored && depth == 1 && !inFloat && dropAfter) tableTopHint = curLineVt;
        try { renderCtrlBody(c, o, id); } finally { tableTopHint = -1; }
    }

    private void renderCtrlBody(Rec c, StringBuilder o, String id) {
        switch (id) {
            case "tbl ":
                renderTable(c, o);
                break;
            case "gso ": {
                o.append("<div class=\"obj\">");
                int before = o.length();
                walkShape(c, o, c.d.length >= 24 ? Bin.u32(c.d, 16) : 0, c.d.length >= 24 ? Bin.u32(c.d, 20) : 0);
                if (o.length() == before) o.setLength(before - "<div class=\"obj\">".length());
                else o.append("</div>");
                break;
            }
            case "eqed":
                for (Rec k : c.kids) if (k.tag == T_EQEDIT) renderEquation(k, o);
                break;
            case "fn  ":
            case "en  ": {
                noteNo++;
                o.append("<sup class=\"fn\">").append(noteNo).append(")</sup>");
                StringBuilder n = new StringBuilder();
                n.append("<div class=\"note\"><b>").append(noteNo).append(")</b>");
                renderParas(c.kids, n);
                for (Rec k : c.kids) if (k.tag == T_LIST_HEADER) renderParas(k.kids, n);
                n.append("</div>");
                notes.append(n);
                break;
            }
            default:
                // 머리말/꼬리말, 쪽번호, 책갈피, 필드 등은 화면 보기에서 생략
                break;
        }
    }

    private void renderEquation(Rec k, StringBuilder o) {
        String script = Bin.wstr(k.d, 6, Bin.u16(k.d, 4)).trim();
        if (!script.isEmpty()) o.append("<span class=\"eq\">").append(Html.equation(script)).append("</span>");
    }

    private void walkShape(Rec r, StringBuilder o, long width, long height) {
        walkShape(r, o, width, height, 1, 1, true);
    }

    private void walkShape(Rec r, StringBuilder o, long width, long height, double sx, double sy, boolean top) {
        for (Rec k : r.kids) {
            if (k.tag == T_PARA_HEADER) renderPara(k, o);
            else if (k.tag == T_SHAPE_PICTURE) renderPicture(k, o, width, height);
            else if (k.tag == T_CTRL_HEADER) renderCtrl(k, o);
            else if (k.tag == T_EQEDIT) renderEquation(k, o);
            else if (k.tag == T_SHAPE_COMPONENT && k.d.length >= 40) renderComponent(k, o, width, height, sx, sy, top);
            else walkShape(k, o, width, height, sx, sy, top);
        }
    }

    /**
     * 개체 요소 하나. 묶음(그룹) 개체면 구성 요소를 그룹 안 위치에 놓고, 그룹 전체 배율을 적용한다.
     * 맨 바깥 요소는 컨트롤 ID가 두 번 기록되어 있어 필드가 4바이트 밀린다.
     */
    private void renderComponent(Rec k, StringBuilder o, long frameW, long frameH, double sx, double sy, boolean top) {
        int b = Bin.i32(k.d, 0) == Bin.i32(k.d, 4) ? 4 : 0;
        long iw = Bin.u32(k.d, b + 16), ih = Bin.u32(k.d, b + 20), cw = Bin.u32(k.d, b + 24), ch = Bin.u32(k.d, b + 28);
        boolean ok = cw > 0 && ch > 0 && cw < 2_000_000 && ch < 2_000_000;
        int flip = Bin.i32(k.d, b + 32) & 3;
        int rot = ((short) Bin.u16(k.d, b + 36)) % 360;
        long w = ok ? Math.round(cw * sx) : frameW, h = ok ? Math.round(ch * sy) : frameH;
        boolean group = false;
        for (Rec c : k.kids) if (c.tag == T_SHAPE_COMPONENT) { group = true; break; }

        boolean rotated = ok && (rot != 0 || flip != 0);
        if (rotated) {
            // 회전·뒤집기: 바깥 틀(회전 후 크기) 안에서 원래 크기로 그리고 돌림
            long fw = top && frameW > 0 ? frameW : w, fh = top && frameH > 0 ? frameH : h;
            o.append(Html.rotateOpen(fw, fh, w, h, rot, flip));
        }
        if (group && ok) {
            double gsx = sx * (iw > 0 ? (double) cw / iw : 1), gsy = sy * (ih > 0 ? (double) ch / ih : 1);
            o.append("<span style=\"display:inline-block;position:relative;vertical-align:top;width:").append(Html.px(w))
                    .append("px;height:").append(Html.px(h)).append("px\">");
            for (Rec c : k.kids) {
                if (c.tag != T_SHAPE_COMPONENT || c.d.length < 40) continue;
                int cb = Bin.i32(c.d, 0) == Bin.i32(c.d, 4) ? 4 : 0;
                long ciw = Bin.u32(c.d, cb + 16), cih = Bin.u32(c.d, cb + 20);
                double[] box = matrixBox(c, cb, ciw, cih);
                double bx, by, bw, bh;
                if (box != null) { bx = box[0]; by = box[1]; bw = box[2]; bh = box[3]; }
                else { bx = Bin.i32(c.d, cb + 4); by = Bin.i32(c.d, cb + 8); bw = Bin.u32(c.d, cb + 24); bh = Bin.u32(c.d, cb + 28); }
                o.append("<span style=\"position:absolute;left:").append(Html.px(Math.round(bx * gsx))).append("px;top:")
                        .append(Html.px(Math.round(by * gsy))).append("px\">");
                // 구성 요소의 표시 크기 = 변환 행렬로 구한 상자 크기
                double csx = bw > 0 && Bin.u32(c.d, cb + 24) > 0 ? gsx * bw / Bin.u32(c.d, cb + 24) : gsx;
                double csy = bh > 0 && Bin.u32(c.d, cb + 28) > 0 ? gsy * bh / Bin.u32(c.d, cb + 28) : gsy;
                renderComponent(c, o, 0, 0, csx, csy, false);
                o.append("</span>");
            }
            o.append("</span>");
        } else {
            walkShape(k, o, w, h, sx, sy, false);
        }
        if (rotated) o.append("</span></span>");
    }

    /**
     * 개체 요소의 변환 행렬(이동 × (크기 × 회전)…)을 합쳐 원래 크기 상자의 네 모서리를 옮긴 뒤 감싸는 상자 {x, y, w, h}.
     * 행렬 정보가 없으면 null
     */
    private static double[] matrixBox(Rec c, int b, long iw, long ih) {
        byte[] d = c.d;
        int cntPos = b + 46;
        if (d.length < cntPos + 2 + 48) return null;
        int cnt = Bin.u16(d, cntPos);
        if (cnt > 16 || d.length < cntPos + 2 + 48 + cnt * 96) return null;
        double[] m = mat(d, cntPos + 2);
        for (int i = 0; i < cnt; i++) {
            m = mul(m, mat(d, cntPos + 2 + 48 + i * 96));
            m = mul(m, mat(d, cntPos + 2 + 96 + i * 96));
        }
        double[][] pts = {{0, 0}, {iw, 0}, {0, ih}, {iw, ih}};
        double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
        for (double[] p : pts) {
            double x = m[0] * p[0] + m[1] * p[1] + m[2], y = m[3] * p[0] + m[4] * p[1] + m[5];
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x); y1 = Math.max(y1, y);
        }
        if (Double.isNaN(x0) || Double.isInfinite(x0) || x1 - x0 > 5_000_000 || y1 - y0 > 5_000_000) return null;
        return new double[]{x0, y0, x1 - x0, y1 - y0};
    }

    private static double[] mat(byte[] d, int o) {
        double[] m = new double[6];
        for (int i = 0; i < 6; i++) {
            long bits = (Bin.i32(d, o + i * 8) & 0xFFFFFFFFL) | ((long) Bin.i32(d, o + i * 8 + 4) << 32);
            m[i] = Double.longBitsToDouble(bits);
        }
        return m;
    }

    /** 2×3 아핀 행렬 곱 (x' = a·x + b·y + c, y' = d·x + e·y + f) */
    private static double[] mul(double[] p, double[] q) {
        return new double[]{
                p[0] * q[0] + p[1] * q[3], p[0] * q[1] + p[1] * q[4], p[0] * q[2] + p[1] * q[5] + p[2],
                p[3] * q[0] + p[4] * q[3], p[3] * q[1] + p[4] * q[4], p[3] * q[2] + p[4] * q[5] + p[5]};
    }

    private void renderPicture(Rec k, StringBuilder o, long width, long height) {
        int bin = k.d.length >= 73 ? Bin.u16(k.d, 71) : -1;
        String url = imageUrl(bin);
        if (url == null) {
            o.append("<span class=\"miss\">그림</span>");
            return;
        }
        byte[] d = k.d;
        Html.img(o, url, imgSize.get(bin), width, height,
                Bin.i32(d, 44), Bin.i32(d, 48), Bin.i32(d, 52), Bin.i32(d, 56), page);
    }

    private String imageUrl(int bin) {
        if (bin < 1 || bin > binNames.size()) return null;
        if (imgUrl.containsKey(bin)) return imgUrl.get(bin);
        String url = null;
        String name = binNames.get(bin - 1);
        if (name != null) {
            byte[] raw = cfb.get(name);
            if (raw != null) {
                byte[] img = raw;
                if (Html.imageMime(img) == null) {
                    try { img = Bin.inflate(raw); } catch (HwpException ignored) { img = raw; }
                }
                String mime = Html.imageMime(img);
                String fname = name.substring(name.lastIndexOf('/') + 1);
                if (mime != null) {
                    url = sink.put(fname, mime, img);
                    imgSize.put(bin, Html.imageSize(img));
                } else if (TiffToBmp.isTiff(img)) {
                    byte[] bmp = TiffToBmp.convert(img);
                    if (bmp != null) {
                        url = sink.put(fname.replaceAll("\\.[^.]*$", "") + ".bmp", "image/bmp", bmp);
                        imgSize.put(bin, Html.imageSize(bmp));
                    }
                } else if (WmfToSvg.isWmf(img)) {
                    byte[] svg = WmfToSvg.convert(img); // CAD 도면 등 벡터 그림
                    if (svg != null) url = sink.put(fname.replaceAll("\\.[^.]*$", "") + ".svg", "image/svg+xml", svg);
                }
            }
        }
        imgUrl.put(bin, url);
        return url;
    }

    private void renderTable(Rec c, StringBuilder o) {
        int cols = 1;
        long tableW = c.d.length >= 20 ? Bin.u32(c.d, 16) : 0;
        int[] defPad = {141, 141, 141, 141}; // 표 기본 안 여백(왼·오·위·아래)
        List<Cell> cells = new ArrayList<>();
        Cell cur = null;
        int seq = 0;
        boolean seenTable = false;
        int splitMode = 0;
        List<Rec> caption = new ArrayList<>();
        int capDir = 3;
        Rec capHead = null;
        for (Rec k : c.kids) {
            if (!seenTable && k.tag != T_TABLE) {
                // 표 레코드 앞의 목록 = 표 캡션
                if (k.tag == T_LIST_HEADER) { capHead = k; capDir = Bin.i32(k.d, 8) & 3; for (Rec pk : k.kids) if (pk.tag == T_PARA_HEADER) caption.add(pk); }
                else if (k.tag == T_PARA_HEADER && capHead != null) caption.add(k);
                continue;
            }
            if (k.tag == T_TABLE) {
                seenTable = true;
                splitMode = Bin.i32(k.d, 0) & 3;
                cols = Math.max(1, Bin.u16(k.d, 6));
                if (k.d.length >= 18) for (int q = 0; q < 4; q++) defPad[q] = Bin.u16(k.d, 10 + q * 2);
            } else if (k.tag == T_LIST_HEADER) {
                cur = new Cell();
                byte[] d = k.d;
                if (d.length >= 34) {
                    cur.col = Bin.u16(d, 8);
                    cur.row = Bin.u16(d, 10);
                    cur.cs = Math.max(1, Bin.u16(d, 12));
                    cur.rs = Math.max(1, Bin.u16(d, 14));
                    cur.w = Bin.u32(d, 16);
                    cur.h = Bin.u32(d, 20);
                    cur.valign = (Bin.i32(d, 4) >> 5) & 3;
                    for (int q = 0; q < 4; q++) {
                        int v = Bin.u16(d, 24 + q * 2);
                        cur.pad[q] = v == 0xFFFF ? defPad[q] : v; // 0xFFFF = 표 기본 여백 사용
                    }
                    int bf = Bin.u16(d, 32);
                    if (bf >= 1 && bf <= fills.size()) { cur.fill = fills.get(bf - 1); cur.border = fillBorders.get(bf - 1); }
                } else {
                    cur.col = seq % cols;
                    cur.row = seq / cols;
                }
                seq++;
                cells.add(cur);
                for (Rec pk : k.kids) if (pk.tag == T_PARA_HEADER) cur.paras.add(pk);
            } else if (k.tag == T_PARA_HEADER && cur != null) {
                cur.paras.add(k);
            }
        }
        if (cells.isEmpty()) return;
        cells.sort(Comparator.comparingInt((Cell x) -> x.row).thenComparingInt(x -> x.col));

        StringBuilder cap = new StringBuilder();
        for (Rec pr : caption) renderPara(pr, cap);
        boolean capTop = capDir == 2;
        if (cap.length() > 0 && capTop) o.append("<div class=\"cap\">").append(cap).append("</div>");
        StringBuilder head = new StringBuilder();
        head.append("<div class=\"tw\" data-h=\"").append(c.d.length >= 24 ? Html.px(Bin.u32(c.d, 20)) : 0).append("\"><table");
        if (page && c.d.length >= 20 && Bin.u32(c.d, 16) > 0) head.append(" style=\"width:").append(Html.px(Bin.u32(c.d, 16))).append("px\"");
        head.append('>');
        if (page) {
            List<long[]> spec = new ArrayList<>();
            int maxCol = cols;
            for (Cell x : cells) { spec.add(new long[]{x.col, x.cs, x.w}); maxCol = Math.max(maxCol, x.col + x.cs); }
            Html.colgroup(head, Html.columnWidths(maxCol, spec, tableW));
        }

        // 쪽 나눔: 저장된 줄 높이로 남은 공간에 들어가는 줄까지 이 쪽에, 나머지는 다음 쪽(들)로
        int nRows = 0;
        for (Cell x : cells) nRows = Math.max(nRows, x.row + x.rs);
        List<int[]> parts = new ArrayList<>();
        long top = tableTopHint;
        tableTopHint = -1;
        long bodyH = ph - mt - mb - mh - mf;
        if (page && anchored && splitMode != 0 && top >= 0 && depth <= 1 && nRows > 1 && bodyH > 0) {
            long[] rowH = new long[nRows];
            for (Cell x : cells) if (x.rs == 1) rowH[x.row] = Math.max(rowH[x.row], Math.max(x.h, rowContent(x)));
            for (Cell x : cells) {
                if (x.rs <= 1) continue;
                long sum = 0;
                for (int r = x.row; r < x.row + x.rs && r < nRows; r++) sum += rowH[r];
                long need = Math.max(x.h, rowContent(x));
                if (need > sum) rowH[Math.min(nRows, x.row + x.rs) - 1] += need - sum;
            }
            long avail = bodyH - top, acc = 0;
            int start = 0;
            for (int r = 0; r < nRows; r++) {
                if (acc + rowH[r] > avail + 150 && r > start) {
                    int cut = r;
                    for (Cell x : cells) if (x.row < cut && x.row + x.rs > cut && x.row > start) cut = Math.min(cut, x.row);
                    parts.add(new int[]{start, cut});
                    start = cut;
                    acc = 0;
                    for (int q = cut; q < r; q++) acc += rowH[q];
                    avail = bodyH;
                }
                acc += rowH[r];
            }
            parts.add(new int[]{start, nRows});
        } else {
            parts.add(new int[]{0, nRows});
        }

        for (int pi = 0; pi < parts.size(); pi++) {
            StringBuilder t = pi == 0 ? o : new StringBuilder();
            t.append(head);
            emitRows(t, cells, parts.get(pi)[0], parts.get(pi)[1]);
            t.append("</table></div>");
            if (pi == parts.size() - 1 && cap.length() > 0 && !capTop) t.append("<div class=\"cap\">").append(cap).append("</div>");
            if (pi > 0) pendingParts.add(t.toString());
        }
    }

    /** 표의 [from, to) 줄만 출력. 범위 밖으로 이어지는 세로 병합은 범위 끝에서 자른다 */
    private void emitRows(StringBuilder o, List<Cell> cells, int from, int to) {
        int row = from - 1;
        boolean open = false;
        for (Cell cell : cells) {
            if (cell.row < from || cell.row >= to) continue;
            if (cell.row != row) {
                if (open) o.append("</tr>");
                for (int r = row + 1; r < cell.row; r++) o.append("<tr></tr>");
                o.append("<tr>");
                open = true;
                row = cell.row;
            }
            int rs = Math.min(cell.rs, to - cell.row);
            o.append("<td");
            if (cell.cs > 1) o.append(" colspan=\"").append(cell.cs).append('"');
            if (rs > 1) o.append(" rowspan=\"").append(rs).append('"');
            StringBuilder st = new StringBuilder();
            if (page) {
                if (cell.w > 0) st.append("width:").append(Html.px(cell.w)).append("px;");
                if (cell.h > 0) st.append("height:").append(Html.num(Math.max(cell.h, rowContent(cell)) / 75.0)).append("px;");
                st.append("padding:").append(Html.px(cell.pad[2])).append("px ").append(Html.px(cell.pad[1])).append("px ")
                        .append(Html.px(cell.pad[3])).append("px ").append(Html.px(cell.pad[0])).append("px;");
                st.append("vertical-align:").append(cell.valign == 1 ? "middle" : cell.valign == 2 ? "bottom" : "top").append(';');
            } else if (cell.w > 0) st.append("min-width:").append(Math.min(Html.px(cell.w), 700) / 2).append("px;")
                    .append("width:").append(Html.px(cell.w)).append("px;");
            if (cell.fill != -1 && (cell.fill & 0xFFFFFF) != 0xFFFFFF) st.append("background:").append(Html.colorRef(cell.fill)).append(';');
            st.append(cell.border != null ? cell.border : "border:1px solid #000;");
            if (st.length() > 0) o.append(" style=\"").append(st).append('"');
            o.append('>');
            long savedCellW = cellW;
            cellW = Math.max(0, cell.w - cell.pad[0] - cell.pad[1]);
            // 칸 높이: 저장된 값은 '최소 높이'. 줄 배치 정보로 내용 높이를 구해 더 큰 쪽으로 고정
            long content = -1;
            boolean allEmpty = true;
            for (Rec pr : cell.paras) {
                long[] si = segInfo(pr);
                if (si != null) content = Math.max(content, si[3]); // 마지막 줄 아래 끝(줄 간격 제외)
                if (!isEmptyPara(pr)) allEmpty = false;
            }
            boolean allSeg = !cell.paras.isEmpty();
            for (Rec pr : cell.paras) if (segInfo(pr) == null) { allSeg = false; break; }
            if (page && cell.h > 0 && (content >= 0 || allEmpty)) {
                double inner = Math.max(0, cell.h / 75.0 - Html.px(cell.pad[2]) - Html.px(cell.pad[3]) - 1);
                if (content >= 0) inner = Math.max(inner, content / 75.0);
                if (allSeg) {
                    // 칸 안 문단도 저장된 세로 위치에 고정 (띄운 개체가 흐름에서 빠져도 위치가 흔들리지 않음)
                    double off = Math.max(0, cell.valign == 1 ? (inner - content / 75.0) / 2 : cell.valign == 2 ? inner - content / 75.0 : 0);
                    o.append("<div class=\"cb\" style=\"height:").append(Html.num(inner)).append("px;display:block;position:relative\">");
                    for (Rec pr : cell.paras) {
                        o.append("<div class=\"cp\" style=\"top:").append(Html.num(off + segInfo(pr)[0] / 75.0)).append("px\">");
                        renderPara(pr, o);
                        o.append("</div>");
                    }
                    o.append("</div>");
                } else {
                    o.append("<div class=\"cb\" style=\"height:").append(Html.num(inner)).append("px;justify-content:")
                            .append(cell.valign == 1 ? "center" : cell.valign == 2 ? "flex-end" : "flex-start").append("\">");
                    for (Rec pr : cell.paras) renderPara(pr, o);
                    o.append("</div>");
                }
            } else {
                for (Rec pr : cell.paras) renderPara(pr, o);
            }
            cellW = savedCellW;
            o.append("</td>");
        }
        if (open) o.append("</tr>");
    }

}
