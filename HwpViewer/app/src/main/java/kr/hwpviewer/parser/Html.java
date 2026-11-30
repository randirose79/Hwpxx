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
     * align: 0 위·왼쪽, 1 가운데, 2 아래·오른쪽 / wrap: 4 글 뒤로, 5 글 앞으로
     */
    static String floatCss(long[] g, int vRel, int vAlign, int hRel, int hAlign,
                           long vOff, long hOff, long w, long h, long paraTop, int wrap) {
        long pw = g[0], ph = g[1], ml = g[2], mr = g[3], mt = g[4], mb = g[5], mh = g[6], mf = g[7], mg = g[8];
        long x0, xw, y0, yh;
        if (hRel == 0) { x0 = 0; xw = pw; } else { x0 = ml + mg; xw = pw - ml - mr - mg; }
        if (vRel == 0) { y0 = 0; yh = ph; }
        else if (vRel == 1) { y0 = mt + mh; yh = ph - mt - mb - mh - mf; }
        else { y0 = mt + mh + paraTop; yh = 0; }
        long x = hAlign == 1 ? x0 + (xw - w) / 2 + hOff : hAlign == 2 ? x0 + xw - w - hOff : x0 + hOff;
        long y = (vAlign == 1 && yh > 0) ? y0 + (yh - h) / 2 + vOff : (vAlign == 2 && yh > 0) ? y0 + yh - h - vOff : y0 + vOff;
        return "<div class=\"fl\" style=\"left:" + px(x) + "px;top:" + px(y) + "px;width:" + px(w) + "px;z-index:"
                + (wrap == 4 ? -1 : wrap == 5 ? 3 : 1) + "\">";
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

    static final String TAIL = "</body></html>";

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
                    + ".fl{position:absolute}.fl .tw,.fl .obj{margin:0}"
                    + ".ln table,.ln .obj{line-height:normal;white-space:normal}"
                    + ".tw{margin:0}"
                    + "table{border-collapse:collapse;table-layout:fixed}"
                    + "td{border:1px solid #000;padding:1px 2px;overflow:hidden}"
                    + ".obj{display:inline-block;vertical-align:top}"
                    + "img{max-width:none}"
                    + ".miss{display:inline-block;color:#888;border:1px dashed #bbb;padding:2px 8px;font-size:.85em}"
                    + ".eq{font-family:serif;font-style:italic}"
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
                + ".eq{font-family:monospace;background:#f2f4f7;padding:0 4px;border-radius:3px}"
                + "hr.sec{border:0;border-top:1px dashed #c8c8c8;margin:28px 0}"
                + ".notes{margin-top:28px;border-top:1px solid #aaa;padding-top:8px;font-size:.88em;color:#333}"
                + "sup.fn{color:#1e5bd8}"
                + "@media (prefers-color-scheme:dark){body{background:#121212;color:#e4e4e4}"
                + "td{border-color:#666}.eq{background:#2a2a2a}.notes{color:#ccc}"
                + "span[style*=color]{filter:brightness(1.6)}td[style*=background]{color:#111}}"
                + "</style></head><body>";
    }
}
