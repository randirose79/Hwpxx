package kr.hwpviewer.parser;

import java.io.ByteArrayOutputStream;
import java.util.zip.Inflater;

/**
 * TIFF → BMP(24비트) 변환. 웹뷰가 TIFF를 못 보여주므로 문서 속 TIFF 그림을 바꿔서 표시한다.
 * 지원: 무압축·PackBits·LZW·Deflate, 흑백(1비트)·회색조·RGB(A)·팔레트, 스트립·타일.
 */
final class TiffToBmp {
    private TiffToBmp() {}

    private static final long MAX_PIXELS = 40_000_000L;

    static boolean isTiff(byte[] d) {
        return d != null && d.length > 8 && ((d[0] == 'I' && d[1] == 'I' && d[2] == 42) || (d[0] == 'M' && d[1] == 'M' && d[3] == 42));
    }

    private static byte[] d;
    private static boolean le;

    /** 변환 실패(지원하지 않는 압축 등) 시 null */
    static synchronized byte[] convert(byte[] data) {
        try {
            return run(data);
        } catch (Throwable t) {
            return null;
        } finally {
            d = null;
        }
    }

    private static int u16(long o) {
        int a = d[(int) o] & 0xff, b = d[(int) o + 1] & 0xff;
        return le ? a | b << 8 : a << 8 | b;
    }

    private static long u32(long o) {
        long a = u16(o), b = u16(o + 2);
        return le ? a | b << 16 : a << 16 | b;
    }

    /** 태그 값(정수 배열) 읽기 */
    private static long[] values(long entry) {
        int type = u16(entry + 2);
        long count = u32(entry + 4);
        int size = type == 3 ? 2 : type == 4 ? 4 : type == 1 || type == 7 ? 1 : 4;
        long off = count * size <= 4 ? entry + 8 : u32(entry + 8);
        if (count > 10_000_000 || off + count * size > d.length) return new long[0];
        long[] r = new long[(int) count];
        for (int i = 0; i < count; i++) {
            long p = off + (long) i * size;
            r[i] = size == 2 ? u16(p) : size == 1 ? d[(int) p] & 0xff : u32(p);
        }
        return r;
    }

    private static byte[] run(byte[] data) {
        d = data;
        le = data[0] == 'I';
        long ifd = u32(4);
        int n = u16(ifd);
        int w = 0, h = 0, comp = 1, photo = 2, spp = 1, planar = 1, pred = 1, tw = 0, th = 0;
        long rps = Long.MAX_VALUE;
        long[] bps = {1}, offs = null, cnts = null, cmap = null;
        for (int i = 0; i < n; i++) {
            long e = ifd + 2 + i * 12L;
            int tag = u16(e);
            long[] v = values(e);
            if (v.length == 0) continue;
            switch (tag) {
                case 256: w = (int) v[0]; break;
                case 257: h = (int) v[0]; break;
                case 258: bps = v; break;
                case 259: comp = (int) v[0]; break;
                case 262: photo = (int) v[0]; break;
                case 273: case 324: offs = v; break;
                case 277: spp = (int) v[0]; break;
                case 278: rps = v[0]; break;
                case 279: case 325: cnts = v; break;
                case 284: planar = (int) v[0]; break;
                case 317: pred = (int) v[0]; break;
                case 320: cmap = v; break;
                case 322: tw = (int) v[0]; break;
                case 323: th = (int) v[0]; break;
                default: break;
            }
        }
        if (w <= 0 || h <= 0 || offs == null || cnts == null || (long) w * h > MAX_PIXELS || planar != 1) return null;
        int bits = (int) bps[0];
        if (bits != 1 && bits != 4 && bits != 8 && bits != 16) return null;
        if (comp != 1 && comp != 32773 && comp != 5 && comp != 8 && comp != 32946) return null;

        boolean tiled = tw > 0 && th > 0;
        int bw = tiled ? tw : w, bh = tiled ? th : (int) Math.min(rps, h);
        int rowBytes = (bw * spp * bits + 7) / 8;
        int across = tiled ? (w + tw - 1) / tw : 1;

        byte[] rgb = new byte[w * h * 3];
        for (int b = 0; b < offs.length && b < cnts.length; b++) {
            int x0 = tiled ? (b % across) * tw : 0;
            int y0 = tiled ? (b / across) * th : b * bh;
            if (y0 >= h) break;
            int rows = tiled ? th : Math.min(bh, h - y0);
            byte[] raw = decode(comp, (int) offs[b], (int) cnts[b], rowBytes * rows);
            if (raw == null) return null;
            if (pred == 2 && bits == 8) {
                for (int r = 0; r < rows; r++) {
                    int base = r * rowBytes;
                    for (int x = spp; x < rowBytes && base + x < raw.length; x++) raw[base + x] += raw[base + x - spp];
                }
            }
            for (int r = 0; r < rows; r++) {
                int y = y0 + r;
                if (y >= h) break;
                for (int x = 0; x < bw; x++) {
                    int X = x0 + x;
                    if (X >= w) break;
                    int R, G, B;
                    if (bits == 1 || bits == 4) {
                        int bitPos = x * bits, byteI = r * rowBytes + bitPos / 8;
                        if (byteI >= raw.length) continue;
                        int val = ((raw[byteI] & 0xff) >> (8 - bits - bitPos % 8)) & ((1 << bits) - 1);
                        if (photo == 3 && cmap != null) {
                            int nc = cmap.length / 3;
                            R = (int) (cmap[val] >> 8); G = (int) (cmap[nc + val] >> 8); B = (int) (cmap[2 * nc + val] >> 8);
                        } else {
                            int g = val * 255 / ((1 << bits) - 1);
                            if (photo == 0) g = 255 - g;
                            R = G = B = g;
                        }
                    } else {
                        int bpsBytes = bits / 8;
                        int p = r * rowBytes + x * spp * bpsBytes;
                        if (p + (spp - 1) * bpsBytes >= raw.length) continue;
                        if (photo == 2 && spp >= 3) {
                            R = raw[p] & 0xff; G = raw[p + bpsBytes] & 0xff; B = raw[p + 2 * bpsBytes] & 0xff;
                            if (bpsBytes == 2 && le) { R = raw[p + 1] & 0xff; G = raw[p + 3] & 0xff; B = raw[p + 5] & 0xff; }
                        } else if (photo == 3 && cmap != null) {
                            int val = raw[p] & 0xff, nc = cmap.length / 3;
                            R = (int) (cmap[val] >> 8); G = (int) (cmap[nc + val] >> 8); B = (int) (cmap[2 * nc + val] >> 8);
                        } else if (photo == 5 && spp >= 4) { // CMYK
                            int c = raw[p] & 0xff, m = raw[p + 1] & 0xff, yy = raw[p + 2] & 0xff, k = raw[p + 3] & 0xff;
                            R = 255 - Math.min(255, c + k); G = 255 - Math.min(255, m + k); B = 255 - Math.min(255, yy + k);
                        } else {
                            int g = bpsBytes == 2 && le ? raw[p + 1] & 0xff : raw[p] & 0xff;
                            if (photo == 0) g = 255 - g;
                            R = G = B = g;
                        }
                    }
                    int q = (y * w + X) * 3;
                    rgb[q] = (byte) R; rgb[q + 1] = (byte) G; rgb[q + 2] = (byte) B;
                }
            }
        }
        return bmp(rgb, w, h);
    }

    private static byte[] decode(int comp, int off, int len, int expect) {
        if (off < 0 || off >= d.length) return null;
        len = Math.min(len, d.length - off);
        switch (comp) {
            case 1: {
                byte[] r = new byte[expect];
                System.arraycopy(d, off, r, 0, Math.min(len, expect));
                return r;
            }
            case 32773: { // PackBits
                byte[] r = new byte[expect];
                int i = off, o = 0, end = off + len;
                while (i < end && o < expect) {
                    int n = d[i++];
                    if (n >= 0) { int c = Math.min(n + 1, Math.min(expect - o, end - i)); System.arraycopy(d, i, r, o, c); i += n + 1; o += c; }
                    else if (n != -128) { int c = Math.min(1 - n, expect - o); byte b = d[i++]; for (int k = 0; k < c; k++) r[o++] = b; }
                }
                return r;
            }
            case 8: case 32946: {
                Inflater inf = new Inflater();
                try {
                    inf.setInput(d, off, len);
                    byte[] r = new byte[expect];
                    int o = 0;
                    while (o < expect && !inf.finished()) { int c = inf.inflate(r, o, expect - o); if (c == 0 && inf.needsInput()) break; o += c; }
                    return r;
                } catch (Exception e) {
                    return null;
                } finally {
                    inf.end();
                }
            }
            case 5:
                return lzw(off, len, expect);
            default:
                return null;
        }
    }

    /** TIFF LZW (MSB 우선, early change) */
    private static byte[] lzw(int off, int len, int expect) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(expect);
        byte[][] table = new byte[4096][];
        for (int i = 0; i < 256; i++) table[i] = new byte[]{(byte) i};
        int next = 258, width = 9;
        long bitBuf = 0;
        int bitCnt = 0, p = off, end = off + len;
        byte[] prev = null;
        while (out.size() < expect) {
            while (bitCnt < width && p < end) { bitBuf = (bitBuf << 8) | (d[p++] & 0xff); bitCnt += 8; }
            if (bitCnt < width) break;
            int code = (int) ((bitBuf >> (bitCnt - width)) & ((1 << width) - 1));
            bitCnt -= width;
            if (code == 257) break;
            if (code == 256) {
                next = 258; width = 9; prev = null;
                continue;
            }
            byte[] entry;
            if (code < next && table[code] != null) entry = table[code];
            else if (prev != null) { entry = new byte[prev.length + 1]; System.arraycopy(prev, 0, entry, 0, prev.length); entry[prev.length] = prev[0]; }
            else break;
            out.write(entry, 0, entry.length);
            if (prev != null && next < 4096) {
                byte[] ne = new byte[prev.length + 1];
                System.arraycopy(prev, 0, ne, 0, prev.length);
                ne[prev.length] = entry[0];
                table[next++] = ne;
            }
            prev = entry;
            if (next + 1 >= (1 << width) && width < 12) width++;
        }
        byte[] r = out.toByteArray();
        if (r.length < expect) { byte[] f = new byte[expect]; System.arraycopy(r, 0, f, 0, r.length); return f; }
        return r;
    }

    private static byte[] bmp(byte[] rgb, int w, int h) {
        int stride = (w * 3 + 3) & ~3;
        int size = 54 + stride * h;
        byte[] b = new byte[size];
        b[0] = 'B'; b[1] = 'M';
        put32(b, 2, size); put32(b, 10, 54); put32(b, 14, 40);
        put32(b, 18, w); put32(b, 22, h);
        b[26] = 1; b[28] = 24;
        put32(b, 34, stride * h);
        for (int y = 0; y < h; y++) {
            int row = 54 + (h - 1 - y) * stride;
            for (int x = 0; x < w; x++) {
                int s = (y * w + x) * 3, t = row + x * 3;
                b[t] = rgb[s + 2]; b[t + 1] = rgb[s + 1]; b[t + 2] = rgb[s];
            }
        }
        return b;
    }

    private static void put32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }
}
