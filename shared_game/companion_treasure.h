// Called on the game thread with the current area's stock tracker sample.
#pragma once
#include "android_companion.h"
#include "companion_junctions.h"
#include "treasure_tracker.h"
#include <tuple>

namespace gsr::companion_treasure {
// A chest's one key on the Map (pin, Chests row) and the Journal: above the live Map's 16-bit
// doorways and below its service and place actions. `number` is 1-based in treasure_tracker::all.
inline int key(int number) { return (2 << 16) + number; }
inline int number(int key) {
    const int n = key - (2 << 16);
    return n > 0 && std::size_t(n) <= treasure_tracker::all.size() ? n : 0;
}
inline std::string label(int number, bool contents) {
    namespace tt = treasure_tracker;
    return tt::entry_description(*tt::game, tt::entry(number - 1, contents), contents);
}

struct Row {
    treasure_tracker::Entry entry;
    int key;
    unsigned place;
    std::string reason;
};

// The Journal's Treasure page (companion_journal.h publishes it with the Djinn page): the party's place first,
// then every other place under its name. A row with a route from here (`routes`, by treasure index; the
// router's `start_treasure` takes its key) has Map; one with none says why. `chosen`: the treasure goal (0: none).
inline void page(CompanionJournal& out, bool located, int location, std::span<const companion_map::TreasureRoute> routes,
                 int chosen, bool chests) {
    namespace tt = treasure_tracker;
    const auto& game = *tt::game;
    const int place = located ? tt::current_place.load(std::memory_order_relaxed) : -1;
    const bool contents = gbarecomp::game_option_get(tt::kContentsKey, 0) != 0;

    std::vector<Row> rows;
    for (std::size_t i = 0; i < tt::all.size(); ++i) {
        const auto& t = tt::all[i];
        if (!tt::listed(t, chests)) continue;
        const int number = int(i + 1);
        Row row{tt::entry(i, contents), -key(number), t.place, {}};
        if (!row.entry.taken && i < routes.size()) {
            if (routes[i].via) row.key = key(number);
            else row.reason = routes[i].reason;
        }
        rows.push_back(std::move(row));
    }
    const std::string name = place >= 0 ? tracker_text::name(game.places[place])
                                        : gbarecomp::ui_text("No tracked treasure here");
    // The party's place first with the chosen entry first in its place, then the other places in tracker
    // order (gifts with their place's treasures), rows in stock tracker order.
    const int picked = chosen ? key(chosen) : 0;
    auto order = [&](const Row& row) {
        return std::tuple{row.place != unsigned(place), row.place, std::abs(row.key) != picked};
    };
    std::stable_sort(rows.begin(), rows.end(), [&](const Row& a, const Row& b) { return order(a) < order(b); });
    auto& labels = out.rows;
    auto& keys = out.keys;
    labels.clear();
    keys.clear();
    int done = 0, here = 0;
    unsigned heading = ~0u;
    for (const auto& row : rows) {
        if (row.place != unsigned(place) && row.place != heading) {
            labels.push_back(row.place < game.places.size() ? tracker_text::name(game.places[row.place]) : "");
            keys.push_back(0);
            heading = row.place;
        }
        std::string label = row.entry.taken ? "✓ " : "";
        label += tt::entry_description(game, row.entry, contents);
        if (!row.reason.empty()) label += "\n" + row.reason;
        labels.push_back(std::move(label));
        keys.push_back(row.key);
        if (row.place == unsigned(place)) ++here, done += row.entry.taken;
    }
    out.progress = place >= 0 ? tracker_text::format("%s  %d/%d",
        gbarecomp::ui_text(chests ? "Chests" : "Treasures"), done, here) : "";
    out.location = location;
    out.area = name;
    out.selected = picked;
}
} // namespace gsr::companion_treasure
