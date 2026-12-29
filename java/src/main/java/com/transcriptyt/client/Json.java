package com.transcriptyt.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small JSON reader and writer, so that the library has no dependencies. Objects are Maps, arrays
 * Lists, whole numbers Longs and other numbers Doubles.
 */
final class Json {
  private static final int MAX_DEPTH = 200;

  private final String text;
  private int position;
  private int depth;

  private Json(String text) {
    this.text = text;
  }

  /** Throws IllegalArgumentException when the text is not JSON. */
  static Object parse(String text) {
    Json json = new Json(text);
    Object value = json.value();
    json.space();
    if (json.position != text.length()) throw json.error();
    return value;
  }

  /** The object, or null when the text is anything else. */
  static Map<String, Object> parseObject(String text) {
    try {
      return object(parse(text));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** The value as an object, or null. */
  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object value) {
    return value instanceof Map ? (Map<String, Object>) value : null;
  }

  /** Follows object fields (Strings) and array positions (Integers); null when a step is missing. */
  static Object get(Object value, Object... path) {
    for (Object step : path) {
      if (value instanceof Map<?, ?> map) {
        value = map.get(step);
      } else if (value instanceof List<?> list && step instanceof Integer i && i < list.size()) {
        value = list.get(i);
      } else {
        return null;
      }
    }
    return value;
  }

  static String write(Object value) {
    StringBuilder out = new StringBuilder();
    write(value, out);
    return out.toString();
  }

  private static void write(Object value, StringBuilder out) {
    if (value instanceof Map<?, ?> map) {
      String separator = "{";
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        out.append(separator);
        write(entry.getKey(), out);
        out.append(':');
        write(entry.getValue(), out);
        separator = ",";
      }
      out.append(map.isEmpty() ? "{}" : "}");
    } else if (value instanceof List<?> list) {
      out.append('[');
      for (int i = 0; i < list.size(); i++) {
        if (i > 0) out.append(',');
        write(list.get(i), out);
      }
      out.append(']');
    } else if (value instanceof String string) {
      out.append('"');
      for (char c : string.toCharArray()) {
        if (c == '"' || c == '\\') out.append('\\').append(c);
        else if (c < 0x20 || Character.isSurrogate(c)) out.append(String.format("\\u%04x", (int) c));
        else out.append(c);
      }
      out.append('"');
    } else {
      out.append(value);
    }
  }

  private Object value() {
    space();
    if (++depth > MAX_DEPTH) throw error();
    Object result =
        switch (peek()) {
          case '{' -> map();
          case '[' -> list();
          case '"' -> string();
          case 't' -> literal("true", Boolean.TRUE);
          case 'f' -> literal("false", Boolean.FALSE);
          case 'n' -> literal("null", null);
          default -> number();
        };
    depth--;
    return result;
  }

  private Map<String, Object> map() {
    Map<String, Object> result = new LinkedHashMap<>();
    position++;
    if (skip('}')) return result;
    do {
      space();
      if (peek() != '"') throw error();
      String name = string();
      if (!skip(':')) throw error();
      result.put(name, value());
    } while (skip(','));
    if (!skip('}')) throw error();
    return result;
  }

  private List<Object> list() {
    List<Object> result = new ArrayList<>();
    position++;
    if (skip(']')) return result;
    do {
      result.add(value());
    } while (skip(','));
    if (!skip(']')) throw error();
    return result;
  }

  private String string() {
    StringBuilder result = new StringBuilder();
    position++;
    while (true) {
      char c = next();
      if (c == '"') return result.toString();
      if (c < 0x20) throw error();
      if (c != '\\') {
        result.append(c);
        continue;
      }
      c = next();
      switch (c) {
        case '"', '\\', '/' -> result.append(c);
        case 'b' -> result.append('\b');
        case 'f' -> result.append('\f');
        case 'n' -> result.append('\n');
        case 'r' -> result.append('\r');
        case 't' -> result.append('\t');
        case 'u' -> {
          int code = 0;
          for (int i = 0; i < 4; i++) {
            int digit = Character.digit(next(), 16);
            if (digit < 0) throw error();
            code = code * 16 + digit;
          }
          result.append((char) code);
        }
        default -> throw error();
      }
    }
  }

  private Object number() {
    int start = position;
    while (position < text.length() && "+-.0123456789eE".indexOf(text.charAt(position)) >= 0) position++;
    String number = text.substring(start, position);
    if (!number.matches("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")) throw error();
    if (number.matches("-?\\d{1,18}")) return Long.valueOf(number);
    return Double.valueOf(number);
  }

  private Object literal(String word, Object value) {
    if (!text.startsWith(word, position)) throw error();
    position += word.length();
    return value;
  }

  private void space() {
    while (position < text.length() && " \t\r\n".indexOf(text.charAt(position)) >= 0) position++;
  }

  private boolean skip(char c) {
    space();
    if (position < text.length() && text.charAt(position) == c) {
      position++;
      return true;
    }
    return false;
  }

  private char peek() {
    if (position >= text.length()) throw error();
    return text.charAt(position);
  }

  private char next() {
    char c = peek();
    position++;
    return c;
  }

  private IllegalArgumentException error() {
    return new IllegalArgumentException("not JSON at position " + position);
  }
}
