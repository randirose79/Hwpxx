package kr.hwpviewer.parser;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** 리틀엔디언 바이너리 읽기 + 압축 해제 유틸 */
final class Bin {
    private Bin() {}

    static int u8(byte[] b, int o) { return o >= 0 && o < b.length ? b[o] & 0xff : 0; }

    static int u16(byte[] b, int o) {
        if (o < 0 || o + 2 > b.length) return 0;
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    static int i32(byte[] b, int o) {
        if (o < 0 || o + 4 > b.length) return 0;
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8) | ((b[o + 2] & 0xff) << 16) | ((b[o + 3] & 0xff) << 24);
    }

    static long u32(byte[] b, int o) { return i32(b, o) & 0xFFFFFFFFL; }

    static String wstr(byte[] b, int o, int chars) {
        int n = Math.max(0, Math.min(chars, (b.length - o) / 2));
        return new String(b, o, n * 2, StandardCharsets.UTF_16LE);
    }

    /** raw deflate(HWP 기본) → 실패 시 zlib 헤더 포함 형식으로 재시도 */
    static byte[] inflate(byte[] raw) throws HwpException {
        try {
            return inflate(raw, true);
        } catch (DataFormatException e) {
            try {
                return inflate(raw, false);
            } catch (DataFormatException e2) {
                throw new HwpException("문서 압축을 풀 수 없습니다. 손상된 파일일 수 있습니다.");
            }
        }
    }

    private static byte[] inflate(byte[] raw, boolean nowrap) throws DataFormatException {
        Inflater inf = new Inflater(nowrap);
        try {
            inf.setInput(raw);
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(1024L, raw.length * 3L), 8L << 20));
            byte[] buf = new byte[65536];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                out.write(buf, 0, n);
            }
            if (out.size() == 0 && raw.length > 0) throw new DataFormatException("empty");
            return out.toByteArray();
        } finally {
            inf.end();
        }
    }
}
