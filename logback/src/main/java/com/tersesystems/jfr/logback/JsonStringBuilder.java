package com.tersesystems.jfr.logback;

// pattern: Functional Core

import com.alibaba.fastjson2.JSON;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.slf4j.Marker;
import org.slf4j.event.KeyValuePair;

final class JsonStringBuilder {

  private JsonStringBuilder() {}

  static String fromMap(Map<String, String> map, int maxFieldLength) {
    if (map == null || map.isEmpty()) return null;
    List<String> entries = new ArrayList<>(map.size());
    for (Map.Entry<String, String> entry : map.entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null) {
        continue;
      }
      entries.add(JSON.toJSONString(entry.getKey()) + ":" + JSON.toJSONString(entry.getValue()));
    }
    return joinBounded(entries, '{', '}', maxFieldLength);
  }

  static String fromKvPairs(List<KeyValuePair> pairs, int maxFieldLength) {
    if (pairs == null || pairs.isEmpty()) return null;
    List<String> entries = new ArrayList<>(pairs.size());
    for (KeyValuePair pair : pairs) {
      if (pair != null) {
        entries.add(JSON.toJSONString(pair));
      }
    }
    return joinBounded(entries, '[', ']', maxFieldLength);
  }

  static String fromMarkers(List<Marker> markers, int maxFieldLength) {
    if (markers == null || markers.isEmpty()) return null;
    List<String> entries = new ArrayList<>(markers.size());
    for (Marker marker : markers) {
      if (marker != null) {
        entries.add(JSON.toJSONString(marker.getName()));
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
