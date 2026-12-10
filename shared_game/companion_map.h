// Android Map companion. Sample on the emulation thread, before the
// optional GPU field capture. Never run the guest map menu to obtain a chart.
#pragma once
#include "android_companion.h"
#include "companion_battle_opening.h"
#include "companion_journal.h"
#include "companion_treasure.h"
#include "companion_junctions.h"
#include "companion_field_puzzle.h"
#include "companion_sea_passage.h"
#include "companion_town_map.h"
#include "companion_world_route.h"
#include "custom_battle.h"
#include "gba_bus.h"
#include "gba_ppu.h"
#include "runtime.h"
#include "runtime_bus_bridge.h"
#include "treasure_tracker.h"
#include <chrono>
#include <numbers>
#include <optional>
#include <tuple>

namespace gsr::companion_map {
struct Chart {
    std::vector<std::uint8_t> tiles; // 8x8 tiles, 8 bits per pixel
    std::vector<std::uint16_t> palette;
    bool set_palette(const std::uint8_t* rom, std::size_t bytes, std::size_t at, unsigned colors) {
        if (at > bytes || colors * 2u > bytes - at) return false;
        palette.resize(colors);
        for (unsigned i = 0; i < colors; ++i)
            palette[i] = rom[at + 2 * i] | (rom[at + 2 * i + 1] << 8);
        palette[0] = 0; // Both stock loaders clear the backdrop after DMA.
        return true;
    }
};
// A reward the field placed: its actor, or where the game keeps no actor for it (a Seal jar or barrel
// tile), `at` (raw x/z) and the floor `height` it is searched from.
struct ChestActor { unsigned flag, actor; Point at{}; int height = 0; };
// A reward the cartridge places in a room before it loads: its flag and spot (raw x/z; x < 0: none it
// gives, or a placeholder the field moves). `unmarked`: the room's sheet loaded and marks no tile for it.
struct TreasureSite { unsigned flag, room; Point spot{-1, -1}; bool unmarked = false; };
// A walk the world search cannot find on the cartridge's ground masks (a crossing they miss), to the
// walk-on trigger of the place at `room`/`door`, in world units.
struct WorldEntrance {
    unsigned room, door;
    std::span<const Point> approach;
};
struct WorldPieceChange { unsigned gate, cell, piece; };
struct RoadAtlas {
    unsigned directory_file;
    std::span<const WorldPieceChange> changes;
};
struct Game {
    int width, height;
    unsigned field_slot, scene_offset, actor_slot, area_text;
    unsigned stock_bg1;
    Point (*project)(int x, int z);
    bool (*load)(const gba::GbaBus&, Chart&);
    void (*chest_actors)(gba::GbaBus&, unsigned field, unsigned room, std::vector<ChestActor>&);
    // The rewards the cartridge keeps for `room`, read before it loads (`TreasureSites`).
    void (*treasure_sites)(const gba::GbaBus&, ChamberReader&, unsigned room, std::vector<TreasureSite>&);
    unsigned file_table;
    DoorGrid door_grid;
    ServiceModule services; // towns' keepers and scripted doors (companion_chamber_preview.h)
    std::span<const WorldEntrance> entrances;
    // A town reached by a scripted world event that `ChamberReader::world_connections` does not report
    // (Seal's Vault: no icon, no walk-on cell) has nothing to aim for: its gate on the world, and the room
    // key that gate lands in (-1: none, where the cartridge's own places cover every town).
    Point town_trigger;
    int town_landing = -1;
    gbarecomp::WorldMapSource& (*world_source)();
    RoadAtlas roads;
    // The field's actor list (`standing_tiles`): the RAM word that holds it (0: not read) and a record's size.
    unsigned actor_list, actor_record;
    unsigned world_icons = 0;
    std::span<const PuzzleCrossing> puzzles{};
    // A stock window (menu, dialogue, portrait) is up: its art can replace the field's tiles and colours.
    bool (*window_open)(gba::GbaBus&) = nullptr;
    unsigned ship_flag = 0;
    unsigned alternate_chart = 0; // only meaningful while the stock chart is open
    const std::uint8_t* (*foot_masks)(const gba::GbaBus&) = nullptr;
    int (*mask_set)(std::uint8_t) = nullptr;
    unsigned sailing_sine = 0, travel_mode = 0;
    int (*icon_radius)(const gba::GbaBus&, unsigned sprite) = nullptr;
    Point (*mooring)(gba::GbaBus&) = nullptr; // saved 16.16 world coordinates
    bool (*can_board)(gba::GbaBus&, Point, Point, int) = nullptr;
    bool (*can_fly)(gba::GbaBus&) = nullptr;
    int (*party_pp)(gba::GbaBus&) = nullptr; // current PP summed over the joined party (flight range)
    const SeaPassage* sea_passage = nullptr;
};

inline bool aboard(gba::GbaBus& bus, const Game& game) { return game.ship_flag && bus.read16(game.ship_flag); }

// The one reader of the cartridge's chambers: exits, destinations, keepers and scripted doors (`game.services`).
inline ChamberReader chambers(const gba::GbaBus& bus, const Game& game) {
    const auto& data = *treasure_tracker::game;
    return {bus, game.file_table, data.room_records, data.current_room, game.door_grid, game.services};
}

// Ship, helm, wings and mooring, read once per sample for every travel decision.
// Seal has no ship: it stays ashore with no mooring and no wings.
struct TravelState {
    bool aboard = false;
    int helm = 0;   // field travel mode while aboard: 7 at the helm, 8 airborne
    bool wings = false;
    Point mooring;  // saved 16.16 world position while ashore
    int range = 0;  // flight in world units the party's PP lasts (C0062)
    static TravelState read(gba::GbaBus& bus, const Game& game) {
        TravelState s;
        s.aboard = companion_map::aboard(bus, game);
        s.helm = s.aboard ? bus.read8(game.travel_mode) : 0;
        if (!game.mooring || game.sailing_sine + 2048u > bus.rom_size()) return s;
        s.mooring = game.mooring(bus);
        s.wings = game.can_fly && game.can_fly(bus);
        // 2 units a frame; the first PP goes 41 frames after take-off, then one every 10 frames
        // (C0062: 20 * PP + 62 from the helm). Airborne, the next drain may be one frame away:
        // 20 * (PP - 1) holds at the helm and in the air alike, so a take-off keeps the route.
        if (s.wings && game.party_pp) s.range = std::max(0, 20 * game.party_pp(bus) - 20);
        return s;
    }
    WorldTravel as(Travel mode) const { return {mode, mode == Travel::Walk ? mooring : Point{}, wings, range}; }
};

inline std::string area_name(const gba::GbaBus& bus, unsigned room, unsigned door, unsigned base) {
    const auto& g = *treasure_tracker::game;
    bool found = false;
    const auto id = treasure_tracker::entrance_location(g, bus.rom_ptr(), bus.rom_size(), room, door, &found);
    if (found) {
        const auto& text = *tracker_text::config;
        mods::TextEncoder decoder({bus.rom_ptr(), bus.rom_size()}, text.text_table, text.tree_table);
        std::string name;
        if (decoder.decode(base + id, &name)) return tracker_text::utf8(name);
    }
    return {};
}

// Where the field's spawn record placed the party (x, z - height); none while no field holds one.
inline Point spawn_point(gba::GbaBus& bus, const Game& game) {
    const unsigned field = bus.read32(game.field_slot);
    if (!ram_block(field, 4, 4)) return {};
    const unsigned spawn = bus.read32(field);
    if (!ram_block(spawn, 24, 4) || bus.read16(spawn) != bus.read32(game.actor_slot)) return {};
    auto integer = [&](unsigned at) { return int(std::int16_t(bus.read16(spawn + at + 2))); };
    return {integer(8), integer(16) - integer(12)};
}
inline Point actor_position(gba::GbaBus& bus, unsigned actor, bool local) {
    if (!ram_block(actor, 0x14, 4)) return {};
    const auto x = static_cast<std::int32_t>(bus.read32(actor + 8));
    const auto z = static_cast<std::int32_t>(bus.read32(actor + 16));
    if (!local) return {x >> 16, z >> 16};
    const auto height = static_cast<std::int32_t>(bus.read32(actor + 12));
    // Scripted arrivals can leave an allocated, unplaced actor at the origin.
    if (x == 0 && height == 0 && z == 0 && bus.read8(actor + 4) == 0) return {};
    return {x >> 16, static_cast<int>((std::int64_t(z) - height) >> 16)};
}

inline unsigned party_actor(gba::GbaBus& bus, const Game& game, unsigned field, bool sailing) {
    const unsigned slot = sailing ? 8 : bus.read32(game.actor_slot);
    return field_actor(bus, field, slot);
}

// The 16px tiles of the drawn floor the party's `leader` cannot walk into for a standing actor. The stock
// field step (Seal 0800EBEC, Age 08027064) runs through the 64 records of `game.actor_list`: one in use
// (+0 not zero) with the solid bit (+0x59 bit 0), other than the leader, stops the leader when the point
// 4px ahead of it comes within (leader +0x20 - 2) + (actor +0x20 - 2) of the actor's x, height, z (Seal
// 0800EBA0, Age 08026F80). A tile counts when one of its four 8px walk cells, on its own ground, is that
// close to an actor; the party's own tile never does.
inline std::bitset<128 * 128> standing_tiles(gba::GbaBus& bus, const Game& game, const Chamber& chamber,
                                             unsigned leader) {
    std::bitset<128 * 128> tiles;
    const auto [grid, heights, terrain] = floor_planes(chamber, game.door_grid);
    if (!grid || !game.actor_list || !ram_block(leader, 0x5c, 4)) return tiles;
    const unsigned list = bus.read32(game.actor_list);
    const int own = bus.read16(leader + 0x20) - 2;
    auto integer = [&](unsigned at) { return static_cast<std::int32_t>(bus.read32(at)) >> 16; };
    for (unsigned i = 0; i < 64; ++i) {
        const unsigned actor = list + i * game.actor_record;
        if (actor == leader || !ram_block(actor, 0x5c, 4) || !bus.read32(actor) || !(bus.read8(actor + 0x59) & 1))
            continue;
        const int reach = own + bus.read16(actor + 0x20) - 2;
        const int x = integer(actor + 8), y = integer(actor + 12), z = integer(actor + 16);
        if (reach <= 0 || reach > 64) continue; // field radii are a few px; a larger one is no actor we know
        for (int cz = std::max(0, (z - reach) / 8); cz <= std::min(255, (z + reach) / 8); ++cz)
            for (int cx = std::max(0, (x - reach) / 8); cx <= std::min(255, (x + reach) / 8); ++cx) {
                const int dx = cx * 8 + 4 - x, dz = cz * 8 + 4 - z;
                const int dy = y - ground_level(grid, heights, terrain, game.door_grid, cx * 8 + 4, cz * 8 + 4);
                if (dx * dx + dy * dy + dz * dz < reach * reach) tiles.set(cz / 2 * 128 + cx / 2);
            }
    }
    const Point party = actor_position(bus, leader, false);
    if (party.x >= 0 && party.y >= 0 && party.x < 2048 && party.y < 2048) tiles.reset(party.y / 16 * 128 + party.x / 16);
    return tiles;
}

// Room and ground-grid component stay the same when the party returns to
// the junction by a different entrance. Keep routes distinct on scripted tiles.
struct DoorHistory {
    DoorTrail trail;
    std::map<int, std::vector<std::pair<unsigned, int>>> walks;

    std::span<const std::pair<unsigned, int>> walked_from(int landing) const {
        const auto it = walks.find(landing);
        if (it == walks.end()) return {};
        return it->second;
    }
    int source = -1, arrival = -1;
    bool unloaded = false;
    int spawn_key = -1;
    unsigned long long spawn_epoch = 0, spawn_frames = 0;
    bool spawn_battle = false;
    Point spawn_at, spawn_live;

    // Where the party entered the room it is in, followed every VBlank, attached or not. The spawn
    // record names it, but a random battle's return to the field writes it where the party stood
    // (Seal Altmiller): a placement after a battle is no arrival. Any other placement is: a new room
    // or entry, a loaded state, the field rebuilt by Retreat (even at the same spot).
    void track_arrival(int key, Point live) {
        if (spawn_frames != companion_battle_opening::battle_frames) spawn_battle = true;
        spawn_frames = companion_battle_opening::battle_frames;
        const bool placed = live.x >= 0 && (live.x != spawn_live.x || live.y != spawn_live.y);
        if (key != spawn_key || spawn_epoch != g_runtime_state_epoch) {
            spawn_key = key;
            spawn_epoch = g_runtime_state_epoch;
            spawn_at = live;
            spawn_battle = false;
        } else if (placed) {
            if (!spawn_battle || spawn_at.x < 0) spawn_at = live;
            spawn_battle = false;
        }
        spawn_live = live;
    }
    Threshold departure{};
    unsigned long long epoch = 0, revision = 0;
    // The story flag bank's revision, bumped when the bank differs: what was built under another is stale.
    std::array<std::uint8_t, 512> bank{};
    unsigned long long flag_revision = 0;

    void sync(gba::GbaBus& bus, bool title = false) {
        if (trail.restore(bus, title || epoch != g_runtime_state_epoch)) {
            source = arrival = -1;
            walks.clear();
            ++revision;
        }
        if (const auto* now = bus.ewram_ptr() + kFlagBank; !std::equal(bank.begin(), bank.end(), now)) {
            std::copy_n(now, bank.size(), bank.begin());
            ++flag_revision;
        }
        if (epoch != g_runtime_state_epoch) scripted_key = -1; // a load is no crossing
        epoch = g_runtime_state_epoch;
    }

    // The scripted doors of the room the Map last drew, by event id (`ChamberReader::scripted_doors`),
    // and the thresholds it drew for their routes; where it last saw the party there (raw x/z).
    int scripted_key = -1;
    ScriptedDoors scripted;
    std::vector<Doorway> scripted_cells;
    Point last_party;

    void drawn(int key, const ScriptedDoors& doors, const std::vector<Doorway>& drawn_doors, Point party) {
        scripted_key = key;
        last_party = party;
        scripted = doors;
        scripted_cells.clear();
        for (const auto& d : drawn_doors)
            if (std::any_of(doors.begin(), doors.end(), [&](const auto& e) { return e.second == d.route; }))
                scripted_cells.push_back(d);
    }
    // A scripted door's accepted event (type 2) is dispatched without the lookup `departing` follows. The
    // first placed sample in another room takes the departure from the last drawn room's scripted
    // threshold whose cartridge route leads here, the one nearest where the Map last saw the party
    // when several do (Age Loho room 266: routes 6, 8 and 9 land at (267,6)); `arrived` then confirms it.
    void infer(gba::GbaBus& bus, const Game& game, int key) {
        const int from = std::exchange(scripted_key, -1); // one try per drawn room
        if (from < 0 || key == from || scripted_cells.empty() || !treasure_tracker::game) {
            if (key == from) scripted_key = from;
            return;
        }
        const unsigned room = unsigned(from) >> 16, entry = from & 0xffff;
        auto reader = chambers(bus, game);
        std::optional<Threshold> found;
        long best = 0;
        bool tied = false;
        for (const auto& d : scripted_cells) {
            if (reader.destination(room, entry, d.route, false) != key) continue;
            if (found && found->route == d.route && found->first_cell == d.first_cell) continue;
            const long dx = d.first_cell % 128 * 16 + 8 - last_party.x, dz = d.first_cell / 128 * 16 + 8 - last_party.y;
            const long distance = dx * dx + dz * dz;
            if (found && distance == best) tied = true;
            if (found && distance >= best) continue;
            found = Threshold{room, d.route, d.first_cell};
            best = distance;
            tied = false;
        }
        if (!found || tied) return;
        source = from;
        arrival = -1;
        unloaded = true;
        departure = *found;
    }

    // Both fields can dispatch a walk-on event and unload before the next
    // VBlank. Capture the accepted event here and confirm the live arrival
    // before marking either side. A scripted door (type 2) takes the route its
    // handler passes to the exit routine; one the cartridge dispatches without
    // this lookup is inferred on arrival (`infer`).
    void departing(gba::GbaBus& bus, const Game& game, unsigned event) {
        sync(bus);
        const unsigned type = ram_block(event, 12, 4) ? bus.read32(event) & 15 : 0;
        if ((type != 1 && type != 2) || !treasure_tracker::game) return;
        const unsigned field = bus.read32(game.field_slot);
        if (!ram_block(field, 0x314, 4) || bus.read8(field + game.scene_offset) != 2) return;
        const unsigned room_at = 0x02000000u + treasure_tracker::game->current_room;
        const unsigned room = bus.read16(room_at);
        if (room <= 2 || room != bus.read16(room_at + 8)) return;
        unsigned route = bus.read16(event + 8);
        if (type == 2) {
            const auto door = std::find_if(scripted.begin(), scripted.end(), [&](const auto& d) {
                return d.first == bus.read8(event + 4);
            });
            if (scripted_key != int((room << 16) | bus.read16(room_at + 2)) || door == scripted.end()) return;
            route = door->second;
        }
        source = int((room << 16) | bus.read16(room_at + 2));
        arrival = -1;
        unloaded = false;
        const unsigned grid = bus.read32(field_game_profile().layer_record_addr +
                                         (game.door_grid == DoorGrid::PackedHeight ? 0x2c : 0x30));
        int first = -1;
        if (ram_block(grid, 128 * 128 * 4, 4)) {
            const Point party = actor_position(bus, party_actor(bus, game, field, aboard(bus, game)), false);
            first = crossed_threshold(bus.ewram_ptr() + (grid - 0x02000000u), party, bus.read8(event + 4));
        }
        departure = {room, route, first};
    }

    bool arrived(gba::GbaBus& bus, const Game& game, int key, bool field_ready, bool dungeon, bool world) {
        if (arrival != key) arrival = -1;
        if (source < 0 && field_ready && (dungeon || world)) infer(bus, game, key);
        if (source < 0) return false;
        if (!field_ready) unloaded = true;
        if ((!dungeon && !world) || (key == source && !unloaded)) return false;
        if (departure.first_cell >= 0) {
            trail.mark(bus, departure);
            auto& exits = walks[source];
            const auto edge = std::pair{departure.route, departure.first_cell};
            if (std::find(exits.begin(), exits.end(), edge) == exits.end()) exits.push_back(edge);
        }
        source = -1;
        scripted_key = -1; // the departed room's doors are spent
        arrival = dungeon ? key : -1;
        return true;
    }

    void entered(gba::GbaBus& bus, const Game& game, int key, const std::vector<Doorway>& doors) {
        if (arrival != key) return;
        const unsigned room = unsigned(key) >> 16, route = unsigned(key) & 0xffff;
        const auto [back, ambiguous] = return_door(doors, route);
        if (!back) return; // The new field may still be placing its actors.
        arrival = -1;
        if (ambiguous) return;
        // A one-way arrival beside another exit leaves that exit unexplored.
        auto reader = chambers(bus, game);
        if (reader.destination(room, route, route) == int((departure.room << 16) | departure.route))
            trail.mark(bus, {room, route, back->first_cell});
    }
};

inline DoorHistory door_history;
// Chambers and pictures other than the live room's, drawn by any search under this flag bank and trail
// (validated once per sample).
inline ChamberCache chamber_cache;

// The Map snapshot as a sample builds it. Pin actions: doorways are 16-bit routes; chests use
// companion_treasure::key.
struct MapPins : CompanionMapSnapshot {
    enum { WorldEntrancePin = 5, Guide = 8, ChestBearing = 16, GuidedExit = 32 };

    void add_doors(const std::vector<Doorway>& doors, unsigned room, const DoorHistory& history) {
        for (const auto& d : doors) {
            const bool used = history.trail.contains({room, d.route, d.first_cell});
            const int kind = (d.entrance ? 2 : 1) + (used ? 2 : 0);
            markers.insert(markers.end(), {d.pin.x, d.pin.y, kind, int(d.route)});
            const char* name = d.entrance ? "Entrance" : used ? "Crossed" : "Unexplored";
            labels.emplace_back(gbarecomp::ui_text(name)); // the pin kind marks a crossed entrance
        }
    }

    // The tag of the `i`th (from 0) lettered pin or destination: a letter, past Z its number.
    static int letter(std::size_t i) { return i < 26 ? LetterTag + int(i) : int(i) + 1; }
    static std::string tag_text(int tag) {
        return !tag ? "" : tag >= LetterTag ? std::string(1, char('A' + tag - LetterTag)) : std::to_string(tag);
    }
    // One row of the open sheet (CompanionMapSnapshot::rows): its action, label, RowFlag bits, card and the pin on
    // the card's picture with its tag.
    void add_row(int action, std::string label, int flags, int card = -1, Point pin = {-1, -1}, int tag = 0) {
        add(action, std::move(label));
        rows.insert(rows.end(), {card, flags, pin.x, pin.y, tag});
    }

    // The leading door and entrance pins (a kind below Guide); the rewards follow them.
    std::size_t door_pins() const {
        std::size_t doors = 0;
        while (doors < markers.size() / 4 && (markers[4 * doors + 2] & (Guide - 1)) != 0) ++doors;
        return doors;
    }
    // The number a reward pin with `action` (a treasure key) carries on the chart, from 1 in pin order; 0 for none.
    // The Treasure sheet numbers that reward's row the same.
    int reward_tag(int action) const {
        for (std::size_t i = door_pins(); i < markers.size() / 4; ++i)
            if (markers[4 * i + 3] == action) return int(i - door_pins() + 1);
        return 0;
    }
    // Tags each pin as the chart and its sheet rows show it: doorways and entrances lettered in pin order (one
    // alone of its kind untagged), the rewards after them numbered (`reward_tag`, a lone one too, as its row). A
    // row for a pin on the chart (a world entrance, a reward) carries the pin's tag.
    void tag_pins() {
        const std::size_t count = markers.size() / 4;
        const std::size_t doors = door_pins();
        tags.clear();
        for (std::size_t i = 0; i < count; ++i)
            tags.push_back(i >= doors ? int(i - doors + 1) : pin_ordinal(i, doors) ? letter(i) : 0);
        for (std::size_t r = 0; r < actions.size(); ++r) {
            if (rows[r * RowFields + RowTag] || !actions[r]) continue;
            for (std::size_t i = 0; i < count; ++i)
                if (markers[4 * i + 3] == actions[r]) rows[r * RowFields + RowTag] = tags[i];
        }
    }

    bool has_action(int action) const {
        for (std::size_t i = 3; i < markers.size(); i += 4)
            if (markers[i] == action) return true;
        return false;
    }

    // Pins and returns the on-chart rewards of every kind: the Journal's "chests only" option filters only its
    // own rows, never the Map.
    std::vector<ChartChest> sample_chests(gba::GbaBus& bus, const Game& game, unsigned field, unsigned room,
                                          const Chamber& chamber, const MapImage& image, const ChestCatalog& catalog) {
        namespace tt = treasure_tracker;
        std::vector<ChartChest> chests;
        const int place = tt::current_place.load(std::memory_order_relaxed);
        if (place < 0) return chests;
        const bool contents = gbarecomp::game_option_get(tt::kContentsKey, 0) != 0;
        std::vector<ChestActor> actors;
        game.chest_actors(bus, field, room, actors);
        for (const auto& chest : actors) {
            const Point lifted = chest.actor ? actor_position(bus, chest.actor, true)
                                             : Point{chest.at.x, chest.at.y - chest.height};
            const Point pin = chamber.chart_point(lifted, image);
            if (pin.x < 0) continue;
            const int number = ChestCatalog{catalog.treasures, catalog.ram}.number(chest.flag);
            if (!number || tt::all[number - 1].place != unsigned(place)) continue;
            const Point at = chest.actor ? actor_position(bus, chest.actor, false) : chest.at;
            chests.push_back({number, pin, at, at.y - lifted.y});
            markers.insert(markers.end(), {pin.x, pin.y, 0, companion_treasure::key(number)});
            labels.push_back(companion_treasure::label(number, contents));
        }
        return chests;
    }
};

// One search for a dungeon picker (junctions or exits) from the party's chamber, and
// its rows' names and pictures. It holds no goal: the planner (`DestinationRouter`) owns one. Treasure rows
// come from the cartridge instead (`TreasureSites`, `DestinationRouter::treasure_picker`).
struct DungeonSearch {
    RouteKind kind = RouteKind::Junction;
    DungeonRoutes routes;
    // Keep picker action IDs stable as the search restarts from another entrance.
    std::map<Threshold, int> door_numbers;
    int live_key = -1, next_number = 0;
    bool show_contents = false, refresh_pictures = false;
    std::vector<Threshold> live_doors;
    unsigned long long flags = 0; // the flag bank revision the search started under
    std::vector<std::string> names, chambers;
    std::vector<int> beyond; // by `names`: the room key beyond each doorway (`ChamberReader::destination`), -1 unknown

    // `choosing`: its picker is open, so a restart sends the pictures again.
    void find(gba::GbaBus& bus, const Game& game, int key, const std::vector<Doorway>& doors,
              const DoorTrail& trail, const MapImage& image, bool contents, int goal, bool choosing) {
        const unsigned room = unsigned(key) >> 16;
        std::vector<Threshold> visible;
        // The party stepping onto another floor of the room changes which doorways it reaches.
        for (const auto& d : doors)
            if (!d.unreached) visible.push_back({room, d.route, d.first_cell});
        const bool restart = key != live_key || visible != live_doors || next_number != trail.next_number() ||
                             contents != show_contents || flags != door_history.flag_revision;
        if (!restart && !routes.searching(goal)) return;

        auto reader = companion_map::chambers(bus, game);
        if (restart) {
            routes.start(reader, trail, key, doors);
            if (kind == RouteKind::Doorway) routes.add_exits(trail, doors, image, key, 0, {}, door_numbers, true);
            names.clear();
            chambers.clear();
            beyond.clear();
            refresh_pictures = choosing;
            show_contents = contents;
            live_key = key;
            live_doors = std::move(visible);
            next_number = trail.next_number();
            flags = door_history.flag_revision;
        }
        if (routes.searching(goal)) routes.advance(reader, chamber_cache, trail, kind, door_numbers);
    }
};

inline Point party_marker(gba::GbaBus& bus, const Game& game, unsigned actor) {
    const auto* io = bus.io().raw();
    const unsigned display = io[0] | (io[1] << 8);
    const bool terrain = (display & 0x0C87u) == 0x0C02u; // mode 2, both affine layers, not blanked
    const bool stock = display == 0x1340 && (io[10] | io[11] << 8) == game.stock_bg1;
    if (!terrain && !stock) return {};
    // The stock map substitutes a fixed cursor when the current location is
    // hidden. Its alternate zoom chart in Age has a different coordinate space.
    if (read_flag(bus.ewram_ptr(), 0x11C) ||
        (stock && game.alternate_chart && bus.read16(game.alternate_chart))) return {};
    const Point at = actor_position(bus, actor, false);
    if (at.x < 0) return {};
    const Point p = game.project(at.x, at.y);
    return p.x >= 0 && p.x < game.width && p.y >= 0 && p.y < game.height ? p : Point{};
}

inline MapImage world_image(const gba::GbaBus& bus, const Game& game) {
    Chart chart;
    if (!game.load(bus, chart) || chart.tiles.size() != std::size_t(game.width * game.height)) return {};
    MapImage image{game.width, game.height};
    image.pixels.reserve(chart.tiles.size());
    for (int y = 0; y < image.height; ++y) {
        for (int x = 0; x < image.width; ++x) {
            const int tile = (y / 8) * (image.width / 8) + x / 8;
            const auto ink = chart.tiles[tile * 64 + (y & 7) * 8 + (x & 7)];
            if (ink >= chart.palette.size()) return {};
            image.pixels.push_back(chart.palette[ink]);
        }
    }
    return image;
}

// The ground's height under raw spot `at` on the live chamber's floor; 0 while its planes are unloaded.
inline int ground_at(const Chamber& chamber, DoorGrid layout, Point at) {
    const auto planes = floor_planes(chamber, layout);
    if (!planes.grid || at.x < 0 || at.y < 0 || at.x >= 2048 || at.y >= 2048) return 0;
    return ground_level(planes.grid, planes.heights, planes.terrain, layout, at.x, at.y);
}
} // namespace gsr::companion_map
#include "companion_treasure_sites.h"
#include "companion_destination_router.h"
namespace gsr::companion_map {
inline void sample(gba::GbaBus& bus, const Game& game) {
    using Clock = std::chrono::steady_clock;
    static Clock::time_point next{};
    const auto now = Clock::now();
    const unsigned view = android_companion_view();
    static unsigned polled = 0;
    static DestinationRouter router;
    // A pending Map or Journal request is answered at once, before it expires; a world search still
    // running samples again next frame (each call spends a few ms, R263).
    const bool due = now >= next || router.road_busy || (view && view != polled) ||
                     android_peek_request(CompanionRequest::Map).opening ||
                     android_peek_request(CompanionRequest::Journal).opening;
    if (treasure_tracker::game) {
        const unsigned at = 0x02000000u + treasure_tracker::game->current_room;
        // The built field's room and entry: a battle requests its own room and back (Seal 510/232).
        door_history.track_arrival(int((unsigned(bus.read16(at + 8)) << 16) | bus.read16(at + 10)), spawn_point(bus, game));
    }
    // A stock window (menu, dialogue, portrait) can load its art over the field's tiles and colours
    // (Status: BG palettes 0-1 and char block 0, T15). Each call is one guest frame (VBlank): count the
    // frames since a window was last up, and have the live floor retaken once they settle.
    constexpr int kWindowSettleFrames = 30; // as the game's own room copy (tla_gpu_field.cpp)
    static int window_frames = kWindowSettleFrames;
    static bool window_retake = false;
    static unsigned long long window_epoch = 0;
    if (window_epoch != g_runtime_state_epoch || (game.window_open && game.window_open(bus))) {
        // A load can land while a window's art is still in video memory: it settles like a window.
        window_epoch = g_runtime_state_epoch;
        window_frames = 0;
        window_retake = true;
    } else if (window_frames < kWindowSettleFrames) {
        ++window_frames;
    }
    if ((!due && door_history.source < 0) || !treasure_tracker::game || !tracker_text::config) return;
    const unsigned room_at = 0x02000000u + treasure_tracker::game->current_room;
    const unsigned room = bus.read16(room_at), door = bus.read16(room_at + 2);
    const unsigned field = bus.read32(game.field_slot);
    const bool field_ready = ram_block(field, 0x314, 4);
    const unsigned map = bus.read16(room_at + 8);
    const bool world = room == 2 && map == 2 && field_ready &&
        bus.read8(field + game.scene_offset) == 3;
    const unsigned key = (room << 16) | door;
    // The title and naming screens leave a room whose entrance names location 0 or 1,
    // "Title screen" or "(Clear data)". Places start at 2, "World Map".
    static unsigned titled_key = ~0u;
    static bool titled = false;
    if (key != titled_key) {
        bool found = false;
        titled = treasure_tracker::entrance_location(*treasure_tracker::game, bus.rom_ptr(), bus.rom_size(),
                                                     room, door, &found) < 2 && found;
        titled_key = key;
    }
    // A zeroed save on the title/naming screens still has a room-table entry.
    const bool located = field_ready && (room || door || map) && room != 0xFFFF &&
                         (room != 2 || world) && !titled;
    const bool dungeon = located && room > 2 && room == map && bus.read8(field + game.scene_offset) == 2;
    // A Journal row started a route: the Journal turns to the Map.
    static bool open_chest_map = false;
    static std::string crossed_exit;
    static unsigned long long trail_revision = 0;
    static bool check_target = false;
    static bool landing = false; // a load whose first place is still to come
    const bool title = !room && !map;
    door_history.sync(bus, title);
    chamber_cache.validate(door_history.flag_revision, door_history.revision);
    if (trail_revision != door_history.revision) {
        // A load rebuilds what the trail fed; the player's goal stays while it still resolves
        // (below for a place; `settle` drops a taken chest or a crossed doorway). The title clears all.
        router = router.kept(title || titled, world, int(key));
        TreasureSites::forget();
        check_target = router.goal.target != 0;
        open_chest_map = false;
        crossed_exit.clear();
        trail_revision = door_history.revision;
        landing = true;
    }
    // The first place a load reaches (past any battle) decides a kept goal: the world chart has none, a room
    // keeps it for the search's recheck, attached or not.
    if (landing && (world || dungeon)) {
        if (world && router.recheck) router.reset_dungeon();
        landing = false;
    }
    const bool crossed = door_history.arrived(bus, game, int(key), field_ready, dungeon, world);
    if (!due && !crossed) return;
    polled = view;
    next = now + std::chrono::milliseconds(100);
    router.road_busy = false; // set again by a world search this sample leaves unfinished
    static unsigned last_key = 0;
    static bool had_location = false;
    static std::string area;
    static int browsing = -1; // Look: the looked-at room, packed room and entrance on the far side
    static ChamberPreview preview;
    static std::string preview_area;
    static unsigned long long epoch = 0;
    const bool moved = crossed || located != had_location || key != last_key || epoch != g_runtime_state_epoch;
    epoch = g_runtime_state_epoch;
    // A room change closes every Look and returns to Live; else the open sheet stays and its rows follow the new
    // room (design §3).
    if ((moved || room != map) && browsing >= 0) browsing = -1, router.picker = 0;
    if (moved) crossed_exit = crossed ? router.finish_exit(door_history.departure) : "";
    static bool unnamed = false;
    if (located != had_location || (located && key != last_key)) {
        unnamed = true;
        last_key = key;
        had_location = located;
    }
    // Without a view, only record what a later one cannot rebuild.
    if (view && std::exchange(unnamed, false)) area = located ? area_name(bus, room, door, game.area_text) : "";
    // The party's town, before a goal or the picker is placed against it.
    if (dungeon && (view || router.goal.target)) router.survey(bus, game, int(key));
    if (view && (dungeon || world)) {
        router.refresh(bus, game, world ? door : 1, world);
        // A place kept across a load ends when the loaded world no longer lists it; a service, once its
        // own town has been surveyed under the loaded flags (`settled`).
        if (check_target && router.gone(dungeon)) router.select(0);
        check_target = check_target && !router.settled(dungeon);
    } else if (dungeon || world) {
        if (world) router.entrance = int(door);
        // A place kept across a load resolves against the loaded flags before arrival is judged.
        if (check_target) {
            router.refresh(bus, game, world ? door : 1, world);
            if (router.gone(dungeon)) router.select(0);
            check_target = !router.settled(dungeon);
        }
        if (router.goal.target) {
            // Arrival by a place's area name needs the name: read once per room while a place is chosen.
            if (!world && std::exchange(unnamed, false)) area = located ? area_name(bus, room, door, game.area_text) : "";
            router.locate(game, int(key), world, area);
        }
    }
    companion_journal::take_request(); // Chests only first: the catalog below reads it
    const ChestCatalog catalog{treasure_tracker::all, bus.ewram_ptr(),
                               gbarecomp::game_option_get(treasure_tracker::kChestsOnlyKey, 0) != 0};
    const TravelState travel = dungeon || world ? TravelState::read(bus, game) : TravelState{};
    // An arrival still waits for its doorways on the chart (`DoorHistory::entered`): it is looked for as the
    // party or camera moves, and now and then at rest.
    static Clock::time_point next_record{};
    static std::array<int, 5> drawn{};
    bool record = !view && dungeon && door_history.arrival == int(key);
    if (record) {
        const Point at = actor_position(bus, party_actor(bus, game, field, travel.aboard), true);
        const auto camera = field_game_profile().camera_addr;
        const std::array<int, 5> framing{int(key), at.x, at.y, int(bus.read32(camera)), int(bus.read32(camera + 4))};
        record = framing != drawn || now >= next_record;
        drawn = framing;
        if (record) next_record = {}; // until the drawing succeeds
    }
    const bool browse_treasure = view && dungeon && android_companion_showing() == kCompanionShowsTreasure;
    Point marker;
    MapPins pins;
    static CompanionSent<MapPins> published; // a load changes its id with nothing visible
    const auto& last = published.last;
    const MapImage* art = nullptr;
    static const MapImage* sent = nullptr;
    static bool changed = false;
    static int asked_door = 0; // a live door pin's route, for this sample's doorways to resolve (`start_door`)
    // The Look chain (design §3): the rooms looked at before `browsing`, and the Exits row whose Look began it.
    static std::vector<int> looked;
    static int look_exit = 0;
    using M = CompanionMapSnapshot;
    // The answer to the last Map request taken (M::Outcome), published until the next one.
    struct Answer { int opening = 0, route = 0, outcome = M::NoAnswer, reason = M::NoReason; std::string text; };
    static Answer answer;
    static bool answer_due = false; // a request taken: its answer is published even when it repeats the last one
    // Requests name the snapshot they were made on: the published key, the state and the view.
    static CompanionSnapshotId<int> snapshot;
    const auto request = android_take_request(CompanionRequest::Map);
    const int route = request.action;
    if (companion_map_dismissed.exchange(false, std::memory_order_relaxed)) browsing = -1, router.picker = 0;
    if (!dungeon) browsing = -1;
    if (browsing < 0) looked.clear(), look_exit = 0;
    if (moved || !dungeon) asked_door = 0;
    // A negative published key identifies a preview, including a route that
    // circles back to the live chamber. Reject input from a replaced chart.
    const int source = browsing >= 0 ? ~browsing : int(key);
    const bool asked = request.opening && !moved && request.opening == snapshot.of(source, view);
    // Every request taken is answered: refused unless this sample takes it up below.
    auto answered = [&](int outcome, int reason = M::NoReason, std::string text = {}) {
        answer = {request.opening, route, outcome, reason, std::move(text)};
    };
    if (request.opening) answered(M::Refused), answer_due = true;
    // Look at the room `to` beyond a doorway (design §3): one level further, or Live when it is the party's
    // own room (N5). A world exit has no Look.
    auto draw_look = [&](int to, ChamberPreview& into) {
        auto reader = chambers(bus, game);
        return reader.draw(unsigned(to) >> 16, to & 0xffff, into) && !into.image.pixels.empty();
    };
    auto look = [&](int to) {
        ChamberPreview next_chamber;
        if (to < 0) answered(M::Unroutable, M::NoDoorDestination, gbarecomp::ui_text("No destination for this doorway"));
        else if ((to >> 16) == 2) answered(M::Unroutable, M::WorldExit, gbarecomp::ui_text("Out to the World Map"));
        else if ((unsigned(to) >> 16) == room) {
            browsing = -1; // Live instead (N5): every overlay closes
            router.picker = 0;
            answered(M::Closed);
        } else if (!draw_look(to, next_chamber)) {
            answered(M::Unroutable, M::NoNextChart, gbarecomp::ui_text("No chart of the next room"));
        } else {
            if (browsing >= 0) looked.push_back(browsing);
            browsing = to;
            preview = std::move(next_chamber);
            preview_area = area_name(bus, unsigned(to) >> 16, to & 0xffff, game.area_text);
            changed = true;
            answered(M::Opened);
        }
    };
    // A treasure key, from a Journal row (of any place) or the Map's list or pin: the one intake, from the world
    // or any room. One with no route says why; a Journal row that starts one turns the Journal to the Map.
    if ((dungeon || world) && asked && request.value == int(key) && companion_treasure::number(route)) {
        const int number = companion_treasure::number(route);
        const auto why = router.start_treasure(route, game, TreasureSites::of(bus, game));
        if (!why.empty()) {
            answered(M::Unroutable, router.places.empty() ? M::RoutesPending : M::TreasureReason, why);
        } else if (router.goal.treasure == number) { // else taken since its row was sent: refused
            answered(M::Started);
            browsing = -1; // the route shows on the live chart
            if (android_companion_showing() == kCompanionShowsTreasure) open_chest_map = true;
        }
    } else if ((dungeon || world || route == 0 || route == DestinationRouter::Close) && asked && request.value == source &&
               last.location == source) {
        // Live and Close need no drawn field (a transition between rooms); every other request does.
        const bool listed = std::find(last.actions.begin(), last.actions.end(), route) != last.actions.end();
        const bool pin = route > 0 && route < 0x10000 && last.has_action(route); // a doorway pin's route
        if (route == 0) {
            // Live: every overlay closes.
            browsing = -1;
            router.picker = 0;
            answered(M::Closed);
        } else if (route == DestinationRouter::Close) {
            // The top overlay: a Look level (redrawn from the chain), else the sheet.
            if (browsing >= 0) {
                browsing = -1;
                ChamberPreview back;
                while (!looked.empty() && browsing < 0) {
                    const int to = looked.back();
                    looked.pop_back();
                    if (draw_look(to, back)) {
                        browsing = to;
                        preview = std::move(back);
                        preview_area = area_name(bus, unsigned(to) >> 16, to & 0xffff, game.area_text);
                        changed = true;
                    }
                }
            } else {
                router.picker = 0;
            }
            answered(M::Closed);
        } else if (route == DestinationRouter::Stop) {
            // Under a Look the Exits search stays (no live sample rebuilds it there): Go there still finds the
            // row that began the chain.
            DungeonSearch kept;
            if (browsing >= 0) kept = std::move(router.search);
            router.stop();
            if (browsing >= 0) router.search = std::move(kept);
            asked_door = 0;
            answered(M::Closed);
        } else if (router.open_sheet(route)) {
            browsing = -1;
            answered(M::Opened);
        } else if (browsing < 0 && (listed || (world && last.has_action(route))) && route > 0) {
            // A Places row, or a world entrance pin.
            router.in_town = !world && router.town_here(int(key)); // the sheet's own context
            if (router.choose(route)) answered(M::Started);
        } else if (dungeon && browsing < 0 && listed && route < DestinationRouter::Unexplored) {
            if (router.choose_dungeon(route)) answered(M::Started); // an Exits row
        } else if (dungeon && browsing < 0 && pin) {
            // A live door pin: a Doorway goal to that door (D1), started (answered) once this sample's doorways
            // resolve it, else refused.
            asked_door = route;
        } else if (dungeon && browsing < 0 && (route & ~0xffff) == DestinationRouter::Look &&
                   router.search.kind == RouteKind::Doorway) {
            // Look(1) beyond Exits row n: the room past that doorway.
            const int n = route & 0xffff;
            const auto& choices = router.search.routes.choices;
            const auto at = std::find_if(choices.begin(), choices.end(), [&](const RouteDestination& d) { return d.number == n; });
            if (at != choices.end()) {
                const auto& door = at->target_door;
                look(chambers(bus, game).destination(unsigned(at->location) >> 16, at->location & 0xffff, door.route, false));
                if (browsing >= 0) look_exit = n;
            }
        } else if (dungeon && browsing >= 0 && pin) {
            // A door pin on a looked-at chart looks one room further.
            look(chambers(bus, game).destination(unsigned(browsing) >> 16, browsing & 0xffff, route, false));
        } else if (dungeon && browsing >= 0 && route == DestinationRouter::GoThere && look_exit) {
            // Go there: the live room's doorway that began the Look chain.
            if (router.choose_dungeon(DestinationRouter::Unexplored - look_exit)) {
                browsing = -1;
                answered(M::Started);
            }
        }
    }
    if (browsing < 0) looked.clear(), look_exit = 0;
    const unsigned actor = dungeon || world ? party_actor(bus, game, field, travel.aboard) : 0;
    // The party still walks the drawn room, previewed or undrawn (detached, nothing to record):
    // `infer` needs where it last stood there.
    if (dungeon && door_history.scripted_key == int(key)) door_history.last_party = actor_position(bus, actor, false);
    if (view && browsing >= 0 && !browse_treasure) {
        art = &preview.image;
        pins.add_doors(preview.doors, unsigned(browsing) >> 16, door_history);
    } else if (dungeon && (view || record)) {
        // Weather can change the BG registers between VBlank and the visible field.
        const auto* io = bus.io().raw();
        const auto* ppu = gbarecomp::active_ppu();
        constexpr auto middle = gba::GbaPpu::kScreenHeight / 2;
        if (ppu && ppu->latched_native_line_io_valid()[middle])
            io = ppu->latched_native_line_io() + middle * gba::GbaPpu::kLineIoBytes;
        Chamber chamber{field_game_profile(), bus.ewram_ptr(), io, bus.vram_ptr(), bus.pal_ptr()};
        static MapImage floor, scratch;
        static int floor_key = 0, floor_scale = 2;
        static unsigned long long floor_epoch = 0;
        static Point floor_origin, floor_camera;
        // Nothing the floor holds is taken while a window is up or settling: a room or a load it has not
        // drawn yet waits (no picture, as in a fade).
        const bool settled = window_frames >= kWindowSettleFrames;
        const bool fresh = int(key) != floor_key || floor_epoch != g_runtime_state_epoch;
        Point feet = actor_position(bus, actor, true);
        if ((settled || !fresh) && chamber.draw(feet, scratch, marker)) {
            // Ice: walks turn only where a slide stops (one table per room, read each sample).
            static std::bitset<128 * 128> ice;
            if (const auto planes = floor_planes(chamber, game.door_grid); planes.grid && ram_block(field + 0x10, 4, 4))
                ice = sliding_tiles(chamber, planes.grid, Chamber::word(chamber.record(field + 0x10)));
            else ice.reset();
            chamber.sliding = &ice;
            // Walks keep off the tiles of actors standing in the party's way (each sample: they move).
            static std::bitset<128 * 128> standing;
            standing = standing_tiles(bus, game, chamber, actor);
            chamber.standing = &standing;
            // Mid-slide the party cannot turn: the walk runs on along its way since the last sample.
            static Point last_at;
            static unsigned last_key = ~0u;
            const Point moved_to = actor_position(bus, actor, false);
            const int dx = moved_to.x - last_at.x, dz = moved_to.y - last_at.y;
            if (key == last_key && (dx || dz))
                chamber.heading = std::abs(dx) >= std::abs(dz) ? Point{(dx > 0) - (dx < 0), 0} : Point{0, (dz > 0) - (dz < 0)};
            last_at = moved_to;
            last_key = key;
            // Animated tiles repaint up to 3% of the pixels every sample (Daila, T2.c2). Keep the drawn
            // art still within a room unless its framing moved, a quarter of it was repainted (a fade),
            // or the camera moved, which streams in terrain the map data does not hold.
            const bool reframed = fresh || chamber.origin.x != floor_origin.x ||
                                  chamber.origin.y != floor_origin.y || floor.width != scratch.width ||
                                  floor.height != scratch.height || chamber.scale != floor_scale;
            std::size_t differ = 0;
            if (!reframed)
                for (std::size_t i = 0; i < scratch.pixels.size(); ++i) differ += floor.pixels[i] != scratch.pixels[i];
            const bool streamed = chamber.camera.x != floor_camera.x || chamber.camera.y != floor_camera.y;
            if (settled && (reframed || window_retake || differ * 4 > scratch.pixels.size() || (differ && streamed))) {
                // After a window, the field is retaken once as it is: what changed under it shows, nothing it drew stays.
                window_retake = false;
                std::swap(floor, scratch);
                floor_key = int(key);
                floor_epoch = g_runtime_state_epoch;
                floor_scale = chamber.scale;
                floor_origin = chamber.origin;
                floor_camera = chamber.camera;
                changed = true;
            } else if (reframed) {
                // Under a window the held picture keeps its own framing (the window's art can move the cave
                // crop): pins and the party marker follow it.
                chamber.origin = floor_origin;
                chamber.scale = floor_scale;
                // On a doorway the feet can sit on the far edge of the last tile (Chamber::draw).
                if (feet.x == chamber.rect.right) --feet.x;
                if (feet.y == chamber.rect.bottom) --feet.y;
                marker = chamber.chart_point(feet, floor);
            }
            art = &floor;
            const auto slot = bus.read32(game.actor_slot);
            const auto& scripted = router.scripted_doors(bus, game, int(key));
            const Point arrived_at = door_history.spawn_key == int(key) ? door_history.spawn_at : Point{};
            auto doors = doorways(chamber, floor, game.door_grid, field, arrived_at, door, scripted);
            door_history.drawn(int(key), scripted, doors, actor_position(bus, actor, false));
            door_history.entered(bus, game, int(key), doors);
            pins.add_doors(doors, room, door_history);
            auto chests = pins.sample_chests(bus, game, field, room, chamber, floor, catalog);
            // A treasure goal's reward in this room that the field gives no actor is pinned at the cartridge's
            // spot (a placeholder spot gives none: the room is the end, `DestinationRouter::field`).
            if (const int number = router.goal.treasure; number && router.goal.in_rooms(int(key)) &&
                std::none_of(chests.begin(), chests.end(), [&](const ChartChest& c) { return c.number == number; }))
                for (const auto* site : TreasureSites::of(bus, game).sites(treasure_tracker::all[number - 1].flag)) {
                    // Raised by the ground's height there, as the field places a reward on a ledge.
                    const int height = site->room == room ? ground_at(chamber, game.door_grid, site->spot) : 0;
                    const Point pin = site->room == room && site->spot.x >= 0 ?
                                      chamber.chart_point({site->spot.x, site->spot.y - height}, floor) : Point{};
                    if (pin.x < 0) continue;
                    chests.push_back({number, pin, site->spot, height});
                    pins.markers.insert(pins.markers.end(), {pin.x, pin.y, 0, companion_treasure::key(number)});
                    pins.labels.push_back(router.target_name);
                    break;
                }
            router.treasure_stage(int(key), chests);
            if (!view) {
                next_record = now + std::chrono::milliseconds(500);
                router.settle(room, doors, door_history.trail);
                return;
            }
            // The Journal and the planner's pickers offer, and search beyond, only the live doorways the
            // party's floor reaches and its walked exits (`unreached`); a route's live floor counts the
            // floor's doorways and its puzzle exit, not walked ones (`walked`). The router places its route
            // first (`locate`, again in `field`): the puzzle exit follows the passage it aims for.
            const Point at = actor_position(bus, actor, false);
            if (router.goal.target) router.locate(game, int(key), false, area);
            if (const auto planes = floor_planes(chamber, game.door_grid); planes.grid) {
                auto reachable = doors;
                retain_walkable(reachable, planes.grid, planes.heights, planes.terrain, game.door_grid, at,
                                chamber.rect, router.live_puzzle_exit(game, room), door_history.walked_from(int(key)),
                                chamber.sliding);
                for (auto& d : doors) {
                    const auto r = std::find_if(reachable.begin(), reachable.end(),
                                                [&](const Doorway& r) { return r.first_cell == d.first_cell; });
                    const bool kept = r != reachable.end();
                    d.puzzle = kept && r->puzzle;
                    d.walked = kept && r->walked;
                    d.unreached = !kept || (d.puzzle && !d.walked);
                }
            }
            if (const int door_route = std::exchange(asked_door, 0);
                door_route && router.start_door(bus, game, int(key), unsigned(door_route), doors, door_history.trail))
                answered(M::Started);
            // The route first, then the open sheet's rows over it (design §3: the chart and card stay live).
            if (router.goal.target) {
                router.field(bus, game, int(key), field, slot, actor,
                             chamber, floor, doors, area, travel, pins);
            } else {
                router.dungeon(bus, game, int(key), doors, door_history.trail, pins, chests, floor,
                               chamber, at, at.y - actor_position(bus, actor, true).y);
            }
            router.sheet(bus, game, int(key), false, doors, door_history.trail, floor, pins);
        } else if (!fresh && !settled && !floor.pixels.empty()) {
            art = &floor; // a window hid the field's layers: its room's picture stays, without overlays
        }
    } else if (view && world) {
        marker = party_marker(bus, game, actor);
        static MapImage chart;
        // The goal the last world route drew (target, doorway or chest number, treasure): a hidden party keeps
        // that route only while the goal is the same.
        static std::array<int, 3> world_goal{};
        auto goal_now = [&] {
            return std::array<int, 3>{router.goal.target, router.goal.dest.number, router.goal.treasure};
        };
        if (chart.pixels.empty()) chart = world_image(bus, game); // retried until the ROM's chart decodes
        if (!chart.pixels.empty()) art = &chart;
        if (marker.x >= 0) {
            router.treasure_stage(int(key), {}); // a treasure's Chest stage travels again on the world
            if (art) {
                const Point fixed{std::int32_t(bus.read32(actor + 8)), std::int32_t(bus.read32(actor + 16))};
                router.world(bus, game, fixed, travel.aboard ? int(bus.read16(actor + 6)) : -1, travel, pins);
                world_goal = goal_now();
            }
        } else if (art && last.location == int(key) && last.width == art->width) {
            // The game hides the party under a cutscene, its dialogue or the field menu: the last world chart's
            // pins stay, without the party marker (N7, design §10); its route too while its goal is unchanged
            // (an End route or another target under the cutscene drops it).
            pins.markers = last.markers;
            pins.labels = last.labels;
            if (!router.goal || goal_now() != world_goal) {
                // Not the route these pins were guided for: their guide marks go, and the card names the goal.
                for (std::size_t i = 2; i < pins.markers.size(); i += 4)
                    pins.markers[i] &= ~(MapPins::Guide | MapPins::ChestBearing | MapPins::GuidedExit);
                if (router.goal) pins.step = router.goal_title;
                world_goal = {}; // the cached guidance is no route's now: a goal picked again waits for a drawn one
            }
        }
        if (marker.x < 0 && art && last.location == int(key) && last.width == art->width && router.goal &&
            goal_now() == world_goal) {
            pins.walk = last.walk;
            pins.stop = last.stop;
            pins.step = last.step;
            pins.caption = last.caption;
            pins.bearing = last.bearing;
            pins.state = last.state;
        }
        if (art) router.sheet(bus, game, int(key), true, {}, door_history.trail, *art, pins);
    }
    asked_door = 0; // unresolved this sample (no doorways drawn): refused
    if (!view) return;
    // Map on a Journal row only while the Map can take it (a dungeon or the world, not a battle or the title).
    static const std::vector<TreasureRoute> no_routes;
    if (companion_journal::publish(located && map != 1, int(key),
                                   dungeon || world ? router.routes_to_treasure(game, TreasureSites::of(bus, game)) :
                                                      no_routes,
                                   router.goal.treasure,
                                   open_chest_map, catalog.chests_only))
        open_chest_map = false;
    // Keep the Map preview until Journal starts a route. A new view gets the live room, which this
    // sample built, with a snapshot its Journal taps can name.
    if (browse_treasure && browsing >= 0) {
        if (published.served(view)) return;
        browsing = -1;
    }
    if (router.goal) crossed_exit.clear();
    else if (!crossed_exit.empty() && browsing < 0) {
        auto& caption = pins.caption;
        pins.step = crossed_exit;
        pins.bearing = CompanionMapSnapshot::Arrived;
        pins.state = DestinationRouter::Progress::Arrived; // the doorway goal reached by its crossing
        caption = gbarecomp::ui_text("Crossed") + (caption.empty() ? "" : "\n" + caption);
    }
    // The open sheet stays under a Look and while a window hides the field: its last rows stand, in their own
    // room only (another room's wait for its own).
    pins.sheet = router.picker;
    static int rows_key = 0; // the live room the open sheet's rows were last built in
    if (!pins.sheet_title.empty()) rows_key = int(key);
    if (router.picker && pins.sheet_title.empty() && last.sheet == router.picker && rows_key == int(key)) {
        pins.actions = last.actions;
        pins.action_labels = last.action_labels;
        pins.rows = last.rows;
        pins.chambers = last.chambers;
        pins.card_pictures = last.card_pictures;
        pins.sheet_title = last.sheet_title;
        pins.sheet_note = last.sheet_note;
    }
    const bool treasure_goal = router.goal.treasure || (router.goal.dest.number && router.goal.kind == RouteKind::Chest);
    pins.route_set = !router.goal ? 0 : treasure_goal ? 2 : 1;
    pins.answer_opening = answer.opening;
    pins.answer_route = answer.route;
    pins.answer = answer.outcome;
    pins.reason = answer.reason;
    pins.answer_text = answer.text;
    pins.pad_free = companion_pad_free.load(std::memory_order_relaxed);
    const int shown_key = browsing >= 0 ? ~browsing : int(key);
    // The field actor stores facing at +6 as a clockwise 16-bit turn from east.
    const int facing = marker.x >= 0 ? bus.read16(actor + 6) : -1;
    const auto& name = browsing >= 0 ? preview_area : area;
    pins.area = !name.empty() ? name : located ? gbarecomp::ui_text("Unknown area") : "";
    pins.location = shown_key;
    pins.snapshot = snapshot.of(shown_key, view);
    pins.x = marker.x;
    pins.y = marker.y;
    pins.facing = facing;
    pins.width = art ? art->width : 0;
    pins.height = art ? art->height : 0;
    const bool fresh = !published.served(view);
    // The Exits and Treasure sheets' cards have pictures: the chamber search's (`exits_sheet`) and the rooms'
    // (`treasure_sheet`).
    const bool exits = router.picker == DestinationRouter::Unexplored;
    const auto* card_art = exits ? &router.search.routes.pictures :
                           router.picker == DestinationRouter::Chests ? &router.treasure_cards.pictures : nullptr;
    const bool redrawn = exits ? router.search.refresh_pictures : router.treasure_cards.refresh;
    const bool send_pictures = card_art && !pins.chambers.empty() && (fresh || redrawn || pins.actions != last.actions);
    pins.tag_pins();
    if (!published.due(pins, view) && !send_pictures && !changed && !answer_due && sent == art) return;
    if (android_set_map_panel(pins, art && (fresh || changed || art != sent) ? art->pixels.data() : nullptr,
                              send_pictures ? card_art : nullptr)) {
        router.search.refresh_pictures = false;
        if (send_pictures && !exits) router.treasure_cards.refresh = false;
        published.sent(std::move(pins), view);
        changed = false;
        answer_due = false;
        sent = art;
    }
}

// Plays the Map's queued menu sounds (CompanionView.sound) with the title's own sound routine at `sound_pc`, at
// the frame routine's entry, where a guest call is safe (as Seal's play_menu_sounds). The ids are her menu's
// (custom_battle.h kMoveSound, kSelectSound, kBackSound), in CompanionSound order.
inline void play_sounds(std::uint32_t sound_pc) {
    static constexpr std::uint32_t ids[kSounds] = {custom_battle::kMoveSound, custom_battle::kSelectSound,
                                                   custom_battle::kBackSound};
    for (const int kind : android_take_sounds()) {
        std::uint32_t ignored = 0;
        gbarecomp::guest_call(sound_pc | 1u, ids[kind], 0, 0, 0, &ignored);
    }
}
} // namespace gsr::companion_map
