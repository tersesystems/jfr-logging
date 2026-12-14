package com.tersesystems.jfr.otel;

// pattern: Functional Core

import com.alibaba.fastjson2.JSON;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.KeyValue;
import io.opentelemetry.api.common.Value;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders the body and the attributes of an OpenTelemetry log record as the text of a {@code
 * com.tersesystems.jfr.logging.JfrLogEvent}, in the shapes the Logback appender writes: a scalar as
 * its text, anything with structure as JSON, and attributes as a JSON array of {@code
 * {"key":…,"value":…}} objects.
 *
 * <p>This is a pure conversion with no JFR or SDK state, so it can be tested directly.
 */
final class LogRecordText {

  private LogRecordText() {}

  /** The body as the event's message, or null when the record has no body. */
  static String body(Value<?> body) {
    return body == null ? null : asText(plain(body));
  }

  /**
   * The attributes as a valid JSON array within {@code maxFieldLength}, or null when there are none
   * or none fit. The attribute {@code movedOut} is left out because it has a field of its own. When
   * the serialized array exceeds {@code maxFieldLength}, the largest entries are dropped first
   * while preserving the order of the remaining entries.
   */
  static String keyValues(Attributes attributes, String movedOut, int maxFieldLength) {
    List<String> entries = new ArrayList<>(attributes.size());
    attributes.forEach(
        (key, value) -> {
          if (!key.getKey().equals(movedOut)) {
            Map<String, String> pair = new LinkedHashMap<>();
            pair.put("key", key.getKey());
            pair.put("value", asText(plain(value)));
            entries.add(JSON.toJSONString(pair));
          }
        });
    return joinBoundedArray(entries, maxFieldLength);
  }

  private static String joinBoundedArray(List<String> entries, int maxFieldLength) {
    if (entries.isEmpty()) {
      return null;
    }
    int count = entries.size();
    long remainingLength = 0;
    for (String entry : entries) {
      remainingLength += entry.length();
    }
    long fullLength = serializedLength(count, remainingLength);
    if (maxFieldLength < 0 || fullLength <= maxFieldLength) {
      return joinArray(entries, null, (int) fullLength);
    }

    Integer[] order = new Integer[count];
    for (int i = 0; i < count; i++) {
      order[i] = i;
    }
    // Drop the largest entries first; break ties by dropping later entries so earlier ones stay.
    Arrays.sort(
        order,
        (a, b) -> {
          int byLength = Integer.compare(entries.get(b).length(), entries.get(a).length());
          return byLength != 0 ? byLength : Integer.compare(b, a);
        });

    boolean[] dropped = new boolean[count];
    int remainingCount = count;
    for (int index : order) {
      if (serializedLength(remainingCount, remainingLength) <= maxFieldLength) {
        break;
      }
      dropped[index] = true;
      remainingLength -= entries.get(index).length();
      remainingCount--;
    }

    if (remainingCount == 0) {
      return null;
    }
    return joinArray(entries, dropped, (int) serializedLength(remainingCount, remainingLength));
  }

  private static long serializedLength(int count, long entryLengthSum) {
    return count == 0 ? 0 : 2L + entryLengthSum + (count - 1L);
  }

  private static String joinArray(List<String> entries, boolean[] dropped, int capacity) {
    StringBuilder out = new StringBuilder(capacity);
    out.append('[');
    boolean first = true;
    for (int i = 0; i < entries.size(); i++) {
      if (dropped != null && dropped[i]) {
        continue;
      }
      if (!first) {
        out.append(',');
      }
      out.append(entries.get(i));
      first = false;
    }
    out.append(']');
    return out.toString();
  }

  /** A scalar as its text, and anything with structure as JSON. */
  private static String asText(Object plainValue) {
    if (plainValue instanceof String
        || plainValue instanceof Boolean
        || plainValue instanceof Number) {
      return String.valueOf(plainValue);
    }
    return JSON.toJSONString(plainValue);
  }

  /**
   * The plain Java value behind an OpenTelemetry value: text for a scalar, a list or a map for a
   * structure, and Base64 for bytes, as OpenTelemetry encodes them in JSON.
   */
  private static Object plain(Object value) {
    if (value instanceof Value<?> otelValue) {
      return switch (otelValue.getType()) {
        case BYTES -> otelValue.asString();
        case KEY_VALUE_LIST -> fields((List<?>) otelValue.getValue());
        case ARRAY -> items((List<?>) otelValue.getValue());
        case EMPTY -> "";
        default -> otelValue.getValue();
      };
    }
    if (value instanceof List<?> list) {
      return isKeyValueList(list) ? fields(list) : items(list);
    }
    return value;
  }

  private static boolean isKeyValueList(List<?> list) {
    return !list.isEmpty() && list.get(0) instanceof KeyValue;
  }

  /** The entries of a key-value list as a map, in order. */
  private static Map<String, Object> fields(List<?> entries) {
    Map<String, Object> fields = new LinkedHashMap<>();
    for (Object entry : entries) {
      KeyValue keyValue = (KeyValue) entry;
      fields.put(keyValue.getKey(), plain(keyValue.getValue()));
    }
    return fields;
  }

  private static List<Object> items(List<?> values) {
    List<Object> items = new ArrayList<>(values.size());
    for (Object value : values) {
      items.add(plain(value));
    }
    return items;
  }
}
