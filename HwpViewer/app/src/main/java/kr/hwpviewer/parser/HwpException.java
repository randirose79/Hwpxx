package kr.hwpviewer.parser;

/** 사용자에게 그대로 보여줄 수 있는 메시지를 담은 예외 */
public class HwpException extends Exception {
    public HwpException(String message) { super(message); }
}
