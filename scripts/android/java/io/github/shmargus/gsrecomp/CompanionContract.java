package io.github.shmargus.gsrecomp;

import android.util.Log;

// The values Java mirrors from android_companion.h, compared once per process with the ones native returns
// (android_companion.cpp, CompanionContract_values, in this order). A difference is logged by name and refuses
// the companion (CompanionActivity), so a shifted value never retargets a request.
final class CompanionContract {
    private CompanionContract() {}

    private static native int[] values();

    // Name, Java's value.
    private static final Object[] JAVA = {
            "SURFACE_BATTLE", CompanionView.SURFACE_BATTLE, "SURFACE_MAP", CompanionView.SURFACE_MAP,
            "SURFACE_PARTY", CompanionView.SURFACE_PARTY, "SURFACE_TOWN", CompanionView.SURFACE_TOWN,
            "SURFACE_JOURNAL", CompanionView.SURFACE_JOURNAL, "SURFACE_SETTINGS", CompanionView.SURFACE_SETTINGS,
            "BATTLE_AIM", CompanionView.BATTLE_AIM, "BATTLE_ACCEPT", CompanionView.BATTLE_ACCEPT,
            "BATTLE_TAP", CompanionView.BATTLE_TAP, "BATTLE_BACK", CompanionView.BATTLE_BACK,
            "BATTLE_CONTINUE", CompanionView.BATTLE_CONTINUE,
            "Settings VOLUME", CompanionSettingsPanel.VOLUME, "Settings MUTE", CompanionSettingsPanel.MUTE,
            "Settings FPS", CompanionSettingsPanel.FPS, "Settings SHARP", CompanionSettingsPanel.SHARP,
            "Settings VSYNC", CompanionSettingsPanel.VSYNC, "Settings MODE", CompanionSettingsPanel.MODE,
            "Settings ASPECT", CompanionSettingsPanel.ASPECT, "Settings PUZZLE_HINTS", CompanionSettingsPanel.PUZZLE_HINTS,
            "Settings MENU", CompanionSettingsPanel.MENU,
            "Town HEADER", CompanionTownPanel.State.HEADER, "Town ROW", CompanionTownPanel.State.ROW,
            "Town CARD", CompanionTownPanel.State.CARD,
            "Journal SHOW_ALL", CompanionJournalPanel.State.SHOW_ALL,
            "Journal CHESTS_ONLY", CompanionJournalPanel.State.CHESTS_ONLY,
            "Journal WANTED", CompanionJournalPanel.State.WANTED,
            "Party HERO_WORDS", CompanionPartyPanel.State.HERO_WORDS, "Party ROW_WORDS", CompanionPartyPanel.State.ROW_WORDS,
            "Party TARGET_PARTY", CompanionPartyPanel.State.TARGET_PARTY,
            "Party TARGET_FIELD", CompanionPartyPanel.State.TARGET_FIELD,
            "Party TARGET_L", CompanionPartyPanel.State.TARGET_L, "Party TARGET_R", CompanionPartyPanel.State.TARGET_R,
            "Party CHOICE_AIM", CompanionPartyPanel.State.CHOICE_AIM,
            "Party TOKEN_SHIFT", CompanionPartyPanel.State.TOKEN_SHIFT, "Party TOKENS", CompanionPartyPanel.State.TOKENS,
            "PARTY_USE", CompanionView.PARTY_USE, "PARTY_TAP", CompanionView.PARTY_TAP,
            "Party EQUIPPED", CompanionPartyPanel.State.EQUIPPED, "Party BROKEN", CompanionPartyPanel.State.BROKEN,
            "Party NEW", CompanionPartyPanel.State.NEW,
            "Battle LAYOUT_WORD", CompanionBattlePanel.State.LAYOUT_WORD,
            "Battle OPENING_WORD", CompanionBattlePanel.State.OPENING_WORD,
            "Battle MESSAGE_WORD", CompanionBattlePanel.State.MESSAGE_WORD,
            "Battle BACK_WORD", CompanionBattlePanel.State.BACK_WORD,
            "Battle ACTOR_WORD", CompanionBattlePanel.State.ACTOR_WORD,
            "Battle CURSOR_WORD", CompanionBattlePanel.State.CURSOR_WORD,
            "Battle AIMED_WORD", CompanionBattlePanel.State.AIMED_WORD,
            "Battle LIST_KIND_WORD", CompanionBattlePanel.State.LIST_KIND_WORD,
            "Battle STATE_WORDS", CompanionBattlePanel.State.STATE_WORDS,
            "Battle ENEMY_WORDS", CompanionBattlePanel.State.ENEMY_WORDS,
            "Battle HERO_WORDS", CompanionBattlePanel.State.HERO_WORDS,
            "Battle ROW_WORDS", CompanionBattlePanel.State.ROW_WORDS,
            "CHOOSE_SCREEN", CompanionActivity.CHOOSE_SCREEN, "MENU_SHOWING", CompanionActivity.MENU_SHOWING,
            "REQUEST_COMPANION", CompanionActivity.REQUEST_COMPANION,
            "Map LETTER_TAG", CompanionMapPanel.LETTER_TAG,
            "Map CLOSE", CompanionMapPanel.Snapshot.CLOSE,
            "Map STOP", CompanionMapPanel.Snapshot.STOP,
            "Map PLACES", CompanionMapPanel.Snapshot.PLACES,
            "Map TREASURE", CompanionMapPanel.Snapshot.TREASURE,
            "Map EXITS", CompanionMapPanel.Snapshot.EXITS,
            "Map EXIT_ROW", CompanionMapPanel.Snapshot.EXIT_ROW,
            "Map LOOK", CompanionMapPanel.Snapshot.LOOK,
            "Map GO_THERE", CompanionMapPanel.Snapshot.GO_THERE,
            "Map STARTED", CompanionMapPanel.Snapshot.STARTED,
            "Map OPENED", CompanionMapPanel.Snapshot.OPENED,
            "Map CLOSED", CompanionMapPanel.Snapshot.CLOSED,
            "Map REFUSED", CompanionMapPanel.Snapshot.REFUSED,
            "Map UNROUTABLE", CompanionMapPanel.Snapshot.UNROUTABLE,
            "Map TREASURE_REASON", CompanionMapPanel.Snapshot.TREASURE_REASON,
            "Map NO_DOOR_DESTINATION", CompanionMapPanel.Snapshot.NO_DOOR_DESTINATION,
            "Map NO_NEXT_CHART", CompanionMapPanel.Snapshot.NO_NEXT_CHART,
            "Map WORLD_EXIT", CompanionMapPanel.Snapshot.WORLD_EXIT,
            "Map ROUTES_PENDING", CompanionMapPanel.Snapshot.ROUTES_PENDING,
            "Map ROW_CARD", CompanionMapPanel.Snapshot.ROW_CARD,
            "Map ROW_FLAGS", CompanionMapPanel.Snapshot.ROW_FLAGS,
            "Map ROW_X", CompanionMapPanel.Snapshot.ROW_X,
            "Map ROW_Y", CompanionMapPanel.Snapshot.ROW_Y,
            "Map ROW_TAG", CompanionMapPanel.Snapshot.ROW_TAG,
            "Map ROW_FIELDS", CompanionMapPanel.Snapshot.ROW_FIELDS,
            "Map ROW_ROUTABLE", CompanionMapPanel.Snapshot.ROW_ROUTABLE,
            "Map ROW_CURRENT", CompanionMapPanel.Snapshot.ROW_CURRENT,
            "Map ROW_CROSSED", CompanionMapPanel.Snapshot.ROW_CROSSED,
            "Map ROW_UNEXPLORED", CompanionMapPanel.Snapshot.ROW_UNEXPLORED,
            "Map ROW_LOOK", CompanionMapPanel.Snapshot.ROW_LOOK,
            "Map ROW_JOURNAL", CompanionMapPanel.Snapshot.ROW_JOURNAL,
            "Map ANSWER_OPENING", CompanionMapPanel.Snapshot.ANSWER_OPENING,
            "Map ANSWER_ROUTE", CompanionMapPanel.Snapshot.ANSWER_ROUTE,
            "Map ANSWER_OUTCOME", CompanionMapPanel.Snapshot.ANSWER_OUTCOME,
            "Map ANSWER_REASON", CompanionMapPanel.Snapshot.ANSWER_REASON,
            "Map ROUTE_STATE", CompanionMapPanel.Snapshot.ROUTE_STATE,
            "Map ROUTE_SET", CompanionMapPanel.Snapshot.ROUTE_SET,
            "Map SHEET", CompanionMapPanel.Snapshot.SHEET,
            "Map PAD_FREE_KEYS", CompanionMapPanel.Snapshot.PAD_FREE_KEYS,
            "Map STATUS_WORDS", CompanionMapPanel.Snapshot.STATUS_WORDS,
            "Map PAD_Y", CompanionMapPanel.Snapshot.PAD_Y,
            "Map PAD_X", CompanionMapPanel.Snapshot.PAD_X,
            "Map PAD_L2", CompanionMapPanel.Snapshot.PAD_L2,
            "Map PAD_R2", CompanionMapPanel.Snapshot.PAD_R2,
            "Map IDLE", CompanionMapPanel.Snapshot.IDLE,
            "Map REACHED", CompanionMapPanel.Snapshot.REACHED,
            "Map WALK", CompanionMapPanel.Snapshot.WALK,
            "Map STUCK", CompanionMapPanel.Snapshot.STUCK,
            "Map FINDING_FLOORS", CompanionMapPanel.Snapshot.FINDING_FLOORS,
            "Map FINDING_ROAD", CompanionMapPanel.Snapshot.FINDING_ROAD,
            "Map EXPLORE", CompanionMapPanel.Snapshot.EXPLORE,
            "Map ARRIVED", CompanionMapPanel.Snapshot.ARRIVED,
            "Map NO_CROSSED_ROUTE", CompanionMapPanel.Snapshot.NO_CROSSED_ROUTE,
            "Map NO_LANDING", CompanionMapPanel.Snapshot.NO_LANDING,
            "Map NO_CHART", CompanionMapPanel.Snapshot.NO_CHART,
            "Map NO_ROUTE", CompanionMapPanel.Snapshot.NO_ROUTE,
            "Map LEAVE", CompanionMapPanel.Snapshot.LEAVE,
            "SOUND_MOVE", CompanionView.SOUND_MOVE,
            "SOUND_SELECT", CompanionView.SOUND_SELECT,
            "SOUND_BACK", CompanionView.SOUND_BACK,
    };
    private static Boolean holds;

    static synchronized boolean holds() {
        if (holds != null) return holds;
        int[] theirs;
        try {
            theirs = values();
        } catch (UnsatisfiedLinkError e) {
            theirs = null;
        }
        int count = JAVA.length / 2;
        boolean same = theirs != null && theirs.length == count;
        if (!same) {
            Log.e(CompanionActivity.TAG, "Companion contract: native sends " + (theirs == null ? "none" : theirs.length)
                    + " values, Java has " + count);
        } else {
            for (int i = 0; i < count; i++) {
                int mine = (Integer) JAVA[2 * i + 1];
                if (theirs[i] == mine) continue;
                Log.e(CompanionActivity.TAG, "Companion contract: " + JAVA[2 * i] + " is " + mine + " in Java, "
                        + theirs[i] + " in native");
                same = false;
            }
        }
        holds = same;
        if (same) Log.i(CompanionActivity.TAG, "Companion contract holds: " + count + " values");
        else Log.e(CompanionActivity.TAG, "Companion refused: Java and native disagree");
        return same;
    }
}
