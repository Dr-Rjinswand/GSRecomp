package io.github.shmargus.gsrecomp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.IntConsumer;

// The Map on the lower screen (local/android/phase2.1/design.md §2-§10). The caption holds the place, or `< Back`
// while an overlay is open, and the tabs. Below it the room or world chart covers its 5/8 slot, still, with the
// party marker, pins and route over it. The side column holds the route card over the fixed Places, Treasure, Exits
// and End route buttons and the chart controls (Live), or an open sheet's list, or the Look column.
// Native owns the overlays: the snapshot's open sheet, and a negative location for a Look. The panel keeps the last
// sheet used, the request in flight, the pad's selection and the notices. While an overlay is open the Map has the pad.
final class CompanionMapPanel extends LinearLayout {
    // The side column's share of the pane, the same in every room and on the world chart so the
    // buttons stay put.
    private static final int COLUMN_SHARE_NUMERATOR = 3, COLUMN_SHARE_DENOMINATOR = 8; // was 72 game pixels at the column's text scale, and the chart as wide as its art
    private static final int MAX_ZOOM = 8;

    // The activity keeps the charts' zoom step and centre, in chart pixels, across display changes. The world
    // chart's are kept for the session, across picks, world loads and town visits (N9); a room's reset on entry.
    static final class Viewport {
        int zoom; // 0 until the chart is placed, which then picks the world chart's default
        float centerX = -1, centerY = -1;
        int location;
        private int worldZoom;
        private float worldX = -1, worldY = -1;

        void enter(int key) {
            if (location == key) return;
            if (world(location)) {
                worldZoom = zoom;
                worldX = centerX;
                worldY = centerY;
            }
            location = key;
            if (world(key)) {
                zoom = worldZoom;
                centerX = worldX;
                centerY = worldY;
            } else {
                zoom = 0;
                centerX = centerY = -1;
            }
        }

        static boolean world(int key) { return key >= 0 && (key >>> 16) == 2; }
    }

    // The native CompanionMapSnapshot (android_companion.h): the area, its chart and the party marker, the pins
    // and their labels, the route card (hint, step, bearing, state), the open sheet's rows and cards, the remaining
    // walk with the point where the current leg ends, and the answer to the last Map request.
    static final class Snapshot {
        // Map request actions (CompanionMapSnapshot::MapAction): 0 closes every overlay; CLOSE the top one; STOP
        // ends the route; PLACES, TREASURE, EXITS open that sheet; LOOK | n opens Look beyond Exits row n (its
        // action EXIT_ROW - n); a door pin's route on a Look chart looks one room further; GO_THERE routes to the
        // live room's doorway that began the Look chain.
        static final int CLOSE = -3, STOP = -4, PLACES = 3 << 16, TREASURE = -5, EXITS = -6, EXIT_ROW = -6, LOOK = 8 << 16,
                GO_THERE = 9 << 16;
        // The answer's outcome and reason (CompanionMapSnapshot::Outcome, Reason).
        static final int NO_ANSWER = 0, STARTED = 1, OPENED = 2, CLOSED = 3, REFUSED = 4, UNROUTABLE = 5;
        static final int NO_REASON = 0, TREASURE_REASON = 1, NO_DOOR_DESTINATION = 2, NO_NEXT_CHART = 3, WORLD_EXIT = 4,
                ROUTES_PENDING = 5;
        // `rows`: ROW_FIELDS ints per row (card, flags, picture x, y, tag) and the flags.
        static final int ROW_CARD = 0, ROW_FLAGS = 1, ROW_X = 2, ROW_Y = 3, ROW_TAG = 4, ROW_FIELDS = 5;
        static final int ROW_ROUTABLE = 1, ROW_CURRENT = 2, ROW_CROSSED = 4, ROW_UNEXPLORED = 8, ROW_LOOK = 16,
                ROW_JOURNAL = 32;
        // The `status` words native packs (CompanionMapSnapshot::StatusWord) and the free pad keys' bits.
        static final int ANSWER_OPENING = 0, ANSWER_ROUTE = 1, ANSWER_OUTCOME = 2, ANSWER_REASON = 3, ROUTE_STATE = 4,
                ROUTE_SET = 5, SHEET = 6, PAD_FREE_KEYS = 7, STATUS_WORDS = 8;
        static final int PAD_Y = 1, PAD_X = 2, PAD_L2 = 4, PAD_R2 = 8;
        // The route card's state (DestinationRouter::Progress::State).
        static final int IDLE = 0, REACHED = 1, WALK = 2, STUCK = 3, FINDING_FLOORS = 4, FINDING_ROAD = 5, EXPLORE = 6,
                ARRIVED = 7, NO_CROSSED_ROUTE = 8, NO_LANDING = 9, NO_CHART = 10, NO_ROUTE = 11, LEAVE = 12;

        final String area;
        final int location, x, y, facing;
        final Bitmap art;
        final int[] pins, pinTags;
        final String[] pinLabels;
        final String hint, step;
        final int bearing;
        final int[] actions; // the open sheet's rows' actions
        final String[] labels, chambers; // the rows' labels; the cards' headings
        final int[] rows, cardPictures, walk;
        final int stop; // the walk point the end dot marks; -1 for the last
        final short[] pictures;
        final int answerOpening, answerRoute, answer, reason, state, sheet, padFree;
        final boolean routeSet, treasureRoute; // a goal; a treasure's (its taking ends it: "Taken")
        final String answerText, sheetTitle, sheetNote;

        Snapshot(String area, int location, Bitmap art, int x, int y, int facing, int[] pins, int[] pinTags, String[] pinLabels,
                 String hint, String step, int bearing, int[] actions, String[] labels, String[] chambers,
                 int[] rows, int[] cardPictures, short[] pictures, int[] walk, int stop, int[] status, String answerText,
                 String sheetTitle, String sheetNote) {
            this.area = area;
            this.location = location;
            this.art = art;
            this.x = x;
            this.y = y;
            this.facing = facing;
            this.pins = pins;
            this.pinTags = pinTags;
            this.pinLabels = pinLabels;
            this.hint = hint;
            this.step = step;
            this.bearing = bearing;
            this.actions = actions;
            this.labels = labels;
            this.chambers = chambers;
            this.rows = rows;
            this.cardPictures = cardPictures;
            this.pictures = pictures;
            this.walk = walk;
            this.stop = stop;
            answerOpening = status[ANSWER_OPENING];
            answerRoute = status[ANSWER_ROUTE];
            answer = status[ANSWER_OUTCOME];
            reason = status[ANSWER_REASON];
            state = status[ROUTE_STATE];
            routeSet = status[ROUTE_SET] != 0;
            treasureRoute = status[ROUTE_SET] == 2;
            sheet = status[SHEET];
            padFree = status[PAD_FREE_KEYS];
            this.answerText = answerText;
            this.sheetTitle = sheetTitle;
            this.sheetNote = sheetNote;
        }

        static final Snapshot NONE = new Snapshot("", 0, null, -1, -1, -1, new int[0], new int[0], new String[0], "", "", -1,
                new int[0], new String[0], new String[0], new int[0], new int[0], null, new int[0], -1,
                new int[STATUS_WORDS], "", "", "");
    }

    private static final int CHEST = 0, ENTRANCE = 2, CROSSED = 3, CROSSED_ENTRANCE = 4, WORLD_ENTRANCE = 5;
    private static final int GUIDE_PIN = 8, CHEST_BEARING = 16, GUIDED_EXIT = 32, PIN_KIND_MASK = GUIDE_PIN - 1;
    static final int LETTER_TAG = 1 << 16; // CompanionMapSnapshot::LetterTag
    private static final int ARRIVED = 8;
    // The sheets in L1/R1 order.
    private static final int[] SHEETS = {Snapshot.PLACES, Snapshot.TREASURE, Snapshot.EXITS};
    // A request's answer waits this long; a notice and a taken treasure's card show this long; the dots step.
    private static final long ANSWER_MS = 1000, NOTICE_MS = 3000, TAKEN_MS = 3000, DOTS_MS = 400;
    // The Look column's two buttons as pad items after the chart's door pins.
    private static final int LOOK_LIVE = -2, LOOK_GO = -3;

    private final CompanionSkin skin;
    private final Viewport viewport;
    private final CompanionKit.Tabs tabs;
    // Sizes from the integer fit: the caption's text scale, the column's, and the touch size.
    private int scale, small, touch, paneWidth, paneHeight;

    // What the game sent last.
    private String area = "";
    private int location;
    private Bitmap image;
    private Bitmap lastArt; // the last chart shown, and its key: a fade in that room shows it dimmed (§9)
    private int lastArtKey;
    private int markerX = -1, markerY = -1, markerFacing;
    private int[] pins = {}, pinTags = {};
    private String[] pinLabels = {};
    private Snapshot menu = Snapshot.NONE;
    private int doorCount, guidePin = -1;

    // Set by CompanionView: CompanionGame releases the directions the game holds as pad focus starts; the World
    // Map's "Treasure in other places" row turns to the Journal's Treasure page.
    Runnable focusStarted, toJournal;

    // A Map request in flight: the snapshot it named and its route, until native answers both or ANSWER_MS pass.
    private static final class Pending {
        final int seen, route, pin;
        final String label; // a route's target, which the card shows while it is sought; null for other requests
        final boolean opens; // a sheet or a Look: the pad's focus starts at once

        Pending(int seen, int route, String label, int pin, boolean opens) {
            this.seen = seen;
            this.route = route;
            this.label = label;
            this.pin = pin;
            this.opens = opens;
        }
    }

    private Pending pending;
    private int lastSheet = Snapshot.PLACES; // Y opens it
    private boolean focus; // the Map has the pad (design §5)
    // The overlays were closed by leaving the Map, a battle or host input, and native has yet to agree: Live shows,
    // and each new snapshot that still has one is asked again to close (`dismissAsked`: the last it named).
    private boolean dismissed;
    private int dismissAsked;
    private int heldPin = -1, padPin = -1; // the chart pin under a finger or a held row, and the pad's: ringed, named
    private int selected = -1, selectedCell; // the pad's row (Sheet) or item (Look), and the row's cell (1: Look)
    private int sheetSelected = -1, sheetCell; // the sheet's row and cell under a Look
    private int heldRow = -1; // a row under a finger: the rows wait for it
    private boolean rowsWaiting;
    private final ArrayList<String> lookDoors = new ArrayList<>(); // the doorway letters of the Look chain
    private int failureNoticed = -1; // the failure state whose notice was given
    private boolean routeWas, treasureWas, endAsked;
    private String goalWas = "", taken;
    private long takenUntil;
    private int axisDirection;
    private float panX, panY; // the right stick
    private long zoomedAt;
    private int zoomedStep, triggerHeld; // the last zoom's step; the trigger axis held (-1 L2, 1 R2, 0 none)

    private LinearLayout caption, liveColumn, overlayColumn, card, controls, lookButtons;
    private TextView place, back, goal, state, notice, veil, heading, sub, empty, strip;
    private TextView places, treasure, exits, end, centre, zoomOut, zoomIn, liveMap, goThere;
    private Sign sign;
    private Chart chart;
    private CompanionScrollView scroll;
    private LinearLayout list;
    private int captionFit = -1; // the caption's fit (logged when it changes): button side and place lines
    // The rows shown: each row's main cell and Look cell (null: none), its card picture and pin there.
    private final ArrayList<View> rowCells = new ArrayList<>(), lookCells = new ArrayList<>();
    private final ArrayList<ChamberPickerView> rowCards = new ArrayList<>();
    private final ArrayList<Integer> rowCardPins = new ArrayList<>();
    private int[] shownActions, shownRows, shownPictureIndex;
    private String[] shownLabels, shownChambers;
    private short[] shownPictures;
    private int shownSheet;
    private boolean busyShown;

    private final Runnable answerTimeout = () -> {
        if (pending == null) return;
        pending = null;
        notice(word("The map changed. Tap again."));
        updateFocus();
        render();
    };
    private final Runnable hideNotice = () -> { if (notice != null) notice.setVisibility(GONE); };
    private final Runnable dots = new Runnable() {
        @Override public void run() {
            if (!busyShown || !isShown()) {
                busyShown = false;
                return;
            }
            render();
            postDelayed(this, DOTS_MS);
        }
    };
    // A held stick or hat direction repeats as a held D-pad key does (§5).
    private final Runnable stickRepeat = new Runnable() {
        @Override public void run() {
            if (!focus || axisDirection == 0 || !isShown()) return;
            move(Integer.signum(axisDirection), Math.abs(axisDirection) == 2);
            postDelayed(this, ViewConfiguration.getKeyRepeatDelay());
        }
    };
    private final Runnable panTick = new Runnable() {
        @Override public void run() {
            if (!focus || chart == null || panX == 0 && panY == 0) return;
            chart.panBy(panX * 6 * scale, panY * 6 * scale);
            postDelayed(this, 16);
        }
    };

    CompanionMapPanel(Context context, CompanionSkin skin, Viewport viewport, CompanionKit.Tabs tabs) {
        super(context);
        this.skin = skin;
        this.viewport = viewport;
        this.tabs = tabs;
        setOrientation(VERTICAL);
        setMotionEventSplittingEnabled(false);
        setBackgroundColor(skin.palette[7]);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        int fit = CompanionKit.fit(width, height);
        if (fit != scale || width != paneWidth || height != paneHeight) {
            scale = fit;
            paneWidth = width;
            paneHeight = height;
            build();
        }
        fitCaption(width);
        super.onMeasure(widthSpec, heightSpec);
    }

    // The place's whole name, as Journal's caption: the buttons' side padding steps down the kit's clear ladder (6, 5
    // per text pixel keep text off the frame's bevel) until the place fits its column on one line; a longer name then
    // takes two lines at the same size, broken at a word. The text and the touch height stay, and the tabs keep their
    // natural width: the goal is in the route card, so no name or goal moves them (X3).
    // Two lines step the padding again from 6, so they keep the widest padding whose column holds both lines and
    // every word (a word never breaks inside). On a pane too narrow for that (below about 260 px with Town) the last
    // step takes the lines the name needs, so no word is hidden. `< Back` stands over the place while an overlay is
    // open, so the caption keeps its height in every state.
    private void fitCaption(int width) {
        if (caption == null) return;
        int[] sides = Arrays.copyOf(CompanionKit.clear(small), 4); // was sides(small), 3: no 5, a long name fell to 4
        // One line only at the clear sides (6, 5); a longer name takes two lines from 6 (was one line down to 3:
        // Road to Babi Lighthouse put the tab text on the bevel).
        int one = 2, i = 0, column = 0, need = 0, lines = 1;
        for (; i < one + sides.length; i++) {
            int side = sides[i < one ? i : i - one];
            CompanionKit.padControls(caption, side, null);
            column = width - caption.getPaddingLeft() - caption.getPaddingRight();
            for (int c = 0; c < caption.getChildCount(); c++) {
                View child = caption.getChildAt(c);
                if (child instanceof TextView && child.getVisibility() != GONE) column -= natural(child);
            }
            int room = column - place.getPaddingLeft() - place.getPaddingRight();
            if (i < one) {
                // From the text: a TextView measured unbounded reports its last layout's width, the old place's.
                need = (int) Math.ceil(Layout.getDesiredWidth(place.getText(), place.getPaint()));
                if (need <= room) break;
            } else if ((lines = lines(Math.max(1, room))) <= 2 || i == one + sides.length - 1) break;
        }
        int base = Math.max(touch, 18 * scale);
        if (place.getMaxLines() != lines) place.setMaxLines(lines);
        int any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        place.measure(MeasureSpec.makeMeasureSpec(Math.max(0, column), MeasureSpec.EXACTLY), any); // its lines there
        int tall = Math.max(base, place.getMeasuredHeight() + 2 * scale);
        if (caption.getMinimumHeight() != tall) caption.setMinimumHeight(tall);
        int fit = (tabs.townOpen() ? 1000 : 0) + Math.min(lines, 99) * 10 + i;
        if (fit != captionFit) {
            captionFit = fit;
            Log.d("GSRMap", "caption" + (tabs.townOpen() ? " with Town" : "") + ": side " + sides[i < one ? i : i - one] / small +
                    ", place " + need + " of " + column + " less its inset, lines " + lines);
        }
    }

    // The lines of the place broken as its TextView breaks it (at least two), or more than any pane offers when a
    // word is wider than the room.
    private int lines(int room) {
        StaticLayout layout = layout(place, room);
        for (int line = 0; line < layout.getLineCount(); line++) if (layout.getLineMax(line) > room) return 99; // without a trailing space
        return Math.max(2, layout.getLineCount());
    }

    // A view's text broken as the view breaks it at `room`.
    private static StaticLayout layout(TextView view, int room) {
        CharSequence text = view.getText();
        return StaticLayout.Builder.obtain(text, 0, text.length(), view.getPaint(), room)
                .setIncludePad(view.getIncludeFontPadding()).setBreakStrategy(view.getBreakStrategy())
                .setHyphenationFrequency(view.getHyphenationFrequency()).build();
    }

    private static int natural(View view) { return CompanionKit.natural(view); }

    private void build() {
        removeAllViews();
        Context c = getContext();
        small = CompanionKit.small(scale);
        touch = CompanionKit.touch(c, scale);
        shownActions = null;
        rowCells.clear();
        lookCells.clear();
        rowCards.clear();
        rowCardPins.clear();
        int columnWidth = paneWidth * COLUMN_SHARE_NUMERATOR / COLUMN_SHARE_DENOMINATOR;

        // The caption: the place, or `< Back` over it while an overlay is open (the battle panel's corner Back).
        caption = line();
        caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setMinimumHeight(Math.max(touch, 18 * scale));
        caption.setPadding(4 * scale, 0, 0, 0);
        addView(caption, -1, -2);
        FrameLayout names = new FrameLayout(c);
        caption.addView(names, new LayoutParams(0, -2, 1));
        place = text(false, scale);
        place.setAccessibilityHeading(true);
        place.setMaxLines(1); // fitCaption gives a name too long for one line two, at the same size
        place.setPadding(0, 0, 4 * scale, 0); // the title's inset (the caption's left) before the first button
        names.addView(place, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        back = text(true, small);
        back.setMinWidth(0); // the Button style's 88dp floor (C0050)
        back.setMinimumWidth(0);
        say(back, skin.back, false);
        back.setContentDescription(skin.back);
        CompanionTouch.hostPress(back, () -> overlayOpen() ? snapshot() : 0, null, this::closeTop, null);
        names.addView(back, new FrameLayout.LayoutParams(-2, touch, Gravity.START | Gravity.CENTER_VERTICAL));
        tabs.add(caption, CompanionView.Tab.Map, skin, () -> text(true, small), touch, () -> 1, scale); // Tabs.add clears the 88dp floor

        // The body: the chart and the side column, under the host-input veil; a notice over the chart's foot.
        FrameLayout bodyFrame = new FrameLayout(c);
        addView(bodyFrame, new LayoutParams(-1, 0, 1));
        LinearLayout body = line();
        bodyFrame.addView(body, -1, -1);
        chart = new Chart(c);
        body.addView(chart, new LayoutParams(0, -1, 1));
        LinearLayout side = column();
        side.setPadding(scale, 0, scale, 2 * scale); // was 2 * scale at the sides: Change destination needs the width
        body.addView(side, new LayoutParams(columnWidth, -1));

        veil = text(false, small);
        veil.setGravity(Gravity.CENTER);
        veil.setBackgroundColor(0x99000000 | (skin.palette[3] & 0xffffff));
        say(veil, word("The game's menu has the controls"), false);
        veil.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) notice(word("The game's menu has the controls"));
            return true;
        });
        veil.setVisibility(GONE);
        bodyFrame.addView(veil, -1, -1);
        // A framed message box across the chart's foot, two lines at most; a tap passes through it.
        notice = text(false, small);
        notice.setBackground(skin.frame(c, false));
        notice.setGravity(Gravity.CENTER);
        notice.setPadding(6 * small, 4 * small, 6 * small, 4 * small);
        notice.setMaxLines(2);
        notice.setVisibility(GONE);
        FrameLayout.LayoutParams foot = new FrameLayout.LayoutParams(paneWidth - columnWidth - 4 * scale, -2,
                Gravity.BOTTOM | Gravity.START);
        foot.setMargins(2 * scale, 0, 2 * scale, 2 * scale);
        bodyFrame.addView(notice, foot);

        // Live: the route card, then the fixed buttons and the chart controls anchored to the column's foot (§2).
        liveColumn = column();
        side.addView(liveColumn, new LayoutParams(-1, -1));
        card = column();
        card.setPadding(2 * scale, 2 * scale, 2 * scale, 2 * scale);
        liveColumn.addView(card, new LayoutParams(-1, 0, 1));
        goal = text(false, small);
        goal.setMaxLines(2);
        card.addView(goal, -1, -2);
        LinearLayout stateLine = line();
        card.addView(stateLine, -1, -2);
        sign = new Sign(c);
        LayoutParams signSize = new LayoutParams(10 * small, 10 * small);
        signSize.gravity = Gravity.TOP;
        stateLine.addView(sign, signSize);
        state = text(false, small);
        state.setMaxLines(6);
        stateLine.addView(state, new LayoutParams(0, -2, 1));
        places = button(liveColumn, word("Places"), seen -> openSheet(seen, Snapshot.PLACES));
        treasure = button(liveColumn, skin.treasure, seen -> openSheet(seen, Snapshot.TREASURE));
        exits = button(liveColumn, word("Exits"), seen -> openSheet(seen, Snapshot.EXITS));
        end = button(liveColumn, word("End route"), this::endRoute);
        controls = line();
        liveColumn.addView(controls, new LayoutParams(-1, touch));
        centre = control(word("Centre"), skin.centerOnParty, () -> {
            centerOnParty();
            chart.place();
        });
        zoomOut = control("-", skin.zoomOut, () -> chart.zoomTo(viewport.zoom - 1, chart.getWidth() / 2f, chart.getHeight() / 2f));
        zoomIn = control("+", skin.zoomIn, () -> {
            boolean first = viewport.zoom == 1;
            chart.zoomTo(viewport.zoom + 1, chart.getWidth() / 2f, chart.getHeight() / 2f);
            if (first && hasPartyMarker()) { // the first step in centres on the party, after the zoom has moved the centre
                centerOnParty();
                chart.place();
            }
        });

        // An overlay: its one-line heading, the sheet's list (or the Look's room), the Look's buttons, the key strip.
        overlayColumn = column();
        overlayColumn.setVisibility(GONE);
        side.addView(overlayColumn, new LayoutParams(-1, -1));
        heading = text(false, small);
        heading.setMaxLines(2); // a long title keeps its count; no ellipsis (a game-font span measures replaced characters)
        heading.setAccessibilityHeading(true);
        heading.setPadding(2 * scale, scale, 2 * scale, scale);
        overlayColumn.addView(heading, -1, -2);
        FrameLayout listArea = new FrameLayout(c);
        overlayColumn.addView(listArea, new LayoutParams(-1, 0, 1));
        scroll = new CompanionScrollView(c);
        scroll.setFocusable(false);
        scroll.rows(skin, scale);
        listArea.addView(scroll, -1, -1);
        list = column();
        scroll.addView(list, -1, -2);
        empty = text(false, small);
        empty.setGravity(Gravity.CENTER);
        listArea.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        sub = text(false, small);
        sub.setPadding(2 * scale, scale, 2 * scale, scale);
        listArea.addView(sub, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        lookButtons = column();
        overlayColumn.addView(lookButtons, -1, -2);
        liveMap = button(lookButtons, skin.liveMap, this::closeAll);
        goThere = button(lookButtons, word("Go there"), this::goThere);
        strip = text(false, small);
        strip.setMaxLines(1);
        strip.setGravity(Gravity.CENTER);
        say(strip, word("A Go  B Back  X End"), false);
        overlayColumn.addView(strip, -1, -2);
        render();
    }

    // A fixed column button at the kit's touch height; a press names the snapshot at finger-down (C0037).
    private TextView button(LinearLayout column, String label, IntConsumer up) {
        TextView button = text(true, small);
        say(button, label, false);
        button.setContentDescription(label);
        CompanionTouch.hostPress(button, () -> CompanionKit.free() == 0 ? 0 : snapshot(), null, up, null);
        LayoutParams at = new LayoutParams(-1, touch);
        at.topMargin = scale;
        column.addView(button, at);
        return button;
    }

    // A chart control in the controls row: Centre, - or +. Its slot stays when it does not apply (§2).
    private TextView control(String label, String description, Runnable action) {
        TextView button = text(true, small);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(2 * small, 0, 2 * small, 0);
        say(button, label, false);
        button.setContentDescription(description);
        CompanionTouch.hostPress(button, CompanionKit::free, null, seen -> action.run(), null);
        controls.addView(button, new LayoutParams(0, touch, label.length() > 1 ? 2 : 1));
        return button;
    }

    private LinearLayout line() { return CompanionKit.line(getContext()); }

    private LinearLayout column() { return CompanionKit.column(getContext()); }

    private TextView text(boolean control, int size) { return CompanionKit.text(skin, getContext(), size, control, touch); }

    // The game font only: a done mark becomes ink, and an ellipsis three stops.
    private void say(TextView view, String value, boolean selected) {
        skin.row(view, value.replace("…", "..."), selected);
    }

    private static String word(String english) { return CompanionGame.translate(english); }

    private static int snapshot() { return CompanionView.mapSnapshot; }

    private boolean free(int key) { return (menu.padFree & key) != 0; }

    // A sheet open (also under a Look) or a Look, unless dismissed, or a target picked from it is in flight (the
    // card shows it sought and the game has the pad; a refusal brings the overlay back, §6).
    private boolean overlayOpen() {
        return !dismissed && (pending == null || pending.label == null) && (menu.sheet != 0 || looking());
    }

    private boolean looking() { return location < 0 && image != null; }

    private boolean world() {
        int key = location < 0 ? ~location : location;
        return (key >>> 16) == 2 && image != null;
    }

    private static boolean failure(int state) {
        switch (state) {
        case Snapshot.STUCK: case Snapshot.EXPLORE: case Snapshot.NO_CROSSED_ROUTE: case Snapshot.NO_LANDING:
        case Snapshot.NO_CHART: case Snapshot.NO_ROUTE: case Snapshot.LEAVE:
            return true;
        default:
            return false;
        }
    }

    void show(Snapshot next) {
        int key = next.location, x = next.x, y = next.y;
        Bitmap art = next.art;
        boolean changedRoom = key != location;
        boolean resized = art == null || image == null || art.getWidth() != image.getWidth() || art.getHeight() != image.getHeight();
        boolean moved = !changedRoom && x >= 0 && (x != markerX || y != markerY);
        if (!next.area.equals(area)) requestLayout(); // the caption refits the new place in onMeasure
        area = next.area;
        location = key;
        image = art;
        if (art != null) {
            lastArt = art;
            lastArtKey = key;
        }
        markerX = x;
        markerY = y;
        markerFacing = next.facing;
        pins = next.pins;
        pinTags = next.pinTags;
        pinLabels = next.pinLabels;
        int doors = 0;
        while (doors < pinLabels.length && (kind(doors) & PIN_KIND_MASK) != CHEST) ++doors;
        doorCount = doors;
        Snapshot was = menu;
        menu = next;
        if (changedRoom) heldPin = padPin = -1;
        if (next.sheet != 0) lastSheet = next.sheet;
        if (!looking() && (pending == null || !pending.opens)) lookDoors.clear();
        if (next.sheet == 0) shownSheet = 0;
        boolean wasLooking = was.location < 0 && was.art != null;
        if (looking() && (!wasLooking || changedRoom)) {
            // A Look opens on its first item; Back to the sheet finds the row it was opened from.
            if (!wasLooking) {
                sheetSelected = selected;
                sheetCell = selectedCell;
            }
            selected = 0;
        } else if (wasLooking && !looking() && next.sheet != 0 && was.sheet == next.sheet) {
            selected = sheetSelected;
            selectedCell = sheetCell;
        } else if (was.sheet != next.sheet || looking() != wasLooking) selected = -1;
        if (dismissed && next.sheet == 0 && !looking()) dismissed = false;
        else if (dismissed && snapshot() != 0 && snapshot() != dismissAsked) {
            dismissAsked = snapshot();
            CompanionView.requestMap(dismissAsked, location, 0);
        }
        answer(next);
        // A failure's text shows once as a notice when the route first fails (§6).
        if (failure(next.state) && !next.step.isEmpty()) {
            if (failureNoticed != next.state && !next.hint.isEmpty()) notice(next.hint);
            failureNoticed = next.state;
        } else failureNoticed = -1;
        // A treasure route that ends of itself in its place: its treasure was taken (§6).
        if (routeWas && !next.routeSet && treasureWas && !endAsked && !changedRoom && pending == null) {
            taken = word("Taken:") + " " + goalWas;
            takenUntil = SystemClock.uptimeMillis() + TAKEN_MS;
            postDelayed(this::render, TAKEN_MS + 10);
        }
        if (next.routeSet && !next.step.isEmpty()) goalWas = next.step;
        if (!next.routeSet) endAsked = false;
        routeWas = next.routeSet;
        treasureWas = next.treasureRoute;
        updateFocus();
        if (scale == 0) return;
        render();
        if (resized || changedRoom) chart.requestLayout();
        else if (moved) chart.follow();
        else chart.invalidate();
    }

    // The answer to the request in flight, once native names its snapshot and route (§6).
    private void answer(Snapshot next) {
        Pending asked = pending;
        if (asked == null || next.answer == Snapshot.NO_ANSWER || next.answerOpening != asked.seen
                || next.answerRoute != asked.route)
            return;
        pending = null;
        removeCallbacks(answerTimeout);
        switch (next.answer) {
        case Snapshot.REFUSED: case Snapshot.UNROUTABLE:
            notice(next.answer == Snapshot.REFUSED ? word("The map changed. Tap again.")
                    : !next.answerText.isEmpty() ? next.answerText : reasonText(next.reason));
            // A Look not opened leaves the chain as it was.
            boolean sheet = asked.route == Snapshot.PLACES || asked.route == Snapshot.TREASURE || asked.route == Snapshot.EXITS;
            if (asked.opens && !sheet && !lookDoors.isEmpty()) lookDoors.remove(lookDoors.size() - 1);
            break;
        case Snapshot.STARTED:
            // A target picked from a sheet: the sheet closes and the pad returns (§3).
            if (next.sheet != 0) send(snapshot(), 0, asked.label, asked.pin, false); // the card stays in flight
            break;
        default:
            break;
        }
    }

    private static String reasonText(int reason) {
        switch (reason) {
        case Snapshot.NO_DOOR_DESTINATION: return word("No destination for this doorway");
        case Snapshot.NO_NEXT_CHART: return word("No chart of the next room");
        case Snapshot.WORLD_EXIT: return word("Out to the World Map");
        case Snapshot.ROUTES_PENDING: return word("Finding route...");
        default: return word("The map changed. Tap again.");
        }
    }

    // Pad focus follows the overlays (and an open request in flight); the game gets the pad back when it ends.
    private void updateFocus() {
        boolean next = isShown() && !CompanionTouch.hostOwnsInput()
                && (overlayOpen() || pending != null && pending.opens);
        CompanionGame.mapOverlayOpen = next;
        if (next == focus) return;
        focus = next;
        if (next) {
            if (focusStarted != null) focusStarted.run();
        } else {
            if (pending == null || pending.label == null) selected = -1; // a pick in flight: kept for a refusal
            padPin = -1;
            axisDirection = 0;
            panX = panY = 0;
        }
    }

    // Fills the caption and the column from the last snapshot. Rows are rebuilt only when they change.
    private void render() {
        if (scale == 0) return;
        boolean overlay = overlayOpen(), look = looking();
        CompanionKit.set(skin, place, area, false);
        place.setVisibility(overlay ? INVISIBLE : VISIBLE);
        back.setVisibility(overlay ? VISIBLE : GONE);
        liveColumn.setVisibility(overlay ? GONE : VISIBLE);
        overlayColumn.setVisibility(overlay ? VISIBLE : GONE);
        veil.setVisibility(CompanionTouch.hostOwnsInput() ? VISIBLE : GONE);
        boolean busy;
        if (!overlay) busy = showCard();
        else if (look) busy = showLook();
        else busy = showSheet();
        if (busy && !busyShown) postDelayed(dots, DOTS_MS);
        busyShown = busy;
        guidePin = guidedPin();
        updateButtons();
        updateSelection();
    }

    // "Finding route" and its three dots, one more each DOTS_MS.
    private static String busy(String text) {
        String bare = text.replace("…", "...");
        while (bare.endsWith(".")) bare = bare.substring(0, bare.length() - 1);
        int count = (int) (SystemClock.uptimeMillis() / DOTS_MS % 4);
        return bare + "...".substring(0, count);
    }

    private static boolean searching(String text) { return text.endsWith("...") || text.endsWith("…"); }

    // The route card (§2, §6). Returns whether it shows a busy state.
    private boolean showCard() {
        String goalText, line;
        int ink = CompanionSkin.WHITE, mark = -1;
        boolean muted = false, attention = false, isBusy = false;
        if (pending != null && pending.label != null) {
            goalText = pending.label;
            line = busy(word("Finding route"));
            isBusy = true;
        } else if (menu.step.isEmpty() && taken != null && SystemClock.uptimeMillis() < takenUntil) {
            goalText = taken;
            line = "";
        } else if (menu.step.isEmpty()) {
            goalText = word("No route");
            line = word("Tap a pin, or pick from a list");
            muted = true;
        } else {
            goalText = menu.step;
            int s = menu.state;
            if (s == Snapshot.FINDING_ROAD || s == Snapshot.FINDING_FLOORS) {
                line = busy(menu.hint.isEmpty() ? word("Finding route") : menu.hint);
                isBusy = true;
            } else if (menu.bearing == ARRIVED) {
                mark = ARRIVED;
                line = menu.hint.isEmpty() ? word("Arrived") : menu.hint;
            } else if (failure(s)) {
                attention = true;
                ink = CompanionSkin.RED;
                line = "! " + menu.hint;
            } else {
                mark = menu.bearing;
                line = menu.hint;
            }
        }
        skin.text(goal, goalText.replace("…", "..."), muted ? CompanionSkin.WHITE : CompanionSkin.GOLDEN);
        goal.setAlpha(muted ? .6f : 1f);
        skin.text(state, line.replace("…", "..."), ink);
        state.setVisibility(line.isEmpty() ? GONE : VISIBLE);
        sign.point(mark);
        sign.setVisibility(mark >= 0 ? VISIBLE : GONE);
        if ((card.getBackground() != null) != attention) card.setBackground(attention ? skin.new Cell(8 * small, true) : null);
        // A screen reader hears the drawn mark as the glyph it replaces.
        state.setContentDescription(mark == ARRIVED ? CompanionSkin.DONE + line
                : mark >= 0 && mark < SAID_BEARINGS.length ? SAID_BEARINGS[mark] + line : null);
        return isBusy;
    }

    // Eighths of a turn clockwise from east, as native CompanionMapSnapshot::bearing counts them.
    private static final String[] SAID_BEARINGS = {"→ ", "↘ ", "↓ ", "↙ ", "← ", "↖ ", "↑ ", "↗ "};

    // The Look column (§3): which doorway it looks beyond, the room's name and its note, Live map and Go there.
    private boolean showLook() {
        String door = lookDoors.isEmpty() ? "" : lookDoors.get(lookDoors.size() - 1);
        CompanionKit.set(skin, heading, door.isEmpty() ? word("Look") : word("Beyond door") + " " + door, false);
        scroll.setVisibility(GONE);
        empty.setVisibility(GONE);
        sub.setVisibility(VISIBLE);
        lookButtons.setVisibility(VISIBLE);
        String note = menu.hint.isEmpty() ? area : area + "\n" + menu.hint;
        CompanionKit.set(skin, sub, note.replace("…", "..."), false);
        return false;
    }

    // The open sheet (§7, §9): its heading, its cards and rows, or its empty or searching text.
    private boolean showSheet() {
        String title = !menu.sheetTitle.isEmpty() ? menu.sheetTitle
                : menu.sheet == Snapshot.TREASURE ? skin.treasure : menu.sheet == Snapshot.EXITS ? word("Exits") : word("Places");
        CompanionKit.set(skin, heading, title, false);
        sub.setVisibility(GONE);
        lookButtons.setVisibility(GONE);
        scroll.setVisibility(VISIBLE);
        boolean opened = shownSheet != menu.sheet;
        boolean changed = opened || shownActions == null || !Arrays.equals(menu.actions, shownActions)
                || !Arrays.equals(menu.labels, shownLabels) || !Arrays.equals(menu.rows, shownRows)
                || !Arrays.equals(menu.chambers, shownChambers) || !Arrays.equals(menu.cardPictures, shownPictureIndex)
                || menu.pictures != shownPictures;
        if (changed && heldRow >= 0 && !opened) rowsWaiting = true; // a finger is on a row: it waits for the lift
        else if (changed) buildRows(opened);
        int targets = 0; // the rows but the Journal link: none shows the empty text beside it
        for (int i = 0; i < menu.actions.length; i++) if ((field(i, Snapshot.ROW_FLAGS) & Snapshot.ROW_JOURNAL) == 0) targets++;
        boolean none = targets == 0;
        boolean isBusy = none && searching(menu.sheetNote);
        empty.setVisibility(none ? VISIBLE : GONE);
        if (none) {
            String note = menu.sheetNote.isEmpty() ? word("Nothing here") : menu.sheetNote;
            skin.text(empty, isBusy ? busy(note) : note, CompanionSkin.WHITE);
        }
        return isBusy;
    }

    private int field(int row, int which) {
        int at = row * Snapshot.ROW_FIELDS + which;
        return at < menu.rows.length ? menu.rows[at] : which == Snapshot.ROW_CARD ? -1 : 0;
    }

    private void buildRows(boolean opened) {
        int keep = !opened && selected >= 0 && shownActions != null && selected < shownActions.length ? shownActions[selected] : 0;
        rowsWaiting = false;
        shownSheet = menu.sheet;
        shownActions = menu.actions;
        shownLabels = menu.labels;
        shownRows = menu.rows;
        shownChambers = menu.chambers;
        shownPictureIndex = menu.cardPictures;
        shownPictures = menu.pictures;
        list.removeAllViews();
        rowCells.clear();
        lookCells.clear();
        rowCards.clear();
        rowCardPins.clear();
        int lastCard = Integer.MIN_VALUE, current = -1;
        ChamberPickerView picture = null;
        for (int i = 0; i < menu.actions.length; i++) {
            int cardIndex = field(i, Snapshot.ROW_CARD), flags = field(i, Snapshot.ROW_FLAGS);
            if (cardIndex != lastCard) {
                lastCard = cardIndex;
                picture = null;
                if (cardIndex >= 0 && cardIndex < menu.chambers.length) {
                    int art = cardIndex < menu.cardPictures.length ? menu.cardPictures[cardIndex] : -1;
                    if (art >= 0 && menu.pictures != null) {
                        picture = new ChamberPickerView(getContext(), skin, menu.pictures, art, menu.chambers[cardIndex], small);
                        LayoutParams at = new LayoutParams(-1, -2);
                        at.topMargin = 2 * scale;
                        list.addView(picture, at);
                    } else {
                        TextView head = text(false, small);
                        head.setPadding(2 * scale, 2 * scale, 2 * scale, scale);
                        say(head, menu.chambers[cardIndex], false);
                        list.addView(head, -1, -2);
                    }
                }
            }
            int tag = field(i, Snapshot.ROW_TAG);
            rowCards.add(picture);
            rowCardPins.add(picture != null ? picture.addPin(field(i, Snapshot.ROW_X), field(i, Snapshot.ROW_Y), tag) : -1);
            if ((flags & Snapshot.ROW_CURRENT) != 0) current = i;
            LayoutParams at = new LayoutParams(-1, -2);
            at.topMargin = scale;
            list.addView(row(i, flags, tag), at);
        }
        if (opened) {
            // A sheet opens on the current goal's row, revealed (N1), else the first.
            selected = menu.actions.length == 0 ? -1 : Math.max(0, current);
            selectedCell = 0;
            scroll.scrollTo(0, 0);
            if (selected >= 0) reveal(selected);
        } else {
            int at = scroll.getScrollY(); // refreshed rows keep the list where it was
            scroll.post(() -> scroll.scrollTo(0, at));
            selected = -1;
            for (int i = 0; i < menu.actions.length && keep != 0; i++) if (menu.actions[i] == keep) selected = i;
            if (selected < 0 && menu.actions.length > 0) selected = Math.max(0, current);
            if (selectedCell == 1 && (selected < 0 || lookCells.get(selected) == null)) selectedCell = 0;
        }
    }

    // The row's two lines: native's label, then its mark or reason.
    private String[] parts(int i) {
        String[] split = menu.labels[i].split("\n", 2);
        return split.length == 2 ? split : new String[] {split[0], ""};
    }

    // A sheet row (§7): a kit row at touch height; the current goal's gold with its tick; a crossed doorway in the
    // done ink; an Exits row's Look cell at its right; an unroutable treasure plain text over its reason.
    private View row(int i, int flags, int tag) {
        String[] parts = parts(i);
        String first = parts[0], second = parts[1];
        if (menu.sheet == Snapshot.PLACES && tag != 0 && !first.startsWith(tagText(tag) + ".")) first = tagText(tag) + ". " + first;
        boolean current = (flags & Snapshot.ROW_CURRENT) != 0, crossed = second.equals("✓") || second.equals("✓");
        if (crossed) second = "";
        if ((flags & (Snapshot.ROW_ROUTABLE | Snapshot.ROW_JOURNAL)) == 0) {
            TextView plain = text(false, small);
            plain.setBackground(skin.new Cell(8 * small, false)); // unframed: the pad's selection shows on its face
            plain.setPadding(6 * small, 2 * small, 6 * small, 2 * small);
            plain.setMinHeight(touch);
            plain.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            say(plain, second.isEmpty() ? first : first + "\n" + second, false);
            String reason = second.isEmpty() ? first : second;
            scroll.hostTap(plain, CompanionMapPanel::snapshot, seen -> hold(i), seen -> {
                release();
                notice(reason); // no route: the reason, and no sound (§7)
            }, this::release);
            rowCells.add(plain);
            lookCells.add(null);
            return plain;
        }
        LinearLayout whole = line();
        LinearLayout main = line();
        main.setGravity(Gravity.CENTER_VERTICAL);
        main.setMinimumHeight(touch);
        main.setPadding(6 * small, 2 * small, 6 * small, 2 * small);
        main.setBackground(skin.new Cell(8 * small, true));
        TextView label = text(false, small);
        skin.text(label, second.isEmpty() ? first : first + "\n" + second,
                current ? CompanionSkin.GOLDEN : crossed ? CompanionSkin.YELLOW : CompanionSkin.WHITE);
        main.addView(label, new LayoutParams(0, -2, 1));
        if (current || crossed) { // the goal's tick, or a crossed doorway's "✓" (design §7)
            Sign tick = new Sign(getContext());
            tick.point(ARRIVED);
            main.addView(tick, new LayoutParams(10 * small, 10 * small));
        }
        main.setContentDescription((current ? CompanionSkin.DONE : "") + menu.labels[i].replace("\n", ", "));
        scroll.hostTap(main, CompanionMapPanel::snapshot, seen -> hold(i), seen -> {
            release();
            pick(seen, i);
        }, this::release);
        whole.addView(main, new LayoutParams(0, -1, 1));
        rowCells.add(main);
        if ((flags & Snapshot.ROW_LOOK) != 0) {
            TextView look = text(true, small);
            look.setMinWidth(0);
            look.setMinimumWidth(0);
            look.setPadding(4 * small, 0, 4 * small, 0);
            say(look, word("Look"), false);
            look.setContentDescription(word("Look") + ", " + first);
            scroll.hostTap(look, CompanionMapPanel::snapshot, seen -> hold(i), seen -> {
                release();
                look(seen, i);
            }, this::release);
            LayoutParams at = new LayoutParams(-2, -1);
            at.leftMargin = scale;
            whole.addView(look, at);
            lookCells.add(look);
        } else {
            lookCells.add(null);
        }
        return whole;
    }

    // A finger on row `i`: its pin is ringed on the chart and its card while it is held (§6).
    private void hold(int i) {
        heldRow = i;
        heldPin = chartPin(i);
        updateSelection();
    }

    private void release() {
        heldRow = -1;
        heldPin = -1;
        updateSelection();
        if (rowsWaiting) post(this::render);
    }

    // The live chart's pin a row stands for: the one with its tag in the party's room or on the world, or -1.
    private int chartPin(int i) {
        if (looking() || i < 0 || i >= menu.actions.length) return -1;
        int tag = field(i, Snapshot.ROW_TAG), cardIndex = field(i, Snapshot.ROW_CARD);
        if (tag == 0 || cardIndex > 0) return -1;
        // Exits numbers only a lone doorway (its card's "1"): the chart draws it with no tag.
        if (menu.sheet == Snapshot.EXITS && tag < LETTER_TAG) tag = 0;
        for (int p = 0; p < pinTags.length && p < pinLabels.length; p++) {
            if (pinTags[p] != tag) continue;
            boolean door = p < doorCount && (kind(p) & PIN_KIND_MASK) != WORLD_ENTRANCE;
            if (menu.sheet == Snapshot.EXITS ? door : menu.sheet == Snapshot.TREASURE ? p >= doorCount : !door) return p;
        }
        return -1;
    }

    // A row tapped, or A on it: its route, the Journal's Treasure page, or its reason (§7).
    private void pick(int seen, int i) {
        if (i < 0 || stale(i)) return;
        int flags = field(i, Snapshot.ROW_FLAGS);
        if ((flags & Snapshot.ROW_JOURNAL) != 0) {
            sound(CompanionView.SOUND_SELECT);
            if (toJournal != null) toJournal.run(); // leaving the tab closes the overlays (`shown`)
            else send(seen, 0, null, -1, false);
            return;
        }
        if ((flags & Snapshot.ROW_ROUTABLE) == 0) {
            String[] parts = parts(i);
            notice(parts[1].isEmpty() ? parts[0] : parts[1]);
            return;
        }
        sound(CompanionView.SOUND_SELECT);
        send(seen, menu.actions[i], parts(i)[0], chartPin(i), false);
    }

    // Row `i` shown is no longer the snapshot's (rows refreshed under a finger wait for its lift): the tap rule's
    // "still the one shown" (§4) fails, and the notice says so.
    private boolean stale(int i) {
        if (shownActions != null && i < shownActions.length && i < menu.actions.length && shownActions[i] == menu.actions[i])
            return false;
        notice(word("The map changed. Tap again."));
        return true;
    }

    // An Exits row's Look cell: Look(1) beyond its doorway.
    private void look(int seen, int i) {
        if (i < 0 || stale(i)) return;
        if ((field(i, Snapshot.ROW_FLAGS) & Snapshot.ROW_LOOK) == 0) {
            notice(word("The map changed. Tap again.")); // its Look went with a refresh
            return;
        }
        // The pad's place under the Look: this row's Look cell (`show` keeps it for Back).
        selected = i;
        selectedCell = 1;
        sound(CompanionView.SOUND_SELECT);
        String first = parts(i)[0];
        int dot = first.indexOf('.');
        lookDoors.add(dot > 0 && dot <= 2 ? first.substring(0, dot) : "");
        send(seen, Snapshot.LOOK | (Snapshot.EXIT_ROW - menu.actions[i]), null, -1, true);
    }

    private void openSheet(int seen, int sheet) {
        sound(CompanionView.SOUND_SELECT);
        send(seen, sheet, null, -1, true);
    }

    // Caption Back, B, controller Back or a tap outside: the top overlay closes (§4).
    private void closeTop(int seen) {
        if (!overlayOpen()) return;
        sound(CompanionView.SOUND_BACK);
        if (looking() && !lookDoors.isEmpty()) lookDoors.remove(lookDoors.size() - 1);
        send(seen, Snapshot.CLOSE, null, -1, false);
    }

    // Y or Live map: every overlay closes.
    private void closeAll(int seen) {
        sound(CompanionView.SOUND_BACK);
        lookDoors.clear();
        send(seen, 0, null, -1, false);
    }

    private void endRoute(int seen) {
        if (!menu.routeSet) return;
        sound(CompanionView.SOUND_BACK);
        endAsked = true;
        send(seen, Snapshot.STOP, null, -1, false);
    }

    private void goThere(int seen) {
        sound(CompanionView.SOUND_SELECT);
        send(seen, Snapshot.GO_THERE, area, -1, false);
    }

    private static void sound(int kind) { CompanionView.sound(kind); }

    // Sends a Map request on `seen` and waits for its answer: a route's card shows the target being sought at once.
    private void send(int seen, int route, String label, int pin, boolean opens) {
        if (seen == 0) return;
        if (opens) dismissed = false;
        CompanionView.requestMap(seen, location, route);
        removeCallbacks(answerTimeout);
        pending = new Pending(seen, route, label, pin, opens);
        postDelayed(answerTimeout, ANSWER_MS);
        updateFocus();
        render();
    }

    private void notice(String text) {
        if (notice == null || text == null || text.isEmpty()) return;
        say(notice, text, false);
        notice.setVisibility(VISIBLE);
        removeCallbacks(hideNotice);
        postDelayed(hideNotice, NOTICE_MS);
    }

    // The next tap anywhere clears a notice; the tap still reaches what lies under it.
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && notice != null && notice.getVisibility() == VISIBLE) {
            removeCallbacks(hideNotice);
            notice.setVisibility(GONE);
        }
        return super.dispatchTouchEvent(e);
    }

    // Back from CompanionView.mapBack (Android Back, or the game pump's while mapOverlayOpen): the top overlay.
    // A Back while a request to open is still in flight (nothing shown yet) cancels it: every overlay closes.
    void closeOverlay() {
        if (overlayOpen()) closeTop(snapshot());
        else if (pending != null && pending.opens) closeAll(snapshot());
    }

    // The Map left the screen (another tab, a battle, Town) or came back: every overlay closes and the pad returns
    // to the game; the route stays, and the return shows Live (§3, D3).
    void shown(boolean visible) {
        if (!dismissed && (menu.sheet != 0 || looking()) || pending != null && pending.opens) {
            removeCallbacks(answerTimeout);
            pending = null;
            lookDoors.clear();
            int seen = snapshot();
            if (seen != 0) CompanionView.requestMap(seen, location, 0);
            dismissed = true;
            dismissAsked = seen;
        }
        heldPin = padPin = -1;
        updateFocus();
        if (visible) render();
    }

    // The quit prompt or the Settings menu took the pad, or gave it back: the overlays close and the veil shows (§10).
    void hostInput(boolean owned) {
        if (owned) shown(isShown());
        updateFocus();
        render();
    }

    // The key that opens the last sheet: Y, or R3 where the title binds Y (§5).
    boolean entryKey(int key) {
        return key == (free(Snapshot.PAD_Y) ? KeyEvent.KEYCODE_BUTTON_Y : KeyEvent.KEYCODE_BUTTON_THUMBR);
    }

    // A controller key (first press): true when the Map takes it. With no overlay open only the entry key is the
    // Map's; with one open every key is, each with one meaning (§5), but Y, X, L2 and R2 where the title binds them.
    boolean controllerKey(int key) {
        int seen = snapshot();
        if (!focus) {
            if (!entryKey(key) || CompanionTouch.hostOwnsInput() || seen == 0) return false; // laid out later: it renders then
            openSheet(seen, lastSheet);
            return true;
        }
        if (entryKey(key)) {
            closeAll(seen);
            return true;
        }
        switch (key) {
        case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BACK:
            closeOverlay(); // also cancels an open still in flight
            return true;
        case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER:
            act(seen);
            return true;
        case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_R1:
            if (menu.sheet != 0 || looking()) {
                int from = menu.sheet != 0 ? menu.sheet : lastSheet, at = 0; // a Look's: the sheet under it
                for (int i = 0; i < SHEETS.length; i++) if (SHEETS[i] == from) at = i;
                lookDoors.clear(); // opening a sheet ends the Look
                int next = SHEETS[(at + (key == KeyEvent.KEYCODE_BUTTON_R1 ? 1 : SHEETS.length - 1)) % SHEETS.length];
                sound(CompanionView.SOUND_MOVE);
                send(seen, next, null, -1, true);
            }
            return true;
        case KeyEvent.KEYCODE_BUTTON_Y:
            return false; // bound to the game (R3 is the Map's entry and close key): it keeps its binding
        case KeyEvent.KEYCODE_BUTTON_X:
            if (!free(Snapshot.PAD_X)) return false;
            endRoute(seen);
            return true;
        case KeyEvent.KEYCODE_BUTTON_L2:
            if (!free(Snapshot.PAD_L2)) return false;
            zoomStep(-1);
            return true;
        case KeyEvent.KEYCODE_BUTTON_R2:
            if (!free(Snapshot.PAD_R2)) return false;
            zoomStep(1);
            return true;
        case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
        case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT:
            controllerRepeat(key);
            return true;
        default:
            return true; // eaten: nothing half-reaches the game
        }
    }

    // A held key's repeat while the Map has the pad: the D-pad moves on.
    void controllerRepeat(int key) {
        if (!focus) return;
        switch (key) {
        case KeyEvent.KEYCODE_DPAD_UP: move(-1, true); break;
        case KeyEvent.KEYCODE_DPAD_DOWN: move(1, true); break;
        case KeyEvent.KEYCODE_DPAD_LEFT: move(-1, false); break;
        case KeyEvent.KEYCODE_DPAD_RIGHT: move(1, false); break;
        default: break;
        }
    }

    private void zoomStep(int step) {
        long now = SystemClock.uptimeMillis();
        if (chart == null || !world() || step == zoomedStep && now - zoomedAt < 150) return; // a trigger's key and axis are one press
        zoomedAt = now;
        zoomedStep = step;
        chart.zoomTo(viewport.zoom + step, chart.getWidth() / 2f, chart.getHeight() / 2f);
    }

    // The pad's items in a Look: the chart's door pins, then Live map and Go there.
    private int[] lookItems() {
        int[] items = new int[doorCount + 2];
        int n = 0;
        for (int i = 0; i < doorCount; i++) if (pins[4 * i + 3] != 0) items[n++] = i;
        items[n++] = LOOK_LIVE;
        items[n++] = LOOK_GO;
        return Arrays.copyOf(items, n);
    }

    private void move(int direction, boolean vertical) {
        if (looking()) {
            int[] items = lookItems();
            selected = selected < 0 ? 0 : (selected + direction + items.length) % items.length;
        } else if (menu.sheet != 0 && menu.actions.length > 0) {
            int count = menu.actions.length;
            if (vertical) {
                selected = selected < 0 ? 0 : (selected + direction + count) % count;
                selectedCell = 0;
            } else if (selected >= 0 && selected < lookCells.size() && lookCells.get(selected) != null) {
                selectedCell = direction > 0 ? 1 : 0;
            } else if (selected >= 0 && selected + direction >= 0 && selected + direction < rowCards.size()
                    && rowCards.get(selected) != null && rowCards.get(selected + direction) == rowCards.get(selected)) {
                selected += direction; // the previous or next pin of the same card picture
            } else return;
            reveal(selected);
        } else return;
        sound(CompanionView.SOUND_MOVE);
        updateSelection();
        if (padPin >= 0) chart.revealPin(padPin); // the player's own move: a pan, never a zoom (R404)
    }

    private void act(int seen) {
        if (looking()) {
            int[] items = lookItems();
            if (selected < 0 || selected >= items.length) return;
            int item = items[selected];
            if (item == LOOK_LIVE) closeAll(seen);
            else if (item == LOOK_GO) goThere(seen);
            else lookFurther(seen, item);
        } else if (selected >= 0 && selected < menu.actions.length) {
            if (selectedCell == 1) look(seen, selected);
            else pick(seen, selected);
        }
    }

    // A door pin on a Look chart: the room one further, or Live where that is the party's own (N5).
    private void lookFurther(int seen, int pin) {
        sound(CompanionView.SOUND_SELECT);
        lookDoors.add(pinTag(pin));
        send(seen, pins[4 * pin + 3], null, pin, true);
    }

    // The selection in the kit's gold frame; a selected row's pin ringed on the chart and its card.
    private void updateSelection() {
        if (scale == 0) return;
        padPin = -1;
        boolean sheet = focus && menu.sheet != 0 && !looking();
        int ringed = heldRow >= 0 ? heldRow : sheet ? selected : -1;
        ChamberPickerView target = ringed >= 0 && ringed < rowCards.size() ? rowCards.get(ringed) : null;
        for (int i = 0; i < rowCells.size(); i++) {
            mark(rowCells.get(i), sheet && i == selected && selectedCell == 0);
            View look = lookCells.get(i);
            boolean lookChosen = sheet && i == selected && selectedCell == 1;
            if (look != null && look.isSelected() != lookChosen) {
                mark(look, lookChosen);
                say((TextView) look, word("Look"), lookChosen); // its face is small: gold ink too, as Journal's rows
            }
            ChamberPickerView picture = rowCards.get(i);
            if (picture != null && picture != target) picture.ring(-1);
        }
        if (target != null) target.ring(rowCardPins.get(ringed));
        if (sheet && selected >= 0) padPin = chartPin(selected);
        boolean look = focus && looking();
        int[] items = look ? lookItems() : new int[0];
        int item = look && selected >= 0 && selected < items.length ? items[selected] : 0;
        mark(liveMap, look && item == LOOK_LIVE);
        mark(goThere, look && item == LOOK_GO);
        if (look && selected >= 0 && item >= 0) padPin = item;
        chart.invalidate();
    }

    private static void mark(View row, boolean chosen) {
        if (row == null) return;
        row.setSelected(chosen);
        if (row.getBackground() instanceof CompanionSkin.Cell) ((CompanionSkin.Cell) row.getBackground()).mark(chosen, false, false);
    }

    private void reveal(int i) {
        if (i < 0 || i >= rowCells.size()) return;
        View row = rowCells.get(i);
        View whole = row.getParent() instanceof LinearLayout && row.getParent() != list ? (View) row.getParent() : row;
        whole.post(() -> whole.requestRectangleOnScreen(new Rect(0, 0, whole.getWidth(), whole.getHeight()), true));
    }

    // A controller motion while the Map has the pad: the left stick or hat moves the selection, the right stick
    // pans the chart, the triggers zoom. CompanionGame passes the game a centred copy.
    boolean controllerMotion(MotionEvent event) {
        if (!focus) return false;
        float x = event.getAxisValue(MotionEvent.AXIS_HAT_X), y = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        if (x == 0 && y == 0) {
            x = event.getAxisValue(MotionEvent.AXIS_X);
            y = event.getAxisValue(MotionEvent.AXIS_Y);
        }
        boolean vertical = Math.abs(y) > Math.abs(x);
        float axis = vertical ? y : x;
        int direction = axis > .55f ? 1 : axis < -.55f ? -1 : 0;
        int held = vertical ? 2 * direction : direction;
        if (held != axisDirection) {
            removeCallbacks(stickRepeat);
            if (direction != 0) {
                move(direction, vertical);
                postDelayed(stickRepeat, ViewConfiguration.getKeyRepeatTimeout());
            }
        }
        axisDirection = held;
        float rx = event.getAxisValue(MotionEvent.AXIS_Z), ry = event.getAxisValue(MotionEvent.AXIS_RZ);
        boolean panning = panX != 0 || panY != 0;
        panX = Math.abs(rx) > .25f ? rx : 0;
        panY = Math.abs(ry) > .25f ? ry : 0;
        if (!panning && (panX != 0 || panY != 0)) post(panTick);
        float left = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE));
        float right = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS));
        // One step a press: on the trigger's edge, not each motion while it is held.
        int trigger = left > .5f && free(Snapshot.PAD_L2) ? -1 : right > .5f && free(Snapshot.PAD_R2) ? 1 : 0;
        if (trigger != 0 && trigger != triggerHeld) zoomStep(trigger);
        triggerHeld = trigger;
        return true;
    }

    private int kind(int index) { return pins[4 * index + 2]; }

    // The tag native gave a pin (CompanionMapSnapshot::tags).
    private String pinTag(int index) { return index < pinTags.length ? tagText(pinTags[index]) : ""; }

    // A sent tag as drawn: none, a number, or LETTER_TAG + i for the letter 'A' + i.
    static String tagText(int tag) {
        if (tag == 0) return "";
        return tag >= LETTER_TAG ? Character.toString((char) ('A' + tag - LETTER_TAG)) : Integer.toString(tag);
    }

    private int guidedPin() {
        int guided = -1;
        for (int i = 0; i < pinLabels.length; ++i)
            if ((kind(i) & GUIDE_PIN) != 0) guided = i;
        return guided;
    }

    // A chart tap (the tap rule, §4): on a Sheet it only closes the sheet; on a Look a door pin looks one room
    // further and anywhere else goes back; on Live a pin starts its route (§7).
    private void tapChart(int seen, int down, int up) {
        if (looking()) {
            if (down >= 0 && up == down && down < doorCount && pins[4 * down + 3] != 0) lookFurther(seen, down);
            else if (down < 0 && (up < 0 || up >= doorCount || pins[4 * up + 3] == 0)) closeTop(seen); // away from pins
        } else if (menu.sheet != 0) {
            closeTop(seen);
        } else if (down >= 0 && up == down) {
            sound(CompanionView.SOUND_SELECT);
            String tag = pinTag(down);
            send(seen, pins[4 * down + 3], down < pinLabels.length ? pinLabels[down] : tag, down, false);
        }
    }

    private boolean hasPartyMarker() {
        return image != null && markerX >= 0 && markerY >= 0;
    }

    private void centerOnParty() {
        if (!hasPartyMarker()) return;
        viewport.centerX = markerX + .5f;
        viewport.centerY = markerY + .5f;
    }

    // The fixed buttons' states: End route dims with no route; the chart controls' slots stay, each shown only where
    // it applies (Centre on the world and a room that pans, - and + on the world).
    private void updateButtons() {
        if (chart == null) return;
        boolean world = world(), pans = chart.pans();
        centre.setVisibility(world || pans ? VISIBLE : INVISIBLE);
        zoomOut.setVisibility(world ? VISIBLE : INVISIBLE);
        zoomIn.setVisibility(world ? VISIBLE : INVISIBLE);
        enable(centre, hasPartyMarker() && pans);
        enable(zoomOut, image != null && viewport.zoom > 1);
        enable(zoomIn, image != null && viewport.zoom < MAX_ZOOM);
        enable(end, menu.routeSet);
    }

    private void enable(View button, boolean enabled) {
        if (button.isEnabled() == enabled) return;
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : .4f);
    }

    // The route card's bearing arrow, or the gold tick of an arrival or the current goal's row.
    private final class Sign extends View {
        private int direction = -1;
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();

        Sign(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void point(int bearing) {
            if (bearing == direction) return;
            direction = bearing;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, u = small;
            ink.setStyle(Paint.Style.FILL);
            ink.setColor(CompanionSkin.GOLD);
            if (direction == ARRIVED) {
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(2 * u);
                ink.setStrokeCap(Paint.Cap.SQUARE);
                shape.rewind();
                shape.moveTo(cx - 3.5f * u, cy);
                shape.lineTo(cx - u, cy + 2.5f * u);
                shape.lineTo(cx + 3.5f * u, cy - 2.5f * u);
                canvas.drawPath(shape, ink);
            } else if (direction >= 0) {
                canvas.save();
                canvas.translate(cx, cy);
                canvas.rotate(direction * 45f);
                shape.rewind();
                shape.moveTo(4.5f * u, 0);
                shape.lineTo(-.5f * u, -4 * u);
                shape.lineTo(-.5f * u, -1.5f * u);
                shape.lineTo(-4.5f * u, -1.5f * u);
                shape.lineTo(-4.5f * u, 1.5f * u);
                shape.lineTo(-.5f * u, 1.5f * u);
                shape.lineTo(-.5f * u, 4 * u);
                shape.close();
                canvas.drawPath(shape, ink);
                canvas.restore();
            }
        }
    }

    private final class Chart extends View {
        private static final int CHEST_TIP_DP = 22;
        private final RectF bounds = new RectF();
        private final RectF visibleMap = new RectF();
        private final RectF dimmed = new RectF(); // where the last chart of this room shows dimmed (§9)
        private final Paint paint = new Paint();
        private final Path heading = new Path();
        private final Path routeTick = new Path(), street = new Path();
        private final ScaleGestureDetector pinch;
        private final SparseArray<Bitmap> glyphs = new SparseArray<>();
        private final Rect glyphTo = new Rect();
        private final int slop;
        private float fit, scale, pinched = 1;
        // The tap rule's finger: where it went down, the snapshot and host turn then, the pin under it, and whether
        // a lift may still act (no drag past slop, no second finger).
        private float downX, downY, lastX, lastY;
        private int downSeen, downTurn, downPin = -1, downAction; // downAction: the pin's route at finger-down
        private int downMode; // what the chart showed at finger-down: Live 0, the sheet's code, the Look's key
        private boolean alive, dragging, several;

        Chart(Context context) {
            super(context);
            paint.setFilterBitmap(false);
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
            heading.moveTo(12, 0);
            heading.lineTo(-8, -8);
            heading.lineTo(-4, 0);
            heading.lineTo(-8, 8);
            heading.close();
            routeTick.moveTo(0, 0);
            routeTick.lineTo(-7, -4.5f);
            routeTick.lineTo(-7, 4.5f);
            routeTick.close();
            // Pinching moves the zoom one whole step at a time.
            pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                    pinched = 1;
                    return world();
                }

                @Override public boolean onScale(ScaleGestureDetector detector) {
                    pinched *= detector.getScaleFactor();
                    if (pinched >= 1.4f || pinched <= 1 / 1.4f) {
                        zoomTo(viewport.zoom + (pinched > 1 ? 1 : -1), detector.getFocusX(), detector.getFocusY());
                        pinched = 1;
                    }
                    return true;
                }
            });
            pinch.setQuickScaleEnabled(false);
            pinch.setStylusScaleEnabled(false);
        }

        private int mode() { return !overlayOpen() ? 0 : looking() ? location : menu.sheet; } // which sheet or Look

        // The finger, at any point of this event (its batched history too), is past touch slop from finger-down.
        private boolean beyondSlop(MotionEvent e) {
            for (int h = 0; h <= e.getHistorySize(); h++) {
                float x = h < e.getHistorySize() ? e.getHistoricalX(h) : e.getX();
                float y = h < e.getHistorySize() ? e.getHistoricalY(h) : e.getY();
                if (Math.abs(x - downX) > slop || Math.abs(y - downY) > slop) return true;
            }
            return false;
        }

        // The tap rule (§4): finger-down marks the pin under it, a lift there acts once; a drag past slop pans and
        // never acts, and a second finger cancels the tap (and pinches the world chart).
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (scale > 0 && world()) pinch.onTouchEvent(e);
            int action = e.getActionMasked();
            switch (action) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                downSeen = snapshot();
                downTurn = CompanionTouch.hostTurn();
                alive = downSeen != 0 && !CompanionTouch.hostOwnsInput();
                dragging = several = false;
                downPin = alive && scale > 0 && (looking() || menu.sheet == 0) ? pinAt(e.getX(), e.getY()) : -1;
                if (looking() && downPin >= doorCount) downPin = -1; // a Look offers its door pins only
                downAction = downPin >= 0 ? pins[4 * downPin + 3] : 0;
                downMode = mode();
                heldPin = downPin;
                invalidate();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                several = true;
                alive = false;
                heldPin = -1;
                invalidate();
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int stays = e.getActionIndex() == 0 ? 1 : 0;
                lastX = e.getX(stays);
                lastY = e.getY(stays);
                break;
            }
            case MotionEvent.ACTION_MOVE:
                if (!dragging && !several && beyondSlop(e)) {
                    dragging = true;
                    alive = false;
                    heldPin = -1;
                    invalidate();
                }
                if (dragging && !several && e.getPointerCount() == 1 && pans()) panBy(lastX - e.getX(), lastY - e.getY());
                lastX = e.getX();
                lastY = e.getY();
                break;
            case MotionEvent.ACTION_UP:
                heldPin = -1;
                if (beyondSlop(e) || mode() != downMode) alive = false; // a drag, or another overlay since down
                if (alive && CompanionTouch.sameHostTurn(downTurn)) {
                    if (downPin >= 0 && (4 * downPin + 3 >= pins.length || pins[4 * downPin + 3] != downAction))
                        notice(word("The map changed. Tap again.")); // the pin is no longer the one shown (§4)
                    else tapChart(downSeen, downPin, scale > 0 ? pinAt(e.getX(), e.getY()) : -1);
                }
                alive = false;
                invalidate();
                break;
            default:
                alive = false;
                heldPin = -1;
                invalidate();
                break;
            }
            return true;
        }

        // The smallest scale that leaves no empty band beside the art, a fraction when it falls between
        // whole steps: rooms and the world chart alike. was the largest integer scale showing the whole art.
        private float fitting(int width, int height) {
            return Math.max((float) width / image.getWidth(), (float) height / image.getHeight());
        }

        // Whether the art runs past the view, so a drag or the party's walk can move it.
        boolean pans() {
            return image != null && scale > 0 && (image.getWidth() * scale > getWidth() + .5f
                    || image.getHeight() * scale > getHeight() + .5f);
        }

        // The whole area left of the column; place() centres the art in it.
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            place();
        }

        void zoomTo(int step, float focusX, float focusY) {
            if (scale <= 0 || !world()) return;
            int next = Math.max(1, Math.min(MAX_ZOOM, step));
            if (next == viewport.zoom) return;
            // Keep the chart pixel under the focus there after the step.
            float x = (focusX - bounds.left) / scale, y = (focusY - bounds.top) / scale;
            float after = fit * next;
            viewport.zoom = next;
            scale = after; // clamp against the new step
            viewport.centerX = clampCenter(x - (focusX - getWidth() / 2f) / after, image.getWidth(), getWidth());
            viewport.centerY = clampCenter(y - (focusY - getHeight() / 2f) / after, image.getHeight(), getHeight());
            place();
            updateButtons();
        }

        // Moves the chart only on an axis it scrolls along where the marker would leave the view.
        void follow() {
            if (!pans() || !hasPartyMarker()) {
                invalidate();
                return;
            }
            float x = chartX(markerX), y = chartY(markerY);
            float marginX = getWidth() * .15f, marginY = getHeight() * .15f;
            boolean moveX = image.getWidth() * scale > getWidth() + .5f && (x < marginX || x > getWidth() - marginX);
            boolean moveY = image.getHeight() * scale > getHeight() + .5f && (y < marginY || y > getHeight() - marginY);
            if (!moveX && !moveY) {
                invalidate();
                return;
            }
            if (moveX) viewport.centerX = markerX + .5f;
            if (moveY) viewport.centerY = markerY + .5f;
            place();
        }

        // Pans just enough, on each axis the art scrolls along, to put pin `i` inside the view's margins.
        void revealPin(int i) {
            if (!pans() || i < 0 || 4 * i + 1 >= pins.length) return;
            float marginX = getWidth() * .15f, marginY = getHeight() * .15f;
            float x = chartX(pins[4 * i]), y = chartY(pins[4 * i + 1]);
            float dx = x < marginX ? x - marginX : x > getWidth() - marginX ? x - (getWidth() - marginX) : 0;
            float dy = y < marginY ? y - marginY : y > getHeight() - marginY ? y - (getHeight() - marginY) : 0;
            if (dx == 0 && dy == 0) return;
            panBy(dx, dy);
        }

        // Pans by view pixels from where the art shows and stores a centre it can reach, so an edge leaves no dead zone.
        void panBy(float dx, float dy) {
            if (image == null || scale <= 0) return;
            int w = getWidth(), h = getHeight();
            viewport.centerX = clampCenter(clampCenter(viewport.centerX, image.getWidth(), w) + dx / scale, image.getWidth(), w);
            viewport.centerY = clampCenter(clampCenter(viewport.centerY, image.getHeight(), h) + dy / scale, image.getHeight(), h);
            place();
        }

        private float clampCenter(float center, int size, int available) {
            float half = available / (2 * scale);
            if (size * scale <= available) return size / 2f;
            return Math.max(half, Math.min(size - half, center));
        }

        void place() {
            int w = getWidth(), h = getHeight();
            if (image == null || w == 0 || h == 0) {
                scale = 0;
                bounds.setEmpty();
            } else {
                fit = fitting(w, h);
                if (!world()) viewport.zoom = 1;
                else if (viewport.zoom == 0) viewport.zoom = 1; // the world chart opens covering its slot; zoom steps from there
                scale = fit * viewport.zoom;
                if (viewport.centerX < 0) { // a new place opens on the party, or the art's middle without one
                    viewport.centerX = image.getWidth() / 2f;
                    viewport.centerY = image.getHeight() / 2f;
                    centerOnParty();
                }
                // Clamped for this layout only: the stored centre outlives the view, and a passing layout
                // (a reattach measures before its insets land) must not move the player's view.
                float centerX = clampCenter(viewport.centerX, image.getWidth(), w);
                float centerY = clampCenter(viewport.centerY, image.getHeight(), h);
                // Whole pixels, so the still art never shimmers.
                float left = Math.round(w / 2f - centerX * scale);
                float top = Math.round(h / 2f - centerY * scale);
                bounds.set(left, top, left + image.getWidth() * scale, top + image.getHeight() * scale);
            }
            visibleMap.set(bounds);
            visibleMap.intersect(0, 0, w, h);
            updateButtons(); // Centre follows whether the art pans
            invalidate();
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            place();
            // A kept world centre (N9) still brings the party into view when it returns there.
            if (changed && hasPartyMarker()) follow();
        }

        // The pin nearest the point, within 24 dp, or -1.
        private int pinAt(float x, float y) {
            float nearest = CompanionSkin.dp(getContext(), 24);
            int hit = -1;
            int hiddenExit = offscreenExit();
            for (int i = 0; i < pinLabels.length; ++i) {
                if (i == hiddenExit) continue;
                float distance = (float) Math.hypot(pinX(i) - x, pinY(i) - y);
                if (distance < nearest) {
                    nearest = distance;
                    hit = i;
                }
            }
            return hit;
        }

        private float chartX(int x) { return bounds.left + (x + .5f) * scale; }
        private float chartY(int y) { return bounds.top + (y + .5f) * scale; }

        private int offscreenExit() {
            if (guidePin < 0 || guidePin >= pinLabels.length || (kind(guidePin) & GUIDED_EXIT) == 0) return -1;
            return visibleMap.contains(chartX(pins[4 * guidePin]), chartY(pins[4 * guidePin + 1])) ? -1 : guidePin;
        }

        // Keep a visible edge doorway's letter and selection ring inside the
        // touch surface. Hit testing uses the same center as the drawing.
        private float pinX(int i) {
            float x = chartX(pins[4 * i]);
            if (i >= doorCount || x < 0 || x >= getWidth()) return x;
            float margin = 6 * CompanionSkin.dp(getContext(), 2);
            return Math.max(margin, Math.min(x, getWidth() - margin));
        }

        private float pinY(int i) {
            float y = chartY(pins[4 * i + 1]);
            if (i >= doorCount || y < 0 || y >= getHeight()) return y;
            float unit = CompanionSkin.dp(getContext(), 2);
            return Math.max(9 * unit, Math.min(y, getHeight() - 3 * unit));
        }

        // Text in the game font, centred on x with its baseline at y; a space takes a no-break space's advance.
        private void drawTag(Canvas canvas, String tag, float x, float y, int size) {
            float left = x - textWidth(tag) * size / 2f;
            for (int i = 0; i < tag.length(); ++i) {
                char code = tag.charAt(i);
                if (code != ' ') {
                    Bitmap glyph = glyphs.get(code);
                    if (glyph == null) {
                        glyph = skin.glyph(code, null);
                        glyphs.put(code, glyph);
                    }
                    int l = Math.round(left);
                    glyphTo.set(l, Math.round(y) - 8 * size, l + 8 * size, Math.round(y));
                    canvas.drawBitmap(glyph, null, glyphTo, paint);
                }
                left += skin.wordWidth(code == ' ' ? " " : Character.toString(code)) * size;
            }
        }

        private int textWidth(String text) { return skin.wordWidth(text.replace(' ', ' ')); }

        // `goal` draws only the guided pin, which sits over the route line; otherwise all the others.
        private void drawChests(Canvas canvas, boolean goal) {
            float u = CompanionSkin.dp(getContext(), 2);
            int size = Math.max(1, Math.round(5 * u / 8));
            for (int i = doorCount; i < pinLabels.length; ++i) {
                if ((i == guidePin) != goal) continue;
                float x = pinX(i), y = pinY(i);
                if ((kind(i) & GUIDE_PIN) != 0) {
                    paint.setColor(0xff402218);
                    canvas.drawCircle(x, y, 9 * u, paint);
                    paint.setColor(0xffffbf47);
                    canvas.drawCircle(x, y, 8 * u, paint);
                }
                paint.setColor(0xff22190e);
                canvas.drawRect(x - 6 * u, y - 5 * u, x + 6 * u, y + 4 * u, paint);
                paint.setColor(0xffedbc61);
                canvas.drawRect(x - 5 * u, y - 4 * u, x + 5 * u, y - 1 * u, paint);
                canvas.drawRect(x - 5 * u, y, x + 5 * u, y + 3 * u, paint);
                paint.setColor(0xffffffff);
                canvas.drawRect(x - u, y - 2 * u, x + u, y + u, paint);
                String number = pinTag(i);
                if (!number.isEmpty()) {
                    float half = skin.wordWidth(number) * size / 2f + u;
                    paint.setColor(0xff22190e);
                    canvas.drawRect(x - half, y - 6 * u - 8 * size, x + half, y - 5 * u, paint);
                    paint.setColor(0xffffffff);
                    drawTag(canvas, number, x, y - 5.5f * u, size);
                }
            }
        }

        private void drawDoorways(Canvas canvas, int hiddenExit, boolean goal) {
            float u = CompanionSkin.dp(getContext(), 2);
            int size = Math.max(1, Math.round(5 * u / 8));
            for (int i = 0; i < doorCount; ++i) {
                if (i == hiddenExit || (i == guidePin) != goal) continue;
                float x = pinX(i), y = pinY(i);
                boolean exit = (kind(i) & GUIDED_EXIT) != 0;
                if (i == guidePin && !exit) {
                    paint.setColor(0xff402218);
                    canvas.drawCircle(x, y - 3 * u, 8 * u, paint);
                    paint.setColor(0xffffbf47);
                    canvas.drawCircle(x, y - 3 * u, 7 * u, paint);
                }
                int kind = kind(i) & PIN_KIND_MASK;
                boolean entry = kind == ENTRANCE || kind == CROSSED_ENTRANCE;
                boolean crossed = kind == CROSSED || kind == CROSSED_ENTRANCE;
                // A lintel and two jambs, with the threshold on the event tile.
                paint.setColor(0xff10202a);
                canvas.drawRect(x - 5 * u, y - 8 * u, x + 5 * u, y + 2 * u, paint);
                paint.setColor(exit ? skin.palette[13] : entry ? 0xff9cf3ae : crossed ? 0xffccbddc : 0xff83d9f3);
                canvas.drawRect(x - 4 * u, y - 7 * u, x + 4 * u, y + u, paint);
                paint.setColor(0xff10202a);
                canvas.drawRect(x - 2.75f * u, y - 5.5f * u, x + 2.75f * u, y + u, paint);
                if (crossed) {
                    // Close the sill, with a tick beside the letter.
                    paint.setColor(0xffffffff);
                    canvas.drawRect(x - 4 * u, y, x + 4 * u, y + u, paint);
                    paint.setStrokeWidth(1.3f * u);
                    canvas.drawLine(x + u, y - 7 * u, x + 2.5f * u, y - 5.5f * u, paint);
                    canvas.drawLine(x + 2.5f * u, y - 5.5f * u, x + 5.5f * u, y - 8.5f * u, paint);
                }
                String tag = pinTag(i);
                if (!tag.isEmpty()) drawTag(canvas, tag, x, y + u / 2, size);
            }
        }

        // The ring and name tag of the pin under a finger, held through a row, in flight or the pad's (M4, §6).
        private void drawRing(Canvas canvas, int i) {
            if (i < 0 || i >= pinLabels.length || 4 * i + 1 >= pins.length || i == offscreenExit()) return;
            float u = CompanionSkin.dp(getContext(), 2);
            int size = Math.max(1, Math.round(5 * u / 8));
            float x = pinX(i), y = i < doorCount ? pinY(i) - 3 * u : pinY(i);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3 * u);
            paint.setColor(0xff402218);
            canvas.drawCircle(x, y, 11 * u, paint);
            paint.setStrokeWidth(1.5f * u);
            paint.setColor(CompanionSkin.GOLD);
            canvas.drawCircle(x, y, 11 * u, paint);
            paint.setStyle(Paint.Style.FILL);
            String name = pinLabels[i].replace("…", "...");
            if (name.startsWith(CompanionSkin.DONE)) name = name.substring(CompanionSkin.DONE.length());
            if (name.isEmpty()) return;
            float half = textWidth(name) * size / 2f + 2 * u, tall = 8 * size + 3 * u;
            float cx = x + 13 * u + half;
            if (cx + half > getWidth()) cx = x - 13 * u - half; // beside the pin, on the side with room
            cx = Math.max(half, Math.min(getWidth() - half, cx));
            float top = Math.max(0, Math.min(getHeight() - tall, y - tall / 2));
            paint.setColor(0xff22190e);
            canvas.drawRect(cx - half, top, cx + half, top + tall, paint);
            paint.setColor(0xffffffff);
            drawTag(canvas, name, cx, top + tall - 1.5f * u, size);
        }

        private void drawChestBearing(Canvas canvas, float density) {
            if (guidePin < 0 || guidePin >= pinLabels.length || (kind(guidePin) & CHEST_BEARING) == 0) return;
            // Use the chart positions even when zoom clips the target or its icon is inset.
            int dx = pins[4 * guidePin] - markerX, dy = pins[4 * guidePin + 1] - markerY;
            if (dx == 0 && dy == 0) return;
            canvas.rotate((float) Math.toDegrees(Math.atan2(dy, dx)));
            // Draw closer to the party on the final steps.
            float distanceDp = (float) Math.hypot(dx, dy) * scale / density;
            canvas.translate(Math.max(12, Math.min(CHEST_TIP_DP, distanceDp / 2)), 0);
            drawMarker(canvas, routeTick, skin.palette[13]); // Window red
        }

        private void drawEdgeArrow(Canvas canvas, int exit, float density) {
            float cx = visibleMap.centerX(), cy = visibleMap.centerY();
            float dx = chartX(pins[4 * exit]) - cx, dy = chartY(pins[4 * exit + 1]) - cy;
            // Intersect the ray from the visible map's center with its inset edge.
            // The 12 dp arrow and its outline stay on the chart even near a corner.
            float inset = 14 * density;
            float halfW = Math.max(0, visibleMap.width() / 2 - inset);
            float halfH = Math.max(0, visibleMap.height() / 2 - inset);
            float t = Math.min(dx == 0 ? Float.POSITIVE_INFINITY : halfW / Math.abs(dx),
                               dy == 0 ? Float.POSITIVE_INFINITY : halfH / Math.abs(dy));
            canvas.save();
            canvas.translate(cx + t * dx, cy + t * dy);
            canvas.rotate((float) Math.toDegrees(Math.atan2(dy, dx)));
            canvas.scale(density, density);
            drawMarker(canvas, heading, skin.palette[13]);
            canvas.restore();
        }

        private void drawMarker(Canvas canvas, Path shape, int fill) {
            paint.setStyle(Paint.Style.FILL_AND_STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(2);
            paint.setColor(skin.palette[3]);
            canvas.drawPath(shape, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fill);
            canvas.drawPath(shape, paint);
        }

        @Override protected void onDraw(Canvas canvas) {
            if (bounds.isEmpty()) {
                // No chart in a room with a snapshot (a load, fade or title): the last chart of this room dimmed,
                // else the panel colour and a line; before the first snapshot, blank (§9).
                if (lastArt != null && lastArtKey == location && location != 0) {
                    float k = Math.min(getWidth() / (float) lastArt.getWidth(), getHeight() / (float) lastArt.getHeight());
                    float w = lastArt.getWidth() * k, h = lastArt.getHeight() * k;
                    dimmed.set((getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2);
                    paint.setColor(0x60ffffff);
                    canvas.drawBitmap(lastArt, null, dimmed, paint);
                } else if (menu != Snapshot.NONE) {
                    paint.setColor(0xffffffff);
                    drawTag(canvas, word("No map here"), getWidth() / 2f, getHeight() / 2f, small);
                }
                return;
            }
            paint.setColor(0xffffffff);
            canvas.drawBitmap(image, null, bounds, paint);
            int[] walk = menu.walk;
            if (walk.length >= 2 && (guidePin < 0 || guidePin >= pinLabels.length || (kind(guidePin) & GUIDED_EXIT) == 0)) {
                // The current leg's end (a landing or takeoff) when later legs follow, else the walk's end.
                int end = menu.stop >= 0 && 2 * menu.stop + 1 < walk.length ? 2 * menu.stop : walk.length - 2;
                float x = chartX(walk[end]), y = chartY(walk[end + 1]);
                paint.setColor(0xff402218);
                canvas.drawCircle(x, y, CompanionSkin.dp(getContext(), 6), paint);
                paint.setColor(0xffffc15a);
                canvas.drawCircle(x, y, CompanionSkin.dp(getContext(), 4), paint);
            }
            int hiddenExit = offscreenExit();
            drawDoorways(canvas, hiddenExit, false);
            drawChests(canvas, false);
            // The line over the other pins and under its goal pin and the party, so its last stretch stays
            // in sight (C0025) and the goal's letter stays readable.
            if (walk.length >= 4) {
                street.rewind();
                street.moveTo(chartX(walk[0]), chartY(walk[1]));
                for (int i = 2; i + 1 < walk.length; i += 2) street.lineTo(chartX(walk[i]), chartY(walk[i + 1]));
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setStrokeWidth(CompanionSkin.dp(getContext(), 5));
                paint.setColor(0xff402218);
                canvas.drawPath(street, paint);
                paint.setStrokeWidth(CompanionSkin.dp(getContext(), 3));
                paint.setColor(0xffffc15a);
                canvas.drawPath(street, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            drawDoorways(canvas, hiddenExit, true);
            drawChests(canvas, true);
            float density = getResources().getDisplayMetrics().density;
            if (hasPartyMarker()) {
                canvas.save();
                canvas.translate(chartX(markerX), chartY(markerY));
                canvas.scale(density, density);
                canvas.save();
                canvas.rotate(markerFacing * (360f / 65536));
                drawMarker(canvas, heading, skin.palette[1]);
                canvas.restore();
                drawChestBearing(canvas, density);
                canvas.restore();
            }
            if (hiddenExit >= 0) drawEdgeArrow(canvas, hiddenExit, density);
            drawRing(canvas, heldPin >= 0 ? heldPin : pending != null && pending.pin >= 0 ? pending.pin : padPin);
        }
    }
}
