package kr.hwpviewer.parser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MS Compound File Binary(OLE2) 읽기 — HWP 5.0 컨테이너.
 * 파일을 메모리 맵으로 열어 큰 문서도 힙 메모리를 거의 쓰지 않는다.
 */
final class CfbReader {
    private final ByteBuffer d;
    private final int len;
    private final int ss;      // sector size
    private final int mss;     // mini sector size
    private final long cutoff; // mini stream cutoff
    private final int[] fat;
    private int[] miniFat = new int[0];
    private byte[] mini = new byte[0];
    private final Map<String, long[]> streams = new HashMap<>(); // lower path → {start, size}

    private String[] names;
    private int[] types, left, right, child, start;
    private long[] size;

    CfbReader(File file) throws IOException, HwpException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r"); FileChannel ch = raf.getChannel()) {
            long n = ch.size();
            if (n > Integer.MAX_VALUE) throw new HwpException("2GB가 넘는 파일은 열 수 없습니다.");
            d = ch.map(FileChannel.MapMode.READ_ONLY, 0, n).order(ByteOrder.LITTLE_ENDIAN);
            len = (int) n;
        }
        if (len < 512) throw new HwpException("손상된 HWP 파일입니다.");
        int shift = u16(0x1E);
        if (shift < 7 || shift > 16) throw new HwpException("손상된 HWP 파일입니다.");
        ss = 1 << shift;
        int ms = u16(0x20);
        mss = (ms >= 4 && ms <= 12) ? 1 << ms : 64;
        int dirStart = i32(0x30);
        cutoff = i32(0x38) & 0xFFFFFFFFL;
        int miniFatStart = i32(0x3C);
        int difat = i32(0x44);

        List<Integer> fatSectors = new ArrayList<>();
        for (int i = 0; i < 109; i++) {
            int s = i32(0x4C + i * 4);
            if (s >= 0) fatSectors.add(s);
        }
        int guard = 0;
        int per = ss / 4 - 1;
        while (difat >= 0 && guard++ < 100000) {
            long off = (long) (difat + 1) * ss;
            if (off + ss > len) break;
            for (int i = 0; i < per; i++) {
                int s = i32((int) off + i * 4);
                if (s >= 0) fatSectors.add(s);
            }
            difat = i32((int) off + per * 4);
        }
        fat = new int[fatSectors.size() * (ss / 4)];
        int k = 0;
        for (int s : fatSectors) {
            long off = (long) (s + 1) * ss;
            for (int i = 0; i < ss / 4; i++) {
                long p = off + i * 4L;
                fat[k++] = p + 4 <= len ? i32((int) p) : -1;
            }
        }

        byte[] dir = chain(dirStart, -1, false);
        int n = dir.length / 128;
        if (n == 0) throw new HwpException("손상된 HWP 파일입니다. (디렉터리 없음)");
        names = new String[n];
        types = new int[n]; left = new int[n]; right = new int[n]; child = new int[n]; start = new int[n];
        size = new long[n];
        for (int i = 0; i < n; i++) {
            int o = i * 128;
            int nameLen = Bin.u16(dir, o + 0x40);
            int chars = Math.max(0, Math.min(31, nameLen / 2 - 1));
            names[i] = new String(dir, o, chars * 2, StandardCharsets.UTF_16LE);
            types[i] = Bin.u8(dir, o + 0x42);
            left[i] = Bin.i32(dir, o + 0x44);
            right[i] = Bin.i32(dir, o + 0x48);
            child[i] = Bin.i32(dir, o + 0x4C);
            start[i] = Bin.i32(dir, o + 0x74);
            size[i] = Bin.u32(dir, o + 0x78);
        }
        mini = chain(start[0], size[0], false);
        if (miniFatStart >= 0) {
            byte[] mf = chain(miniFatStart, -1, false);
            miniFat = new int[mf.length / 4];
            for (int i = 0; i < miniFat.length; i++) miniFat[i] = Bin.i32(mf, i * 4);
        }
        walk(child[0], "", new HashSet<Integer>());
    }

    private int u16(int o) { return o >= 0 && o + 2 <= len ? d.getShort(o) & 0xffff : 0; }

    private int i32(int o) { return o >= 0 && o + 4 <= len ? d.getInt(o) : 0; }

    private void walk(int id, String prefix, Set<Integer> seen) {
        if (id < 0 || id >= names.length || !seen.add(id)) return;
        walk(left[id], prefix, seen);
        String path = prefix + names[id];
        if (types[id] == 2) streams.put(path.toLowerCase(Locale.ROOT), new long[]{start[id], size[id]});
        else if (types[id] == 1) walk(child[id], path + "/", seen);
        walk(right[id], prefix, seen);
    }

    /** 섹터 체인을 따라 읽는다. limit을 알면 정확한 크기의 배열 하나에 바로 복사 */
    private byte[] chain(int first, long limit, boolean isMini) {
        int[] table = isMini ? miniFat : fat;
        int unit = isMini ? mss : ss;
        int max = table.length + 2;
        ByteBuffer src = d.duplicate();

        if (limit >= 0) {
            if (limit > Integer.MAX_VALUE - 16) limit = Integer.MAX_VALUE - 16;
            byte[] r = new byte[(int) limit];
            int pos = 0, s = first, guard = 0;
            while (s >= 0 && pos < r.length && guard++ < max) {
                long off = (long) s * (isMini ? mss : ss) + (isMini ? 0 : ss);
                int avail = (int) Math.max(0, Math.min(unit, (isMini ? mini.length : len) - off));
                if (avail <= 0) break;
                int n = Math.min(avail, r.length - pos);
                if (isMini) System.arraycopy(mini, (int) off, r, pos, n);
                else { src.position((int) off); src.get(r, pos, n); }
                pos += n;
                s = s < table.length ? table[s] : -2;
            }
            return pos == r.length ? r : Arrays.copyOf(r, pos);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(unit * 8);
        byte[] tmp = new byte[unit];
        int s = first, guard = 0;
        while (s >= 0 && guard++ < max) {
            long off = (long) s * (isMini ? mss : ss) + (isMini ? 0 : ss);
            int avail = (int) Math.max(0, Math.min(unit, (isMini ? mini.length : len) - off));
            if (avail <= 0) break;
            if (isMini) out.write(mini, (int) off, avail);
            else { src.position((int) off); src.get(tmp, 0, avail); out.write(tmp, 0, avail); }
            s = s < table.length ? table[s] : -2;
        }
        return out.toByteArray();
    }

    boolean has(String path) { return streams.containsKey(path.toLowerCase(Locale.ROOT)); }

    byte[] get(String path) {
        long[] e = streams.get(path.toLowerCase(Locale.ROOT));
        if (e == null) return null;
        if (e[1] == 0) return new byte[0];
        return chain((int) e[0], e[1], e[1] < cutoff);
    }
}
