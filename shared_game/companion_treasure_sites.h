// Where the cartridge keeps each Journal treasure before its room loads (phase 2.1 T2, C0097): the rooms
// whose reward data carries its flag and its spot there (`Game::treasure_sites`), each room's places by the
// game's location lookup, and where each room's exit rows lead whatever the story flags. Read once per
// cartridge over every room and entrance (a quarter second for both titles on the host): the Journal's
// hand-off and the Map's treasure list take a treasure's rooms and the place it is reached through from it,
// while the route itself follows the live floors (`DestinationRouter`).
#pragma once
#include <deque>

namespace gsr::companion_map {
class TreasureSites {
    static constexpr unsigned kRooms = 512;
    const std::uint8_t* rom = nullptr;
    std::size_t size = 0;
    std::multimap<unsigned, TreasureSite> by_flag;
    std::vector<std::vector<int>> places;     // by room: the places its entrances name
    // An exit row as the hops take it: the field room it leads to (or from) and when its trigger takes it
    // (`ChamberReader::exits` gates: [0] clear, the rest set).
    struct Leg {
        unsigned room;
        std::vector<unsigned> when;
        bool operator==(const Leg&) const = default;
    };
    std::vector<std::vector<Leg>> exits; // by room: the field rooms its exit rows lead to
    std::map<unsigned, std::vector<Leg>> into; // by `room << 16 | entry`: the field rooms with an exit row there

    void read(const gba::GbaBus& bus, const Game& game) {
        rom = bus.rom_ptr();
        size = bus.rom_size();
        by_flag.clear();
        places.assign(kRooms, {});
        exits.assign(kRooms, {});
        into.clear();
        if (!treasure_tracker::game || !game.treasure_sites || !rom) return;
        auto reader = chambers(bus, game);
        std::vector<TreasureSite> found;
        for (unsigned room = 0; room < kRooms; ++room) {
            for (unsigned entry = 0; entry < 8; ++entry) {
                if (const int p = place_at(room, entry);
                    p >= 0 && std::find(places[room].begin(), places[room].end(), p) == places[room].end())
                    places[room].push_back(p);
                std::vector<std::vector<unsigned>> gates;
                const auto keys = reader.exits(room, entry, true, &gates);
                for (std::size_t i = 0; i < keys.size(); ++i) {
                    const unsigned to = (unsigned(keys[i]) >> 16) & 511;
                    if (to < 3 || to == room) continue;
                    if (const Leg leg{to, gates[i]}; std::find(exits[room].begin(), exits[room].end(), leg) == exits[room].end())
                        exits[room].push_back(leg);
                    auto& from = into[to << 16 | (unsigned(keys[i]) & 255)];
                    if (const Leg leg{room, gates[i]}; std::find(from.begin(), from.end(), leg) == from.end()) from.push_back(leg);
                }
            }
            game.treasure_sites(bus, reader, room, found);
        }
        for (auto site : found) {
            // The sheet's outer cells and its corner hold no reward the party reaches: a placeholder the field
            // moves (Age Gaia Rock chests and Ground rows at 0,0 or y <= 12; edge cells Alhafra, Champa, Seal
            // Pirate Ship and Suhalla; T2 §2). The live actor places those.
            if (site.spot.x < 16 || site.spot.y < 16 || (site.spot.x < 32 && site.spot.y < 32)) site.spot = {-1, -1};
            by_flag.emplace(site.flag, site);
        }
        // A room whose sheet marks no tile for a reward another room places is not its room: Seal Lamakan
        // Desert rooms 89-92 share chest 3967's event, only room 91 marks it.
        std::erase_if(by_flag, [&](const auto& entry) {
            if (!entry.second.unmarked) return false;
            const auto [at, end] = by_flag.equal_range(entry.first);
            return std::any_of(at, end, [](const auto& e) { return e.second.spot.x >= 0; });
        });
    }

    static TreasureSites& kept() {
        static TreasureSites sites;
        return sites;
    }

public:
    static const TreasureSites& of(const gba::GbaBus& bus, const Game& game) {
        auto& sites = kept();
        if (sites.rom != bus.rom_ptr() || sites.size != bus.rom_size()) sites.read(bus, game);
        return sites;
    }
    // Seal's rewards come from room events the story flags choose (a getter can drop a jar once the story
    // moves on): a load or the title reads them again for the save now running.
    static void forget() { kept().rom = nullptr; }
    // The place the game names for `room` entered by `entry` (an index into the tracker's places), -1 if none.
    int place_at(unsigned room, unsigned entry) const {
        const auto& g = *treasure_tracker::game;
        bool found = false;
        const auto offset = treasure_tracker::entrance_location(g, rom, size, room, entry, &found);
        if (found)
            for (const auto& p : g.place_names)
                if (p.offset == offset) return int(p.place);
        return -1;
    }
    // Where the cartridge keeps reward `flag`: one site per room and spot (two story states of one place,
    // Seal's Vault 20/23, keep both, and so do two spots of one room, Age Lemurian Ship 41; the route takes
    // whichever the exits reach).
    std::vector<const TreasureSite*> sites(unsigned flag) const {
        std::vector<const TreasureSite*> result;
        for (auto [at, end] = by_flag.equal_range(flag); at != end; ++at)
            if (std::none_of(result.begin(), result.end(), [&](auto* s) {
                    return s->room == at->second.room && s->spot.x == at->second.spot.x && s->spot.y == at->second.spot.y; }))
                result.push_back(&at->second);
        return result;
    }
    std::vector<unsigned> rooms(unsigned flag) const {
        std::vector<unsigned> result;
        for (const auto* site : sites(flag))
            if (std::find(result.begin(), result.end(), site->room) == result.end()) result.push_back(site->room);
        return result;
    }
    // The rooms whose entrances name `place`.
    std::vector<unsigned> place_rooms(int place) const {
        std::vector<unsigned> result;
        for (unsigned room = 3; room < places.size(); ++room)
            if (std::find(places[room].begin(), places[room].end(), place) != places[room].end()) result.push_back(room);
        return result;
    }
    // Exit hops from any of `from` to each room the exit rows reach (`from` itself 0; an unreached room absent).
    // With `place`: a room of `from` that also holds another place's buildings (Age room 11: Daila's houses
    // and the North Osenia Islet house) is left only by the rooms whose exit rows enter it where the game
    // names `place`. With `bank` (the story flag bank, `kFlagBank`): only the rows its flags leave open (Age
    // Lemurian Ship leads to East Indra Shore until flag 0x907, to Atteka Inlet after).
    std::map<unsigned, int> hops(const std::vector<unsigned>& from, int place = -1, const std::uint8_t* bank = nullptr) const {
        auto set = [&](unsigned flag) { return (bank[(flag & 0xfff) >> 3] & (1u << (flag & 7))) != 0; };
        auto open = [&](const Leg& leg) {
            return !bank || ((!leg.when[0] || !set(leg.when[0])) && std::all_of(leg.when.begin() + 1, leg.when.end(), set));
        };
        std::map<unsigned, int> dist;
        std::deque<unsigned> queue;
        for (const unsigned room : from) {
            if (room >= exits.size() || !dist.emplace(room, 0).second) continue;
            std::vector<unsigned> named, other;
            for (unsigned entry = 0; place >= 0 && entry < 8; ++entry)
                if (const int p = place_at(room, entry); p == place) named.push_back(entry);
                else if (p >= 0) other.push_back(entry);
            if (named.empty() || other.empty()) {
                queue.push_back(room);
                continue;
            }
            for (const unsigned entry : named)
                if (const auto at = into.find(room << 16 | entry); at != into.end())
                    for (const auto& leg : at->second)
                        if (open(leg) && dist.emplace(leg.room, 1).second) queue.push_back(leg.room);
        }
        while (!queue.empty()) {
            const unsigned room = queue.front();
            queue.pop_front();
            for (const auto& leg : exits[room])
                if (open(leg) && dist.emplace(leg.room, dist[room] + 1).second) queue.push_back(leg.room);
        }
        return dist;
    }
};
} // namespace gsr::companion_map
