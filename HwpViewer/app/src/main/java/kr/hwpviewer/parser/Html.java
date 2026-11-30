package kr.hwpviewer.parser;

import java.util.List;
import java.util.Locale;

/** HTML 출력 공통 유틸 */
final class Html {
    private Html() {}

    static void esc(StringBuilder sb, char c) {
        switch (c) {
            case '<': sb.append("&lt;"); break;
            case '>': sb.append("&gt;"); break;
            case '&': sb.append("&amp;"); break;
            case '"': sb.append("&quot;"); break;
            default: sb.append(c);
        }
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) esc(sb, s.charAt(i));
        return sb.toString();
    }

    /** HWP COLORREF(0x00BBGGRR) → #RRGGBB */
    static String colorRef(int c) {
        int r = c & 0xff, g = (c >> 8) & 0xff, b = (c >> 16) & 0xff;
        return String.format(Locale.US, "#%02x%02x%02x", r, g, b);
    }

    /** HWPUNIT(1/7200 inch) → CSS px(1/96 inch) */
    static long px(long hwpUnit) { return Math.round(hwpUnit / 75.0); }

    static String num(double v) {
        if (Math.abs(v - Math.round(v)) < 0.001) return Long.toString(Math.round(v));
        return String.format(Locale.US, "%.2f", v);
    }

    static boolean isSerif(String face) {
        if (face == null) return false;
        String f = face.toLowerCase(Locale.ROOT);
        return f.contains("바탕") || f.contains("명조") || f.contains("batang") || f.contains("myeongjo")
                || f.contains("serif") && !f.contains("sans") || f.contains("궁서") || f.contains("times");
    }

    static String alignCss(int a) {
        switch (a) {
            case 1: return "left";
            case 2: return "right";
            case 3: return "center";
            default: return "justify";
        }
    }

    /** 파일 앞부분으로 이미지 형식 판별. 웹뷰가 표시할 수 없는 형식이면 null */
    static String imageMime(byte[] d) {
        if (d == null || d.length < 12) return null;
        int a = d[0] & 0xff, b = d[1] & 0xff, c = d[2] & 0xff, e = d[3] & 0xff;
        if (a == 0xFF && b == 0xD8 && c == 0xFF) return "image/jpeg";
        if (a == 0x89 && b == 'P' && c == 'N' && e == 'G') return "image/png";
        if (a == 'G' && b == 'I' && c == 'F') return "image/gif";
        if (a == 'B' && b == 'M') return "image/bmp";
        if (a == 'R' && b == 'I' && c == 'F' && e == 'F' && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') return "image/webp";
        return null;
    }

    /**
     * 쪽 위 고정 위치 개체(글자처럼 취급 아님)의 절대 위치 CSS. 좌표는 모두 HWPUNIT.
     * vRel: 0 종이, 1 쪽, 2 문단 / hRel: 0 종이, 1 쪽, 2 단, 3 문단
     * align: 0 위·왼쪽, 1 가운데, 2 아래·오른쪽 / wrap: 0 어울림, 1 자리 차지, 2 글 뒤로, 3 글 앞으로
     */
    static String floatCss(long[] g, long[] origin, int vRel, int vAlign, int hRel, int hAlign,
                           long vOff, long hOff, long w, long h, long paraTop, int wrap) {
        long pw = g[0], ph = g[1], ml = g[2], mr = g[3], mt = g[4], mb = g[5], mh = g[6], mf = g[7], mg = g[8];
        long x0, xw, y0, yh;
        if (hRel == 0) { x0 = 0; xw = pw; } else { x0 = ml + mg; xw = pw - ml - mr - mg; }
        if (vRel == 0) { y0 = 0; yh = ph; }
        else if (vRel == 1) { y0 = mt + mh; yh = ph - mt - mb - mh - mf; }
        else { y0 = mt + mh + paraTop; yh = 0; }
        long x = hAlign == 1 ? x0 + (xw - w) / 2 + hOff : hAlign == 2 ? x0 + xw - w - hOff : x0 + hOff;
        long y = (vAlign == 1 && yh > 0) ? y0 + (yh - h) / 2 + vOff : (vAlign == 2 && yh > 0) ? y0 + yh - h - vOff : y0 + vOff;
        x -= origin[0];
        y -= origin[1];
        return "<div class=\"fl\" style=\"left:" + px(x) + "px;top:" + px(y) + "px;width:" + px(w) + "px;z-index:"
                + (wrap == 2 ? -1 : wrap == 3 ? 3 : 1) + "\">";
    }

    /** 표 칸 안에서 띄운 개체: 칸 기준 위치(가운데·오른쪽 정렬 포함)에 겹쳐 놓음. cellW: 칸 안쪽 폭(HWPUNIT, 모르면 0) */
    static String cellFloatCss(long hOff, long vOff, long w, int wrap, int hAlign, long cellW) {
        long x = hOff;
        if (cellW > 0 && hAlign == 1) x = (cellW - w) / 2 + hOff;
        else if (cellW > 0 && hAlign == 2) x = cellW - w - hOff;
        return "<div class=\"fl\" style=\"left:" + px(x) + "px;top:" + px(vOff) + "px;width:" + px(w) + "px;z-index:"
                + (wrap == 2 ? 0 : 3) + "\">";
    }

    /** 표 칸 너비 계산: 한 칸짜리 셀 → 확정, 병합 셀로 나머지 추정 */
    static long[] columnWidths(int cols, List<long[]> cells, long tableW) {
        // cells: {col, colspan, width}
        long[] cw = new long[cols];
        for (long[] c : cells) if (c[1] == 1 && c[0] < cols && c[2] > 0) cw[(int) c[0]] = Math.max(cw[(int) c[0]], c[2]);
        // 병합 셀: 모르는 칸이 하나면 정확히, 여럿이면 남는 폭을 고르게 나눔
        for (int pass = 0; pass < 2; pass++) {
            for (long[] c : cells) {
                int a = (int) c[0], n = (int) c[1];
                if (n <= 1 || a + n > cols || c[2] <= 0) continue;
                long known = 0; int cnt = 0;
                for (int i = a; i < a + n; i++) { if (cw[i] > 0) known += cw[i]; else cnt++; }
                if (cnt == 0 || c[2] <= known) continue;
                if (cnt == 1 || pass == 1) {
                    long each = (c[2] - known) / cnt;
                    for (int i = a; i < a + n; i++) if (cw[i] <= 0) cw[i] = each;
                }
            }
        }
        long known = 0; int unk = 0, kn = 0;
        for (long v : cw) { if (v > 0) { known += v; kn++; } else unk++; }
        if (unk > 0) {
            long rest = tableW > known ? (tableW - known) / unk : (kn > 0 ? known / kn : 7200);
            for (int i = 0; i < cols; i++) if (cw[i] <= 0) cw[i] = Math.max(rest, 1500);
        }
        return cw;
    }

    static void colgroup(StringBuilder o, long[] cw) {
        o.append("<colgroup>");
        for (long v : cw) o.append("<col style=\"width:").append(px(v)).append("px\">");
        o.append("</colgroup>");
    }

    /** 이미지 픽셀 크기 {가로, 세로}. 알 수 없으면 null */
    static int[] imageSize(byte[] d) {
        String m = imageMime(d);
        if (m == null) return null;
        try {
            switch (m) {
                case "image/png":
                    return new int[]{be32(d, 16), be32(d, 20)};
                case "image/gif":
                    return new int[]{Bin.u16(d, 6), Bin.u16(d, 8)};
                case "image/bmp":
                    return new int[]{Bin.i32(d, 18), Math.abs(Bin.i32(d, 22))};
                case "image/jpeg": {
                    int p = 2;
                    while (p + 9 < d.length) {
                        if ((d[p] & 0xff) != 0xFF) { p++; continue; }
                        int mk = d[p + 1] & 0xff;
                        if (mk == 0xD8 || mk == 0x01 || (mk >= 0xD0 && mk <= 0xD7) || mk == 0xFF) { p += mk == 0xFF ? 1 : 2; continue; }
                        int len = ((d[p + 2] & 0xff) << 8) | (d[p + 3] & 0xff);
                        if (mk >= 0xC0 && mk <= 0xCF && mk != 0xC4 && mk != 0xC8 && mk != 0xCC) {
                            int h = ((d[p + 5] & 0xff) << 8) | (d[p + 6] & 0xff);
                            int w = ((d[p + 7] & 0xff) << 8) | (d[p + 8] & 0xff);
                            return new int[]{w, h};
                        }
                        p += 2 + len;
                    }
                    return null;
                }
                default:
                    return null;
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static int be32(byte[] d, int o) {
        return ((d[o] & 0xff) << 24) | ((d[o + 1] & 0xff) << 16) | ((d[o + 2] & 0xff) << 8) | (d[o + 3] & 0xff);
    }

    /**
     * 그림 출력. 자르기(crop)가 있으면 보이는 부분만 표시.
     * crop 좌표 단위는 이미지 픽셀×75(=HWPUNIT, 96dpi 기준), w·h는 표시 크기(HWPUNIT).
     */
    static void img(StringBuilder o, String url, int[] size, long w, long h,
                    long cl, long ct, long cr, long cb, boolean page) {
        boolean crop = false;
        double x0 = 0, y0 = 0, cw = 0, ch = 0;
        if (size != null && size[0] > 0 && size[1] > 0 && cr > cl && cb > ct) {
            double iw = size[0], ih = size[1];
            x0 = Math.max(0, cl / 75.0); y0 = Math.max(0, ct / 75.0);
            double x1 = Math.min(iw, cr / 75.0), y1 = Math.min(ih, cb / 75.0);
            cw = x1 - x0; ch = y1 - y0;
            crop = cw > 1 && ch > 1 && (x0 > 1 || y0 > 1 || x1 < iw - 1 || y1 < ih - 1);
            if (crop && w <= 0) { w = Math.round(cw * 75); h = Math.round(ch * 75); }
        }
        if (!crop) {
            o.append("<img src=\"").append(esc(url)).append('"');
            if (w > 0) o.append(" style=\"width:").append(px(w)).append("px").append(page && h > 0 ? ";height:" + px(h) + "px" : "").append('"');
            o.append(" alt=\"\">");
            return;
        }
        if (h <= 0) h = Math.round(w * ch / cw);
        o.append("<span style=\"display:inline-block;position:relative;overflow:hidden;vertical-align:top;width:")
                .append(px(w)).append("px;").append(page ? "height:" + px(h) + "px" : "max-width:100%;aspect-ratio:" + w + "/" + h)
                .append("\"><img src=\"").append(esc(url)).append("\" alt=\"\" style=\"position:absolute;max-width:none;")
                .append("width:").append(num(size[0] / cw * 100)).append("%;height:").append(num(size[1] / ch * 100))
                .append("%;left:-").append(num(x0 / cw * 100)).append("%;top:-").append(num(y0 / ch * 100)).append("%\"></span>");
    }

    /** 회전(도)·뒤집기(1 좌우, 2 상하) 개체 감싸기. W·H: 회전 후 바깥 크기, w·h: 원래 크기 (HWPUNIT) */
    static String rotateOpen(long W, long H, long w, long h, int rot, int flip) {
        String tf = "rotate(" + rot + "deg)" + ((flip & 1) != 0 ? " scaleX(-1)" : "") + ((flip & 2) != 0 ? " scaleY(-1)" : "");
        return "<span style=\"display:inline-block;position:relative;vertical-align:top;width:" + px(W) + "px;height:" + px(H)
                + "px\"><span style=\"position:absolute;left:" + px((W - w) / 2) + "px;top:" + px((H - h) / 2) + "px;width:"
                + px(w) + "px;height:" + px(h) + "px;transform:" + tf + ";transform-origin:50% 50%\">";
    }

    private static final String[][] EQ_WORDS = {
            {"times", "×"}, {"TIMES", "×"}, {"div", "÷"}, {"DIV", "÷"}, {"pm", "±"}, {"PM", "±"},
            {"le", "≤"}, {"LE", "≤"}, {"leq", "≤"}, {"LEQ", "≤"}, {"ge", "≥"}, {"GE", "≥"}, {"geq", "≥"}, {"GEQ", "≥"},
            {"neq", "≠"}, {"NEQ", "≠"}, {"approx", "≈"}, {"inf", "∞"}, {"INF", "∞"}, {"infty", "∞"},
            {"sum", "Σ"}, {"SUM", "Σ"}, {"int", "∫"}, {"INT", "∫"}, {"sqrt", "√"}, {"SQRT", "√"},
            {"alpha", "α"}, {"beta", "β"}, {"gamma", "γ"}, {"delta", "δ"}, {"DELTA", "Δ"}, {"theta", "θ"},
            {"lambda", "λ"}, {"mu", "μ"}, {"pi", "π"}, {"PI", "π"}, {"sigma", "σ"}, {"SIGMA", "Σ"}, {"phi", "φ"},
            {"omega", "ω"}, {"OMEGA", "Ω"}, {"rho", "ρ"}, {"tau", "τ"}, {"epsilon", "ε"}, {"eta", "η"},
            {"cdot", "·"}, {"CDOT", "·"}, {"deg", "°"}, {"DEG", "°"}, {"rarrow", "→"}, {"larrow", "←"}, {"over", "/"},
            {"OVER", "/"}, {"rm", ""}, {"it", ""}, {"bold", ""}, {"RM", ""}, {"IT", ""}, {"left", ""}, {"right", ""},
            {"LEFT", ""}, {"RIGHT", ""}};

    /** 한글 수식 스크립트를 읽을 수 있는 글자로 간단히 변환 (위·아래 첨자 포함) */
    static String equation(String src) {
        StringBuilder t = new StringBuilder();
        int i = 0, n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (Character.isLetter(c) && c < 128) {
                int j = i;
                while (j < n && Character.isLetter(src.charAt(j)) && src.charAt(j) < 128) j++;
                String w = src.substring(i, j), r = null;
                for (String[] e : EQ_WORDS) if (e[0].equals(w)) { r = e[1]; break; }
                t.append(r != null ? r : w);
                i = j;
            } else if (c == '`' || c == '~') { t.append(' '); i++; }
            else if (c == '#') { t.append("<br>"); i++; }
            else { t.append(c); i++; }
        }
        // 첨자: _{..} ^{..} _x ^x
        String x = t.toString();
        StringBuilder o = new StringBuilder();
        for (i = 0; i < x.length(); i++) {
            char c = x.charAt(i);
            if ((c == '_' || c == '^') && i + 1 < x.length()) {
                String tag = c == '_' ? "sub" : "sup";
                int j = i + 1;
                while (j < x.length() && x.charAt(j) == ' ') j++;
                String body;
                if (j < x.length() && x.charAt(j) == '{') {
                    int depth = 0, k = j;
                    for (; k < x.length(); k++) {
                        if (x.charAt(k) == '{') depth++;
                        else if (x.charAt(k) == '}' && --depth == 0) break;
                    }
                    body = x.substring(j + 1, Math.min(k, x.length()));
                    i = k;
                } else {
                    int k = j;
                    while (k < x.length() && (Character.isLetterOrDigit(x.charAt(k)) || x.charAt(k) == '.')) k++;
                    body = x.substring(j, k);
                    i = k - 1;
                }
                o.append('<').append(tag).append('>').append(escKeepTags(body.replace("{", "").replace("}", ""))).append("</").append(tag).append('>');
            } else if (c == '{' || c == '}') {
                // 묶음 괄호는 생략
            } else if (c == '<' && x.startsWith("<br>", i)) { o.append("<br>"); i += 3; }
            else esc(o, c);
        }
        return o.toString().replaceAll(" {2,}", " ").trim();
    }

    private static String escKeepTags(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (s.startsWith("<br>", i)) { sb.append("<br>"); i += 3; } else esc(sb, s.charAt(i));
        }
        return sb.toString();
    }

    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    static String base64(byte[] b) {
        StringBuilder o = new StringBuilder((b.length + 2) / 3 * 4);
        for (int i = 0; i < b.length; i += 3) {
            int v = (b[i] & 0xff) << 16 | (i + 1 < b.length ? (b[i + 1] & 0xff) << 8 : 0) | (i + 2 < b.length ? b[i + 2] & 0xff : 0);
            o.append(B64[v >> 18 & 63]).append(B64[v >> 12 & 63])
                    .append(i + 1 < b.length ? B64[v >> 6 & 63] : '=').append(i + 2 < b.length ? B64[v & 63] : '=');
        }
        return o.toString();
    }

    /** 글자 하나의 대략적인 폭(em). 장평 보정 계산용 */
    static double charEm(char c) {
        if (c >= 0x1100 && (c <= 0x11FF || (c >= 0x2E80 && c <= 0xA4CF) || (c >= 0xAC00 && c <= 0xD7A3)
                || (c >= 0xF900 && c <= 0xFAFF) || (c >= 0xFF00 && c <= 0xFF60) || (c >= 0x3130 && c <= 0x318F))) return 1.0;
        if (c == ' ' || c == '\u00A0') return 0.28;
        if (c >= '0' && c <= '9') return 0.55;
        if (c >= 'A' && c <= 'Z') return 0.65;
        if (c >= 'a' && c <= 'z') return 0.5;
        if (c >= 0x2000 && c < 0x2E80) return 0.9;
        return 0.4;
    }

    private static final double[] LINE_MM = {0.1, 0.12, 0.15, 0.2, 0.25, 0.3, 0.4, 0.5, 0.6, 0.7, 1.0, 1.5, 2.0, 3.0, 4.0, 5.0};

    /** HWP 선 종류·굵기(번호)·색 → CSS border 값 */
    static String border(int type, int thick, int color) {
        double mm = LINE_MM[Math.max(0, Math.min(LINE_MM.length - 1, thick))];
        return borderCss(type, mm, colorRef(color));
    }

    /** type: 0 없음, 1 실선, 2 긴 점선, 3 점선, 4·5 일점·이점쇄선, 6 긴 파선, 7 원형 점선, 8~11 이중선 */
    static String borderCss(int type, double mm, String color) {
        if (type <= 0) return "none";
        double px = Math.max(0.75, mm * 96 / 25.4);
        String style;
        switch (type) {
            case 2: case 4: case 5: case 6: style = "dashed"; break;
            case 3: case 7: style = "dotted"; break;
            case 8: case 9: case 10: case 11: style = "double"; px = Math.max(3, px); break;
            default: style = "solid";
        }
        return num(px) + "px " + style + " " + color;
    }

    /** 쪽 보기: 내용이 용지보다 길면(한글은 다음 쪽으로 나누는 표 등) 그 쪽만 늘려 가려지지 않게 함 */
    static final String TAIL = "<script>(function(){var ps=document.querySelectorAll('.page');"
            + "for(var i=0;i<ps.length;i++){var p=ps[i],m=p.clientHeight,k=p.children;"
            + "for(var j=0;j<k.length;j++){var b=k[j].offsetTop+k[j].offsetHeight;if(b>m)m=b+24;}"
            + "if(m>p.clientHeight)p.style.height=m+'px';}})();</script></body></html>";

    static String head() { return head(false, 0); }

    /** page=true: 한글 쪽 모양(용지·여백·줄바꿈)을 그대로 재현하는 쪽 보기 */
    static String head(boolean page, long pageWidthPx) {
        if (page) {
            long vw = Math.max(320, pageWidthPx + 24);
            return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                    + "<meta name=\"viewport\" content=\"width=" + vw + "\">"
                    + "<style>"
                    + "html{-webkit-text-size-adjust:none;text-size-adjust:none}"
                    + "body{font-family:sans-serif;font-size:13.333px;line-height:normal;color:#000;background:#d9dce1;"
                    + "margin:12px;word-break:normal}"
                    + ".page{background:#fff;margin:0 auto 12px;box-sizing:border-box;position:relative;z-index:0;"
                    + "box-shadow:0 1px 4px rgba(0,0,0,.25);overflow:visible}"
                    + ".p{margin:0}"
                    + ".ln{white-space:nowrap;overflow:visible}"
                    + ".ap{position:absolute}"
                    + ".fl{position:absolute}.fl .tw,.fl .obj{margin:0}"
                    + ".ln table,.ln .obj{line-height:normal;white-space:normal}"
                    + ".ln .tw,.ln .obj{display:inline-block;vertical-align:top;text-align:left;text-align-last:auto}"
                    + ".tw{margin:0}"
                    + "table{border-collapse:collapse;table-layout:fixed}"
                    + "td{border:none;padding:1px 2px;overflow:visible;position:relative;box-sizing:border-box}"
                    + ".cb{display:flex;flex-direction:column;overflow:visible}"
                    + ".cp{position:absolute;left:0;right:0}"
                    + ".cap{margin:2px 0}"
                    + ".obj{display:inline-block;vertical-align:top}"
                    + "img{max-width:none}"
                    + ".miss{display:inline-block;color:#888;border:1px dashed #bbb;padding:2px 8px;font-size:.85em}"
                    + ".eq{font-family:serif;font-style:italic;white-space:nowrap}"
                    + ".notes{margin:0 auto 12px;background:#fff;padding:16px;font-size:.9em;box-sizing:border-box;width:" + pageWidthPx + "px}"
                    + "sup.fn{font-size:.7em}"
                    + "</style></head><body>";
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<style>"
                + "html{-webkit-text-size-adjust:100%}"
                + "body{font-family:sans-serif;font-size:15px;line-height:1.65;color:#1a1a1a;background:#fff;"
                + "margin:14px 14px 40px;word-break:keep-all;overflow-wrap:anywhere}"
                + ".p{margin:0;min-height:1em}"
                + ".tw{overflow-x:auto;margin:6px 0;-webkit-overflow-scrolling:touch}"
                + "table{border-collapse:collapse;max-width:none}"
                + "td{border:1px solid #8a8a8a;padding:3px 6px;vertical-align:middle;line-height:1.45}"
                + "td .p{min-height:0}"
                + ".obj{margin:4px 0}"
                + "img{max-width:100%;height:auto}"
                + ".miss{display:inline-block;color:#888;border:1px dashed #bbb;padding:2px 8px;font-size:.85em}"
                + ".eq{font-family:serif;font-style:italic}"
                + "hr.sec{border:0;border-top:1px dashed #c8c8c8;margin:28px 0}"
                + ".notes{margin-top:28px;border-top:1px solid #aaa;padding-top:8px;font-size:.88em;color:#333}"
                + "sup.fn{color:#1e5bd8}"
                + "@media (prefers-color-scheme:dark){body{background:#121212;color:#e4e4e4}"
                + "td{border-color:#666}.eq{background:#2a2a2a}.notes{color:#ccc}"
                + "span[style*=color]{filter:brightness(1.6)}td[style*=background]{color:#111}}"
                + "</style></head><body>";
    }
}
