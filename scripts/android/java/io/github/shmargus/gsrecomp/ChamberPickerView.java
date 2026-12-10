package io.github.shmargus.gsrecomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.SparseArray;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;

// One room's card in the Map's Treasure or Exits sheet (design §7): its one-line heading over the room's picture,
// with each of the card's rows numbered or lettered at its spot. The sheet's kit rows below the card are what a
// finger or the pad picks; the picture rings the pin of the row held or selected, and takes no touch of its own.
final class ChamberPickerView extends LinearLayout {
    private static final int WIDTH = 128, HEIGHT = 96;
    private final Picture picture;

    ChamberPickerView(Context context, CompanionSkin skin, short[] pictures, int index, String name, int size) {
        super(context);
        setOrientation(VERTICAL);
        int start = index * WIDTH * HEIGHT;
        Bitmap art = null;
        if (pictures != null && index >= 0 && start + WIDTH * HEIGHT <= pictures.length) {
            short[] pixels = Arrays.copyOfRange(pictures, start, start + WIDTH * HEIGHT);
            art = Bitmap.createBitmap(CompanionSkin.colors(pixels), WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        }
        TextView heading = CompanionKit.text(skin, context, size, false, 0);
        heading.setMaxLines(1);
        heading.setPadding(2 * size, 2 * size, 2 * size, size);
        skin.text(heading, name, false);
        addView(heading, -1, -2);
        picture = new Picture(context, skin, art, size);
        picture.setContentDescription(name);
        addView(picture, -1, -2);
    }

    // A row's spot on the picture with its tag (CompanionMapPanel.tagText); returns its pin's index here.
    int addPin(int x, int y, int tag) {
        picture.spots.add(new int[] {x, y, tag});
        picture.invalidate();
        return picture.spots.size() - 1;
    }

    // Rings pin `pin` (-1: none).
    void ring(int pin) {
        if (picture.ringed == pin) return;
        picture.ringed = pin;
        picture.invalidate();
    }

    private static final class Picture extends View {
        private final CompanionSkin skin;
        private final Bitmap art;
        private final int size;
        private final Paint paint = new Paint();
        private final Rect to = new Rect(), glyphTo = new Rect();
        private final SparseArray<Bitmap> glyphs = new SparseArray<>();
        final ArrayList<int[]> spots = new ArrayList<>();
        int ringed = -1;

        Picture(Context context, CompanionSkin skin, Bitmap art, int size) {
            super(context);
            this.skin = skin;
            this.art = art;
            this.size = size;
            paint.setFilterBitmap(false);
        }

        // The picture at the largest whole scale the column's width takes.
        private int zoom(int width) { return Math.max(1, width / WIDTH); }

        @Override protected void onMeasure(int w, int h) {
            int width = MeasureSpec.getSize(w);
            setMeasuredDimension(width, HEIGHT * zoom(width));
        }

        @Override protected void onDraw(Canvas canvas) {
            int z = zoom(getWidth()), left = (getWidth() - WIDTH * z) / 2;
            to.set(left, 0, left + WIDTH * z, HEIGHT * z);
            paint.setColor(0xff000000);
            canvas.drawRect(to, paint);
            paint.setColor(0xffffffff);
            if (art != null) canvas.drawBitmap(art, null, to, paint);
            int text = Math.max(1, size - 1);
            for (int i = 0; i < spots.size(); i++) {
                int[] spot = spots.get(i);
                if (spot[0] < 0) continue; // a row the picture does not place: no pin
                float x = left + (spot[0] + .5f) * z, y = (spot[1] + .5f) * z;
                String tag = CompanionMapPanel.tagText(spot[2]);
                float half = Math.max(5 * text, (skin.wordWidth(tag) * text) / 2f + 2 * text);
                if (i == ringed) {
                    paint.setColor(CompanionSkin.GOLD);
                    canvas.drawCircle(x, y, half + 3 * text, paint);
                }
                paint.setColor(0xff102632);
                canvas.drawCircle(x, y, half + text, paint);
                paint.setColor(i == ringed ? 0xffffc650 : 0xff47788b);
                canvas.drawCircle(x, y, half, paint);
                paint.setColor(0xffffffff);
                drawTag(canvas, tag, x, y + 4 * text, text);
            }
        }

        // The tag in the game font, centred on x with its baseline at y.
        private void drawTag(Canvas canvas, String tag, float x, float y, int scale) {
            float left = x - skin.wordWidth(tag) * scale / 2f;
            for (int i = 0; i < tag.length(); ++i) {
                char code = tag.charAt(i);
                Bitmap glyph = glyphs.get(code);
                if (glyph == null) {
                    glyph = skin.glyph(code, null);
                    glyphs.put(code, glyph);
                }
                int l = Math.round(left);
                glyphTo.set(l, Math.round(y) - 8 * scale, l + 8 * scale, Math.round(y));
                canvas.drawBitmap(glyph, null, glyphTo, paint);
                left += skin.wordWidth(Character.toString(code)) * scale;
            }
        }
    }
}
