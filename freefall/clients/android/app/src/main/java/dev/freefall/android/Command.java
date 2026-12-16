package dev.freefall.android;

import java.util.*;

/** Strict subset of Freefall's line grammar. Unsupported desktop commands fail closed. */
final class Command {
  final String verb;
  final List<String> a;
  final String raw;

  Command(String line) {
    raw = line;
    if (line.length() > 4096 || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0)
      throw new IllegalArgumentException("Invalid command");
    List<String> words = new ArrayList<>();
    StringBuilder b = new StringBuilder();
    boolean q = false, esc = false, active = false;
    for (char c : line.toCharArray()) {
      if (esc) {
        b.append(c == 'n' ? '\n' : c == 't' ? '\t' : c);
        esc = false;
        active = true;
      } else if (c == '\\' && q) esc = true;
      else if (c == '"') {
        q = !q;
        active = true;
      } else if (Character.isWhitespace(c) && !q) {
        if (active) {
          words.add(b.toString());
          b.setLength(0);
          active = false;
        }
      } else {
        b.append(c);
        active = true;
      }
    }
    if (q || esc) throw new IllegalArgumentException("Unclosed quote");
    if (active) words.add(b.toString());
    if (words.isEmpty()) throw new IllegalArgumentException("Empty command");
    verb = words.remove(0);
    a = words;
    validate();
  }

  void arity(int n) {
    if (a.size() != n) throw new IllegalArgumentException("Invalid " + verb + " arguments");
  }

  float num(int i) {
    float n = Float.parseFloat(a.get(i));
    if (!Float.isFinite(n)) throw new IllegalArgumentException("Invalid coordinate");
    return n;
  }

  void validate() {
    switch (verb) {
      case "click":
      case "double":
        arity(2);
        num(0);
        num(1);
        break;
      case "drag":
      case "scroll":
      case "highlight":
      case "inspect":
        arity(4);
        for (int i = 0; i < 4; i++) num(i);
        if ((verb.equals("highlight") || verb.equals("inspect")) && (num(2) <= 0 || num(3) <= 0))
          throw new IllegalArgumentException("Invalid dimensions");
        break;
      case "circle":
        arity(3);
        for (int i = 0; i < 3; i++) num(i);
        if (num(2) <= 0) throw new IllegalArgumentException("Invalid radius");
        break;
      case "arrow":
        arity(4);
        for (int i = 0; i < 4; i++) num(i);
        break;
      case "point":
        if (a.size() != 2 && a.size() != 3) throw new IllegalArgumentException("Invalid point");
        num(0);
        num(1);
        break;
      case "type":
        arity(1);
        if (a.get(0).length() > 2000) throw new IllegalArgumentException("Text too long");
        break;
      case "press":
        arity(1);
        if (!Arrays.asList("back", "escape", "esc", "home", "recents").contains(a.get(0)))
          throw new IllegalArgumentException("Unsupported Android key");
        break;
      case "wait":
        arity(1);
        if (num(0) < 0 || num(0) > 10000) throw new IllegalArgumentException("Invalid wait");
        break;
      case "say":
      case "done":
      case "note":
        arity(1);
        break;
      case "clear":
        arity(0);
        break;
      default:
        throw new IllegalArgumentException("Unsupported Android command: " + verb);
    }
  }

  boolean mutates() {
    return Arrays.asList("click", "double", "drag", "scroll", "type", "press").contains(verb);
  }
}
