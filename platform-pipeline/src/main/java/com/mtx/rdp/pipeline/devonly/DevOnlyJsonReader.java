package com.mtx.rdp.pipeline.devonly;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * DEV_ONLY 单报文 JSON 读取。
 * <pre>
 * 1. platform-pipeline 的已批准依赖不能加入 Jackson。本读取器只服务这一条字段提取。
 * 2. 只读原始字节，不重新序列化报文。
 * 3. 对象和数组保持结构，不转成字符串。
 * </pre>
 */
final class DevOnlyJsonReader {

    private final String text;

    private int index;

    private DevOnlyJsonReader(String text) {
        this.text = text;
    }

    static DevOnlyJsonValue read(String text) {
        DevOnlyJsonReader reader = new DevOnlyJsonReader(text);
        reader.skipWhitespace();
        if (reader.index >= text.length()) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        DevOnlyJsonValue value = reader.readValue();
        reader.skipWhitespace();
        if (reader.index != text.length()) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        return value;
    }

    private DevOnlyJsonValue readValue() {
        skipWhitespace();
        if (index >= text.length()) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        char current = text.charAt(index);
        if (current == '{') {
            return readObject();
        }
        if (current == '[') {
            return readArray();
        }
        if (current == '"') {
            return new DevOnlyJsonValue.Text(readString());
        }
        if (current == 't' || current == 'f') {
            return readBoolean();
        }
        if (current == 'n') {
            readLiteral("null");
            return DevOnlyJsonValue.NULL;
        }
        if (current == '-' || (current >= '0' && current <= '9')) {
            return readNumber();
        }
        throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
    }

    private DevOnlyJsonValue readObject() {
        index++;
        Map<String, DevOnlyJsonValue> fields = new LinkedHashMap<>();
        skipWhitespace();
        if (consume('}')) {
            return new DevOnlyJsonValue.ObjectValue(fields);
        }
        while (true) {
            skipWhitespace();
            if (index >= text.length()) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
            if (text.charAt(index) != '"') {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
            String name = readString();
            skipWhitespace();
            if (!consume(':')) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
            if (fields.containsKey(name)) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
            fields.put(name, readValue());
            skipWhitespace();
            if (consume('}')) {
                return new DevOnlyJsonValue.ObjectValue(fields);
            }
            if (!consume(',')) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
        }
    }

    private DevOnlyJsonValue readArray() {
        index++;
        ArrayList<DevOnlyJsonValue> elements = new ArrayList<>();
        skipWhitespace();
        if (consume(']')) {
            return new DevOnlyJsonValue.ArrayValue(elements);
        }
        while (true) {
            skipWhitespace();
            if (index >= text.length()) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
            elements.add(readValue());
            skipWhitespace();
            if (consume(']')) {
                return new DevOnlyJsonValue.ArrayValue(elements);
            }
            if (!consume(',')) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
        }
    }

    private DevOnlyJsonValue readBoolean() {
        if (text.startsWith("true", index)) {
            index += 4;
            return new DevOnlyJsonValue.BooleanValue(true);
        }
        if (text.startsWith("false", index)) {
            index += 5;
            return new DevOnlyJsonValue.BooleanValue(false);
        }
        throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
    }

    private DevOnlyJsonValue readNumber() {
        int start = index;
        if (consume('-') && index >= text.length()) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        if (index >= text.length() || !digit(text.charAt(index))) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        if (text.charAt(index) == '0') {
            index++;
        } else {
            while (index < text.length() && digit(text.charAt(index))) {
                index++;
            }
        }
        if (index < text.length() && text.charAt(index) == '.') {
            index++;
            int fraction = index;
            while (index < text.length() && digit(text.charAt(index))) {
                index++;
            }
            if (index == fraction) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
        }
        if (index < text.length() && (text.charAt(index) == 'e' || text.charAt(index) == 'E')) {
            index++;
            if (index < text.length() && (text.charAt(index) == '+' || text.charAt(index) == '-')) {
                index++;
            }
            int exponent = index;
            while (index < text.length() && digit(text.charAt(index))) {
                index++;
            }
            if (index == exponent) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
        }
        String literal = text.substring(start, index);
        try {
            return new DevOnlyJsonValue.NumberValue(literal, new BigDecimal(literal));
        } catch (NumberFormatException exception) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
    }

    private String readString() {
        index++;
        StringBuilder decoded = new StringBuilder();
        while (index < text.length()) {
            char current = text.charAt(index++);
            if (current == '"') {
                return decoded.toString();
            }
            if (current == '\\') {
                decoded.append(readEscape());
                continue;
            }
            if (current < 0x20) {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
            decoded.append(current);
        }
        throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
    }

    private char readEscape() {
        if (index >= text.length()) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        char escaped = text.charAt(index++);
        return switch (escaped) {
            case '"', '\\', '/' -> escaped;
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case 'u' -> readHex();
            default -> throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        };
    }

    private char readHex() {
        if (index + 4 > text.length()) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        int code = 0;
        for (int offset = 0; offset < 4; offset++) {
            char hex = text.charAt(index++);
            code = code << 4;
            if (hex >= '0' && hex <= '9') {
                code += hex - '0';
            } else if (hex >= 'a' && hex <= 'f') {
                code += hex - 'a' + 10;
            } else if (hex >= 'A' && hex <= 'F') {
                code += hex - 'A' + 10;
            } else {
                throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
            }
        }
        return (char) code;
    }

    private void readLiteral(String literal) {
        if (!text.startsWith(literal, index)) {
            throw new DevOnlyJsonException("DEV_ONLY 报文不是合法 JSON");
        }
        index += literal.length();
    }

    private boolean consume(char expected) {
        if (index < text.length() && text.charAt(index) == expected) {
            index++;
            return true;
        }
        return false;
    }

    private void skipWhitespace() {
        while (index < text.length()) {
            char current = text.charAt(index);
            if (current != ' ' && current != '\n' && current != '\r' && current != '\t') {
                return;
            }
            index++;
        }
    }

    private static boolean digit(char current) {
        return current >= '0' && current <= '9';
    }

    static final class DevOnlyJsonException extends RuntimeException {

        DevOnlyJsonException(String message) {
            super(message);
        }
    }
}
