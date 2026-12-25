package mn.police.assistant.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

/**
 * The JSON object a model is in the middle of writing, read as far as it
 * goes: what it has written so far of each string, array and object, and
 * which string it is writing now. A key, a number or an escape cut off at the
 * end is left out until it is whole. Prose before the object, or a reasoning
 * block, is skipped, as ChatService.extractJson skips it.
 */
final class PartialJson {

    /**
     * What has been written, and the JSON pointer of the string still being
     * written ("/immediateSteps/1"), or null when none is open.
     */
    record Result(ObjectNode root, String open) {}

    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final ObjectMapper M = new ObjectMapper();

    private final CharSequence s;
    private int i;
    private boolean ended;
    private String open;

    private PartialJson(CharSequence s, int start) {
        this.s = s;
        this.i = start;
    }

    /** The object written so far; an empty one before its first brace. */
    static Result parse(CharSequence text) {
        if (text == null) return new Result(F.objectNode(), null);
        String t = text.toString();
        int from = 0;
        int think = t.lastIndexOf("</think>");
        if (think >= 0) from = think + "</think>".length();
        else if (t.contains("<think>")) return new Result(F.objectNode(), null);
        int brace = t.indexOf('{', from);
        if (brace < 0) return new Result(F.objectNode(), null);
        PartialJson p = new PartialJson(t, brace);
        ObjectNode root = p.object("");
        return new Result(root, p.open);
    }

    private ObjectNode object(String path) {
        i++;
        ObjectNode o = F.objectNode();
        while (true) {
            space();
            if (i >= s.length()) { ended = true; return o; }
            char c = s.charAt(i);
            if (c == '}') { i++; return o; }
            if (c == ',') { i++; continue; }
            if (c != '"') { ended = true; return o; }
            StringBuilder key = new StringBuilder();
            if (!string(key)) { ended = true; return o; }
            space();
            if (i >= s.length() || s.charAt(i) != ':') { ended = true; return o; }
            i++;
            JsonNode v = value(path + "/" + key);
            if (v != null) o.set(key.toString(), v);
            if (ended) return o;
        }
    }

    private ArrayNode array(String path) {
        i++;
        ArrayNode a = F.arrayNode();
        while (true) {
            space();
            if (i >= s.length()) { ended = true; return a; }
            char c = s.charAt(i);
            if (c == ']') { i++; return a; }
            if (c == ',') { i++; continue; }
            JsonNode v = value(path + "/" + a.size());
            if (v != null) a.add(v);
            if (ended) return a;
        }
    }

    private JsonNode value(String path) {
        space();
        if (i >= s.length()) { ended = true; return null; }
        char c = s.charAt(i);
        if (c == '{') return object(path);
        if (c == '[') return array(path);
        if (c == '"') {
            StringBuilder text = new StringBuilder();
            if (!string(text)) {
                ended = true;
                open = path;
            }
            return TextNode.valueOf(text.toString());
        }
        return scalar();
    }

    /** A number, true, false or null: left out while it may still go on. */
    private JsonNode scalar() {
        int start = i;
        while (i < s.length() && ",}] \t\r\n".indexOf(s.charAt(i)) < 0) i++;
        if (i >= s.length()) { ended = true; return null; }
        try {
            return M.readTree(s.subSequence(start, i).toString());
        } catch (Exception e) {
            ended = true;
            return null;
        }
    }

    /** The string that opens at {@code i}, unescaped; false when it does not close yet. */
    private boolean string(StringBuilder out) {
        i++;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return true;
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (i >= s.length()) return false;
            char e = s.charAt(i++);
            switch (e) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    if (i + 4 > s.length()) return false;
                    try {
                        out.append((char) Integer.parseInt(s.subSequence(i, i + 4).toString(), 16));
                    } catch (NumberFormatException x) {
                        return false;
                    }
                    i += 4;
                }
                default -> out.append(e);
            }
        }
        return false;
    }

    private void space() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }
}
