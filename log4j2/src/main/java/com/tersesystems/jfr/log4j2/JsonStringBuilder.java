package com.tersesystems.jfr.log4j2;

// pattern: Functional Core

import com.alibaba.fastjson2.JSON;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.message.MapMessage;
import org.apache.logging.log4j.message.Message;
import org.apache.logging.log4j.util.ReadOnlyStringMap;

final class JsonStringBuilder {

  private JsonStringBuilder() {}

  static String fromMap(ReadOnlyStringMap map, int maxFieldLength) {
    if (map == null || map.isEmpty()) return null;
    List<String> entries = new ArrayList<>(map.size());
    map.forEach(
        (key, value) -> {
          if (key == null || value == null) {
            return;
          }
          String text = value instanceof String s ? s : String.valueOf(value);
          entries.add(JSON.toJSONString(key) + ":" + JSON.toJSONString(text));
        });
    return joinBounded(entries, '{', '}', maxFieldLength);
  }

  /**
   * The entries of a {@link MapMessage} (including a {@code StructuredDataMessage}) as a JSON array
   * of {@code {"key":…,"value":…}} objects within {@code maxFieldLength}, or null when the message
   * is not a MapMessage or has no entries.
   */
  static String fromMapMessage(Message message, int maxFieldLength) {
    if (!(message instanceof MapMessage<?, ?> mapMessage)) {
      return null;
    }
    Map<String, ?> data = mapMessage.getData();
    if (data == null || data.isEmpty()) {
      return null;
    }
    List<String> entries = new ArrayList<>(data.size());
    for (Map.Entry<String, ?> entry : data.entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null) {
        continue;
      }
      String value = entry.getValue() instanceof String s ? s : String.valueOf(entry.getValue());
      Map<String, String> pair = new LinkedHashMap<>();
      pair.put("key", entry.getKey());
      pair.put("value", value);
      entries.add(JSON.toJSONString(pair));
    }
    return joinBounded(entries, '[', ']', maxFieldLength);
  }

  /** The marker and its parents as a JSON array of names, or null when there is no marker. */
  static String fromMarkers(Marker marker, int maxFieldLength) {
    if (marker == null) return null;
    List<String> entries = new ArrayList<>();
    entries.add(JSON.toJSONString(marker.getName()));
    if (marker.getParents() != null) {
      for (Marker parent : marker.getParents()) {
        if (parent != null) {
          entries.add(JSON.toJSONString(parent.getName()));
        }
      }
    }
    return joinBounded(entries, '[', ']', maxFieldLength);
  }

  /**
   * Joins serialized JSON entries inside {@code open}/{@code close} within {@code maxFieldLength}.
   * If all entries do not fit, drops the largest entries first (breaking ties by dropping later
   * entries) while preserving the original order of the remaining entries. Returns {@code null}
   * when no entries fit.
   */
  private static String joinBounded(
      List<String> entries, char open, char close, int maxFieldLength) {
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
      return join(entries, open, close, null, (int) fullLength);
    }

    Integer[] order = new Integer[count];
    for (int i = 0; i < count; i++) {
      order[i] = i;
    }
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
    return join(
        entries, open, close, dropped, (int) serializedLength(remainingCount, remainingLength));
  }

  private static long serializedLength(int count, long entryLengthSum) {
    return count == 0 ? 0 : 2L + entryLengthSum + (count - 1L);
  }

  private static String join(
      List<String> entries, char open, char close, boolean[] dropped, int capacity) {
    StringBuilder out = new StringBuilder(capacity);
    out.append(open);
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
    out.append(close);
    return out.toString();
  }
}
