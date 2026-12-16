package dev.freefall.android;

public final class CommandTest {
  static int count = 0;

  static void valid(String s, boolean mutates) {
    Command c = new Command(s);
    if (c.mutates() != mutates) throw new AssertionError(s);
    count++;
  }

  static void invalid(String s) {
    try {
      new Command(s);
    } catch (IllegalArgumentException e) {
      count++;
      return;
    }
    throw new AssertionError("Accepted: " + s);
  }

  public static void main(String[] args) {
    valid("click 100 200", true);
    valid("double 10 20", true);
    valid("drag 1 2 3 4", true);
    valid("scroll 100 200 0 120", true);
    valid("press home", true);
    valid("press escape", true);
    valid("type \"hello \\\"world\\\"\\nnext\"", true);
    valid("wait 10000", false);
    valid("say \"ok\"", false);
    valid("point 1 2 \"here\"", false);
    valid("done \"\"", false);
    for (String s :
        new String[] {
          "",
          "click 1",
          "click 1 2 right",
          "click NaN 2",
          "click Infinity 2",
          "type \"unclosed",
          "press cmd+l",
          "press return",
          "open \"Settings\"",
          "hold mouse",
          "type #1 \"secret\"",
          "wait -1",
          "wait 10001",
          "click 1 2\nclick 3 4",
          "clear extra",
          "circle 1 2 NaN"
        }) invalid(s);
    if (!new Command("type \"a\\nb\"").a.get(0).equals("a\nb"))
      throw new AssertionError("Unescape");
    System.out.println("PASS: " + count + " command validation cases and escaped text");
  }
}
