package kr.hwpviewer.parser;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/**
 * Windows Metafile(WMF) → SVG 변환.
 * CAD에서 내보낸 도면처럼 한글 문서에 자주 들어가는 벡터 그림을 웹뷰에서 볼 수 있게 한다.
 * 선·다각형·사각형·타원·호·글자·비트맵 등 주요 레코드를 지원한다.
 */
final class WmfToSvg {
    private WmfToSvg() {}

    static boolean isWmf(byte[] d) {
        if (d == null || d.length < 18) return false;
        if (Bin.i32(d, 0) == 0x9AC6CDD7) return true;
        int t = Bin.u16(d, 0), hs = Bin.u16(d, 2), v = Bin.u16(d, 4);
        return (t == 1 || t == 2) && hs == 9 && (v == 0x300 || v == 0x100);
    }

    // ── 그리기 상태 ──
    private static final class Pen { int color, width, style; }
    private static final class Brush { int color, style; }
    private static final class Font { int height, weight, esc; boolean italic, underline; String face = ""; int charset; }

    private static final class DC implements Cloneable {
        Pen pen = new Pen(); Brush brush = new Brush(); Font font = new Font();
        int textColor = 0, textAlign = 0, fillMode = 1;
        double orgX, orgY, extX = 1, extY = 1;
        int curX, curY;
        DC copy() {
            try { return (DC) clone(); } catch (CloneNotSupportedException e) { return this; }
        }
    }

    private byte[] d;
    private DC dc = new DC();
    private final Deque<DC> stack = new ArrayDeque<>();
    private Object[] objs = new Object[0];
    private double bx0, by0, bw = 1, bh = 1; // 출력 좌표계(기준 상자)
    private boolean windowSet, baseFixed;
    private final StringBuilder svg = new StringBuilder(64 * 1024);
    private Charset textCharset;

    /** 변환 실패 시 null */
    static byte[] convert(byte[] data) {
        try {
            return new WmfToSvg().run(data);
        } catch (Throwable t) {
            return null;
        }
    }

    private byte[] run(byte[] data) {
        d = data;
        int p = 0;
        boolean placeable = Bin.i32(d, 0) == 0x9AC6CDD7;
        if (placeable) {
            short l = (short) Bin.u16(d, 6), t = (short) Bin.u16(d, 8), r = (short) Bin.u16(d, 10), b = (short) Bin.u16(d, 12);
            bx0 = l; by0 = t; bw = r - l; bh = b - t;
            if (bw == 0) bw = 1;
            if (bh == 0) bh = 1;
            dc.orgX = l; dc.orgY = t; dc.extX = bw; dc.extY = bh;
            baseFixed = true;
            p = 22;
        }
        int headerWords = Bin.u16(d, p + 2);
        int nObj = Bin.u16(d, p + 10);
        objs = new Object[Math.max(nObj, 1) + 8];
        p += headerWords * 2;

        try { textCharset = Charset.forName("x-windows-949"); } catch (Exception e) {
            try { textCharset = Charset.forName("EUC-KR"); } catch (Exception e2) { textCharset = StandardCharsets.ISO_8859_1; }
        }

        int guard = 0;
        while (p + 6 <= d.length && guard++ < 2_000_000) {
            long size = Bin.u32(d, p) * 2L;
            int fn = Bin.u16(d, p + 4);
            if (size < 6 || p + size > d.length) break;
            if (fn == 0) break;
            record(fn, p + 6, (int) size - 6);
            p += size;
        }
        if (!placeable && !windowSet) return null;
        base();
        // viewBox는 양수 크기여야 함: 뒤집힌 창이면 시작점을 옮김
        double vx = bw < 0 ? bx0 + bw : bx0, vy = bh < 0 ? by0 + bh : by0;
        bx0 = vx; by0 = vy;
        String head = String.format(Locale.US,
                "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"%s %s %s %s\" preserveAspectRatio=\"none\" width=\"%s\" height=\"%s\">",
                n(bx0), n(by0), n(Math.abs(bw)), n(Math.abs(bh)), n(Math.abs(bw)), n(Math.abs(bh)));
        return (head + svg + "</svg>").getBytes(StandardCharsets.UTF_8);
    }

    // ── 좌표 변환: 현재 창(window) 좌표 → 기준 상자 ──
    /** 출력 기준 상자: 고정 크기 헤더가 없으면 첫 그리기 시점의 창(window)으로 정함 */
    private void base() {
        if (baseFixed) return;
        baseFixed = true;
        bx0 = dc.orgX; by0 = dc.orgY; bw = dc.extX; bh = dc.extY;
    }

    private double X(double x) { base(); return bx0 + (x - dc.orgX) / dc.extX * bw; }
    private double Y(double y) { base(); return by0 + (y - dc.orgY) / dc.extY * bh; }
    private double sx() { return Math.abs(bw / dc.extX); }
    private double sy() { return Math.abs(bh / dc.extY); }

    private static String n(double v) {
        if (Math.abs(v - Math.round(v)) < 0.005) return Long.toString(Math.round(v));
        return String.format(Locale.US, "%.2f", v);
    }

    private short s(int o) { return (short) Bin.u16(d, o); }

    private static String color(int c) { return Html.colorRef(c); }

    private String strokeAttr() {
        Pen pen = dc.pen;
        if (pen.style == 5) return " stroke=\"none\"";
        double w = pen.width * sx();
        StringBuilder a = new StringBuilder(" stroke=\"").append(color(pen.color)).append('"');
        if (w <= 0.0001 || pen.width <= 1) a.append(" stroke-width=\"1\" vector-effect=\"non-scaling-stroke\"");
        else a.append(" stroke-width=\"").append(n(w)).append('"');
        int st = pen.style & 0xF;
        if (st == 1) a.append(" stroke-dasharray=\"6 3\"");
        else if (st == 2) a.append(" stroke-dasharray=\"1.5 2\"");
        else if (st == 3) a.append(" stroke-dasharray=\"6 2 1.5 2\"");
        else if (st == 4) a.append(" stroke-dasharray=\"6 2 1.5 2 1.5 2\"");
        return a.toString();
    }

    private String fillAttr() {
        Brush b = dc.brush;
        if (b.style == 1) return " fill=\"none\"";
        String rule = dc.fillMode == 2 ? "nonzero" : "evenodd";
        if (b.style == 2) return " fill=\"" + color(b.color) + "\" fill-opacity=\"0.35\" fill-rule=\"" + rule + "\"";
        return " fill=\"" + color(b.color) + "\" fill-rule=\"" + rule + "\"";
    }

    private void addObj(Object o) {
        for (int i = 0; i < objs.length; i++) if (objs[i] == null) { objs[i] = o; return; }
        Object[] n = new Object[objs.length * 2];
        System.arraycopy(objs, 0, n, 0, objs.length);
        n[objs.length] = o;
        objs = n;
    }

    private void record(int fn, int q, int len) {
        switch (fn) {
            case 0x020B: dc.orgY = s(q); dc.orgX = s(q + 2); initWindow(); break;          // SETWINDOWORG
            case 0x020C: {                                                                   // SETWINDOWEXT
                dc.extY = s(q); dc.extX = s(q + 2);
                if (dc.extX == 0) dc.extX = 1;
                if (dc.extY == 0) dc.extY = 1;
                initWindow();
                break;
            }
            case 0x0106: dc.fillMode = Bin.u16(d, q); break;                                 // SETPOLYFILLMODE
            case 0x0209: dc.textColor = Bin.i32(d, q); break;                                // SETTEXTCOLOR
            case 0x012E: dc.textAlign = Bin.u16(d, q); break;                                // SETTEXTALIGN
            case 0x001E: stack.push(dc.copy()); break;                                       // SAVEDC
            case 0x0127: if (!stack.isEmpty()) { DC old = stack.pop(); restore(old); } break; // RESTOREDC
            case 0x02FA: {                                                                   // CREATEPENINDIRECT
                Pen pen = new Pen();
                pen.style = Bin.u16(d, q); pen.width = s(q + 2); pen.color = Bin.i32(d, q + 6);
                addObj(pen);
                break;
            }
            case 0x02FC: {                                                                   // CREATEBRUSHINDIRECT
                Brush b = new Brush();
                b.style = Bin.u16(d, q); b.color = Bin.i32(d, q + 2);
                addObj(b);
                break;
            }
            case 0x02FB: {                                                                   // CREATEFONTINDIRECT
                Font f = new Font();
                f.height = s(q); f.esc = s(q + 4); f.weight = s(q + 8);
                f.italic = Bin.u8(d, q + 10) != 0; f.underline = Bin.u8(d, q + 11) != 0;
                f.charset = Bin.u8(d, q + 13);
                int e = q + 18;
                while (e < q + len && e < q + 18 + 32 && d[e] != 0) e++;
                f.face = new String(d, q + 18, e - q - 18, textCharset).trim();
                addObj(f);
                break;
            }
            case 0x00F7: case 0x06FF: case 0x01F9: case 0x0142:                              // 팔레트·영역·패턴 브러시
                if (fn == 0x0142 || fn == 0x01F9) { Brush b = new Brush(); b.style = 0; b.color = 0x808080; addObj(b); }
                else addObj(new Object());
                break;
            case 0x012D: {                                                                   // SELECTOBJECT
                int i = Bin.u16(d, q);
                Object o = i < objs.length ? objs[i] : null;
                if (o instanceof Pen) dc.pen = (Pen) o;
                else if (o instanceof Brush) dc.brush = (Brush) o;
                else if (o instanceof Font) dc.font = (Font) o;
                break;
            }
            case 0x01F0: { int i = Bin.u16(d, q); if (i < objs.length) objs[i] = null; break; } // DELETEOBJECT
            case 0x0214: dc.curY = s(q); dc.curX = s(q + 2); break;                          // MOVETO
            case 0x0213: {                                                                   // LINETO
                int y = s(q), x = s(q + 2);
                svg.append("<line x1=\"").append(n(X(dc.curX))).append("\" y1=\"").append(n(Y(dc.curY)))
                        .append("\" x2=\"").append(n(X(x))).append("\" y2=\"").append(n(Y(y))).append('"')
                        .append(strokeAttr()).append(" stroke-linecap=\"round\"/>");
                dc.curX = x; dc.curY = y;
                break;
            }
            case 0x0325: case 0x0324: {                                                      // POLYLINE / POLYGON
                int cnt = Bin.u16(d, q);
                svg.append(fn == 0x0325 ? "<polyline" : "<polygon").append(" points=\"");
                for (int i = 0; i < cnt && q + 2 + i * 4 + 4 <= q + len; i++) {
                    svg.append(n(X(s(q + 2 + i * 4)))).append(',').append(n(Y(s(q + 4 + i * 4)))).append(' ');
                }
                svg.append('"').append(fn == 0x0325 ? " fill=\"none\"" : fillAttr()).append(strokeAttr())
                        .append(" stroke-linejoin=\"round\"/>");
                break;
            }
            case 0x0538: {                                                                   // POLYPOLYGON
                int np = Bin.u16(d, q);
                int pp = q + 2 + np * 2;
                StringBuilder path = new StringBuilder();
                for (int k = 0; k < np; k++) {
                    int cnt = Bin.u16(d, q + 2 + k * 2);
                    for (int i = 0; i < cnt && pp + 4 <= q + len; i++, pp += 4) {
                        path.append(i == 0 ? 'M' : 'L').append(n(X(s(pp)))).append(',').append(n(Y(s(pp + 2))));
                    }
                    path.append('Z');
                }
                svg.append("<path d=\"").append(path).append('"').append(fillAttr()).append(strokeAttr()).append("/>");
                break;
            }
            case 0x041B: case 0x061C: {                                                      // RECTANGLE / ROUNDRECT
                int o = fn == 0x061C ? 4 : 0;
                double b = Y(s(q + o)), r = X(s(q + o + 2)), t = Y(s(q + o + 4)), l = X(s(q + o + 6));
                svg.append("<rect x=\"").append(n(Math.min(l, r))).append("\" y=\"").append(n(Math.min(t, b)))
                        .append("\" width=\"").append(n(Math.abs(r - l))).append("\" height=\"").append(n(Math.abs(b - t))).append('"');
                if (fn == 0x061C) svg.append(" rx=\"").append(n(Math.abs(s(q + 2)) * sx() / 2)).append("\" ry=\"").append(n(Math.abs(s(q)) * sy() / 2)).append('"');
                svg.append(fillAttr()).append(strokeAttr()).append("/>");
                break;
            }
            case 0x0418: {                                                                   // ELLIPSE
                double b = Y(s(q)), r = X(s(q + 2)), t = Y(s(q + 4)), l = X(s(q + 6));
                svg.append("<ellipse cx=\"").append(n((l + r) / 2)).append("\" cy=\"").append(n((t + b) / 2))
                        .append("\" rx=\"").append(n(Math.abs(r - l) / 2)).append("\" ry=\"").append(n(Math.abs(b - t) / 2)).append('"')
                        .append(fillAttr()).append(strokeAttr()).append("/>");
                break;
            }
            case 0x0817: case 0x081A: case 0x0830: arc(fn, q); break;                        // ARC / PIE / CHORD
            case 0x0521: {                                                                   // TEXTOUT
                int cnt = Bin.u16(d, q);
                int sl = (cnt + 1) & ~1;
                int y = s(q + 2 + sl), x = s(q + 4 + sl);
                text(x, y, q + 2, cnt);
                break;
            }
            case 0x0A32: {                                                                   // EXTTEXTOUT
                int y = s(q), x = s(q + 2), cnt = Bin.u16(d, q + 4), opt = Bin.u16(d, q + 6);
                int sp = q + 8 + ((opt & 0x6) != 0 ? 8 : 0);
                text(x, y, sp, Math.min(cnt, Math.max(0, q + len - sp)));
                break;
            }
            case 0x0F43: dib(q + 22, len - 22, s(q + 14), s(q + 16), s(q + 18), s(q + 20)); break; // STRETCHDIB
            case 0x0B41: dib(q + 20, len - 20, s(q + 12), s(q + 14), s(q + 16), s(q + 18)); break; // DIBSTRETCHBLT
            case 0x0940: dib(q + 16, len - 16, s(q + 8), s(q + 10), s(q + 12), s(q + 14)); break;  // DIBBITBLT
            default:
                break;
        }
    }

    private void initWindow() { windowSet = true; }

    private void restore(DC old) {
        dc = old;
    }

    private void arc(int fn, int q) {
        double ye = s(q), xe = s(q + 2), ys = s(q + 4), xs = s(q + 6);
        double b = s(q + 8), r = s(q + 10), t = s(q + 12), l = s(q + 14);
        double cx = (l + r) / 2, cy = (t + b) / 2, rx = Math.abs(r - l) / 2, ry = Math.abs(b - t) / 2;
        if (rx <= 0 || ry <= 0) return;
        double a1 = Math.atan2(-(ys - cy) / ry, (xs - cx) / rx), a2 = Math.atan2(-(ye - cy) / ry, (xe - cx) / rx);
        double sx0 = cx + rx * Math.cos(a1), sy0 = cy - ry * Math.sin(a1);
        double ex0 = cx + rx * Math.cos(a2), ey0 = cy - ry * Math.sin(a2);
        double sweepAng = a2 - a1;
        while (sweepAng <= 0) sweepAng += Math.PI * 2;
        int large = sweepAng > Math.PI ? 1 : 0;
        boolean flipped = (dc.extX * bw < 0) != (dc.extY * bh < 0);
        int sweep = flipped ? 1 : 0;
        StringBuilder p = new StringBuilder();
        if (fn == 0x081A) p.append('M').append(n(X(cx))).append(',').append(n(Y(cy))).append('L');
        else p.append('M');
        p.append(n(X(sx0))).append(',').append(n(Y(sy0)))
                .append('A').append(n(rx * sx())).append(',').append(n(ry * sy())).append(" 0 ").append(large).append(',').append(sweep)
                .append(' ').append(n(X(ex0))).append(',').append(n(Y(ey0)));
        if (fn != 0x0817) p.append('Z');
        svg.append("<path d=\"").append(p).append('"').append(fn == 0x0817 ? " fill=\"none\"" : fillAttr()).append(strokeAttr()).append("/>");
    }

    private void text(int x, int y, int sp, int cnt) {
        if (cnt <= 0 || sp + cnt > d.length) return;
        String str = new String(d, sp, cnt, dc.font.charset == 0 || dc.font.charset == 1 ? textCharset : textCharset);
        str = str.replace("\u0000", "");
        if (str.trim().isEmpty()) return;
        Font f = dc.font;
        double fs = Math.abs(f.height) * sy() * (f.height > 0 ? 0.87 : 1.0);
        if (fs <= 0) fs = 12 * sy();
        double tx = X(x), ty = Y(y);
        int ta = dc.textAlign;
        String anchor = (ta & 6) == 6 ? "middle" : (ta & 2) != 0 ? "end" : "start";
        String base = (ta & 24) == 24 ? "alphabetic" : (ta & 8) != 0 ? "text-after-edge" : "text-before-edge";
        svg.append("<text x=\"").append(n(tx)).append("\" y=\"").append(n(ty)).append("\" font-size=\"").append(n(fs))
                .append("\" fill=\"").append(color(dc.textColor)).append("\" text-anchor=\"").append(anchor)
                .append("\" dominant-baseline=\"").append(base).append('"')
                .append(" font-family=\"").append(Html.esc(f.face.isEmpty() ? "sans-serif" : f.face)).append(", sans-serif\"");
        if (f.weight >= 600) svg.append(" font-weight=\"bold\"");
        if (f.italic) svg.append(" font-style=\"italic\"");
        if (f.underline) svg.append(" text-decoration=\"underline\"");
        if (f.esc != 0) svg.append(" transform=\"rotate(").append(n(-f.esc / 10.0 * (dc.extY * bh < 0 ? -1 : 1))).append(' ').append(n(tx)).append(' ').append(n(ty)).append(")\"");
        svg.append(" xml:space=\"preserve\">").append(Html.esc(str)).append("</text>");
    }

    /** DIB(장치 독립 비트맵) → BMP 파일로 감싸 data URI 그림으로 삽입 */
    private void dib(int p, int len, int dh, int dw, int dy, int dx) {
        if (len < 40 || p + len > d.length) return;
        int hs = Bin.i32(d, p);
        if (hs < 12 || hs > len) return;
        int bits = Bin.u16(d, p + 14), used = hs >= 40 ? Bin.i32(d, p + 32) : 0;
        int comp = hs >= 40 ? Bin.i32(d, p + 16) : 0;
        int pal = bits <= 8 ? (used > 0 ? used : 1 << bits) * 4 : (comp == 3 ? 12 : 0);
        byte[] bmp = new byte[14 + len];
        bmp[0] = 'B'; bmp[1] = 'M';
        put32(bmp, 2, bmp.length);
        put32(bmp, 10, 14 + hs + pal);
        System.arraycopy(d, p, bmp, 14, len);
        double x1 = X(dx), y1 = Y(dy), x2 = X(dx + dw), y2 = Y(dy + dh);
        svg.append("<image x=\"").append(n(Math.min(x1, x2))).append("\" y=\"").append(n(Math.min(y1, y2)))
                .append("\" width=\"").append(n(Math.abs(x2 - x1))).append("\" height=\"").append(n(Math.abs(y2 - y1)))
                .append("\" preserveAspectRatio=\"none\" xlink:href=\"data:image/bmp;base64,")
                .append(Html.base64(bmp)).append("\"/>");
    }

    private static void put32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }
}
