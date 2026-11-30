package kr.hwpviewer.parser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/** HWP(5.0 바이너리) / HWPX 파일을 화면 표시용 HTML로 변환하는 진입점 */
public final class DocConverter {
    private DocConverter() {}

    /** 문서 속 그림을 저장하고, HTML에서 참조할 URL(상대경로 또는 data URI)을 돌려준다 */
    public interface ImageSink {
        String put(String fileName, String mime, byte[] data);
    }

    /** 파일을 읽어 HTML을 Writer에 조금씩 써 넣는다(큰 문서도 메모리를 적게 사용) */
    public static void convert(File src, ImageSink sink, Writer out) throws Exception {
        convert(src, sink, out, false);
    }

    /** page=true: 한글과 같은 쪽·줄 배치로 보기 */
    public static void convert(File src, ImageSink sink, Writer out, boolean page) throws Exception {
        byte[] head = new byte[32];
        int n = 0;
        try (InputStream in = new FileInputStream(src)) {
            int r;
            while (n < head.length && (r = in.read(head, n, head.length - n)) > 0) n += r;
        }
        if (n < 8) throw new HwpException("빈 파일이거나 너무 작은 파일입니다.");
        int b0 = head[0] & 0xff, b1 = head[1] & 0xff, b2 = head[2] & 0xff, b3 = head[3] & 0xff;
        if (b0 == 0xD0 && b1 == 0xCF && b2 == 0x11 && b3 == 0xE0) {
            new HwpParser(src, sink, page).write(out);
            return;
        }
        if (b0 == 'P' && b1 == 'K') {
            new HwpxParser(src, sink, page).write(out);
            return;
        }
        String h = new String(head, 0, n, StandardCharsets.ISO_8859_1);
        if (h.startsWith("HWP Document File")) {
            throw new HwpException("HWP 3.0 이하 구버전 문서는 지원하지 않습니다.\n한글에서 최신 형식으로 다시 저장해 주세요.");
        }
        throw new HwpException("지원하지 않는 파일 형식입니다.\n(HWP 5.0 이상 / HWPX 문서만 열 수 있습니다)");
    }
}
