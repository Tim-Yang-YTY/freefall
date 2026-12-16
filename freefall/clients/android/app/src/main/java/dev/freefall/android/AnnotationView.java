package dev.freefall.android;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Non-interactive screen annotations in the planner's screenshot coordinates. */
final class AnnotationView extends View {
  final Command command;
  final int width, height;
  final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  String label = "";
  boolean note;
  int color = 0xFFFF6233, background = 0xDD15171C;

  AnnotationView(Context context, Command c, int w, int h) {
    super(context);
    command = c;
    width = w;
    height = h;
    setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  @Override
  protected void onDraw(Canvas canvas) {
    float sx = getWidth() / (float) width, sy = getHeight() / (float) height;
    canvas.save();
    canvas.scale(sx, sy);
    paint.setColor(color);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(3 / Math.max(sx, sy));
    paint.setStrokeCap(Paint.Cap.ROUND);
    float x = command.num(0), y = command.num(1);
    if (note) {
      paint.setStyle(Paint.Style.FILL);
      paint.setTextSize(17);
      String[] lines = label.split("\n", -1);
      float widest = 0;
      for (String line : lines) widest = Math.max(widest, paint.measureText(line));
      paint.setColor(background);
      canvas.drawRoundRect(
          x - 8,
          y - 20,
          Math.min(width - 4, x + widest + 10),
          y + Math.min(5, lines.length) * 22,
          8,
          8,
          paint);
      paint.setColor(color);
      for (int i = 0; i < Math.min(5, lines.length); i++)
        canvas.drawText(lines[i], x, y + i * 22, paint);
      canvas.restore();
      return;
    }
    switch (command.verb) {
      case "circle":
        canvas.drawCircle(x, y, command.num(2), paint);
        break;
      case "highlight":
      case "inspect":
        canvas.drawRoundRect(x, y, x + command.num(2), y + command.num(3), 6, 6, paint);
        break;
      case "arrow":
        float endX = command.num(2), endY = command.num(3);
        canvas.drawLine(x, y, endX, endY, paint);
        double angle = Math.atan2(endY - y, endX - x);
        float size = 18;
        canvas.drawLine(
            endX,
            endY,
            endX - size * (float) Math.cos(angle - .5),
            endY - size * (float) Math.sin(angle - .5),
            paint);
        canvas.drawLine(
            endX,
            endY,
            endX - size * (float) Math.cos(angle + .5),
            endY - size * (float) Math.sin(angle + .5),
            paint);
        break;
      default:
        canvas.drawCircle(x, y, 13, paint);
        if (command.a.size() > 2) {
          paint.setStyle(Paint.Style.FILL);
          paint.setTextSize(16);
          canvas.drawText(command.a.get(2), x + 18, y - 18, paint);
        }
    }
    if (!label.isEmpty()) {
      paint.setStyle(Paint.Style.FILL);
      paint.setTextSize(16);
      canvas.drawText(label, x + 18, y - 18, paint);
    }
    canvas.restore();
  }
}
