package org.example.teampulse.application.collaboration;

public class CollaborationException extends RuntimeException {
    public enum Code { INVALID_INPUT, FORBIDDEN, CONFLICT, PROJECT_CLOSED }
    public final Code code;

    public CollaborationException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public static CollaborationException denied() {
        return new CollaborationException(Code.FORBIDDEN, "没有此项操作权限");
    }

    public static CollaborationException conflict() {
        return new CollaborationException(Code.CONFLICT, "数据已变化，请刷新后重试");
    }

    public static void check(boolean valid, String message) {
        if (!valid) throw new CollaborationException(Code.INVALID_INPUT, message);
    }

    public static String required(String value, int max, String field) {
        check(value != null && !value.isBlank(), "请填写" + field);
        String text = value.strip();
        check(text.codePointCount(0, text.length()) <= max, field + "不能超过 " + max + " 字");
        return text;
    }
}
