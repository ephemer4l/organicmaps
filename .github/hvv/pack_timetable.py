#!/usr/bin/env python3
"""Packs HVV's GTFS timetable into the file that the app plans with when there is no internet.

    pack_timetable.py --publish FOLDER  looks up the current feed, downloads it, and writes what the app downloads: the
                                        packed file, compressed, and a small file that describes it. The notes for the
                                        release come with them.
    pack_timetable.py FEED.zip OUT      packs a feed that is already here

HVV publishes its timetable every month on Hamburg's transparency portal as a dataset called
"hvv Fahrplandaten (GTFS) <months>". GovData mirrors the portal and is asked when the portal doesn't answer. The file
itself is only on a server of Hamburg's that turns away most of GitHub's machines. Then it comes from an archive of
HVV's feeds on GitHub. With TIMETABLE_URL set in the environment, the feed at that address is packed instead.

Nothing is written if --have names the description of a timetable from the same feed or a newer one. A new feed that
can't be had is only worth a warning, because the timetable that is out still works, and the next run tries again. The
run fails when that timetable ends within a week and none follows it.

The file is big-endian and laid out array by array. The app reads each array in one go, and OfflineTimetable.java
describes the layout.
"""

import argparse
import array
import csv
import datetime
import gzip
import hashlib
import io
import json
import math
import os
import re
import struct
import sys
import tempfile
import time
import urllib.parse
import urllib.request
import zipfile

VERSION = 1
# Each catalogue with what to search it for and where it shows a dataset. GovData has the timetables of all of Germany,
# and a search for plain words there also finds those that lack one of them. So it is asked for the title.
SEARCHES = [
    ("https://suche.transparenz.hamburg.de/api/3/action/package_search", "hvv Fahrplandaten GTFS",
     "https://suche.transparenz.hamburg.de/dataset/"),
    ("https://www.govdata.de/ckan/api/3/action/package_search", 'title:"hvv Fahrplandaten"',
     "https://www.govdata.de/daten/-/details/"),
]
# A project that watches Hamburg's S1 looks for a new feed once a week and keeps each one as it is in a release. The
# release has the zip under HVV's name for it, and a description that tells where it came from.
ARCHIVE = "https://api.github.com/repos/finngrz/s1-monitor/releases?per_page=30"
ARCHIVE_INFO = "fahrplan_meta.json"
ARCHIVE_SOURCE = "quelle_url"
# A server that doesn't answer a machine at first hardly ever does so later.
ATTEMPTS = 2
PAUSE_S = 10
TIMEOUT_S = 30
TITLE = re.compile(r"hvv\s+Fahrplandaten\s*\(GTFS\)", re.IGNORECASE)
# HVV names each file after the first day of its timetable. Upload__hvv_Rohdaten_GTFS_Fpl_20260408.ZIP starts on
# April 8.
FILE_DATE = re.compile(r"Fpl_(\d{8})", re.IGNORECASE)
# What the app looks for. Another version of the format gets files of its own, and older apps keep theirs.
PUBLISHED = "hvv_timetable_v%d" % VERSION
# HVV's license asks for its name, the license, a link to the data and a word about changes to it.
NOTES = """HVV's timetable from %s to %s, packed for planning without internet.

Source: Hamburger Verkehrsverbund GmbH, [%s](%s), \
[Datenlizenz Deutschland – Namensnennung – Version 2.0](https://www.govdata.de/dl-de/by-2-0). \
The data was converted into another format.
"""
# A new timetable goes out this many days before it starts. The app keeps the one before until then.
LEAD_DAYS = 3
# A run that finds no newer timetable fails if the one that is out ends within this many days.
ALARM_DAYS = 7
USER_AGENT = "OrganicMaps-HVV (+https://github.com/ephemer4l/organicmaps)"

# Walking, as the app's trip follower counts it.
WALK_SPEED = 1.2
DETOUR = 1.2
# Stops closer than this are connected by a footpath, and the stops of one station a bit further apart as well.
FOOTPATH_M = 300
STATION_FOOTPATH_M = 800
# Getting from one platform to another takes this long on top of the walk.
FOOTPATH_EXTRA_S = 60
# Stops of the same name this close together belong to one station when the feed names no station.
STATION_RADIUS_M = 500
# A vehicle that goes on as another trip waits no longer than this in between.
THROUGH_WAIT_S = 15 * 60
# The offsets within a trip are stored in 16 bits, so a trip may last up to 18 hours.
MAX_OFFSET_S = 65535
MAX_DAYS = 800

NO_PICKUP = 1
NO_DROP_OFF = 2


def log(message):
    print("[hvv timetable] " + message, flush=True)


def warn(message):
    """Tells something that GitHub also shows on the page of the run."""
    print("::warning title=HVV timetable::" + message, flush=True)


# Finding and downloading the feed.

def patiently(what, action):
    """Does something on the network, and tries again if the server doesn't answer."""
    for left in range(ATTEMPTS - 1, -1, -1):
        try:
            return action()
        except OSError as e:
            if left == 0:
                raise
            log("%s didn't answer: %s. Trying again in %d s." % (what, e, PAUSE_S))
            time.sleep(PAUSE_S)


def ask(address):
    headers = {"User-Agent": USER_AGENT}
    # GitHub answers more often if it knows who asks.
    token = os.environ.get("GH_TOKEN")
    if token and address.startswith("https://api.github.com/"):
        headers["Authorization"] = "Bearer " + token
    with urllib.request.urlopen(urllib.request.Request(address, headers=headers), timeout=TIMEOUT_S) as response:
        return json.load(response)


def start_of(url):
    """The first day of a feed as HVV writes it into the file's name, such as "20261120", or "" without one."""
    found = FILE_DATE.search(url or "")
    return found.group(1) if found else ""


def file_of(url):
    """The name that HVV gives to a feed's file."""
    return os.path.basename(urllib.parse.urlparse(url or "").path)


def latest_start():
    """The last day on which a feed may start to be the current one, written as in the file's name."""
    return (datetime.date.today() + datetime.timedelta(days=LEAD_DAYS)).strftime("%Y%m%d")


def find_feed():
    """The current HVV feed as (title, zip url, dataset page), from the first catalogue that answers.

    That is the last one that starts within the next days, or the first one after that if none does. A catalogue may
    touch old datasets as well, so the date in the file's name tells when a feed starts. The dates the catalogue keeps
    only decide between files without one.
    """
    latest = latest_start()
    for api, words, page_base in SEARCHES:
        query = urllib.parse.urlencode({"q": words, "sort": "metadata_modified desc", "rows": 200})
        try:
            result = patiently(api, lambda address=api + "?" + query: ask(address)).get("result", {})
        except Exception as e:  # noqa: BLE001 - any failure means asking the next catalogue
            log("%s didn't answer: %s" % (api, e))
            continue
        started, ahead = [], []
        for dataset in result.get("results", []):
            if not TITLE.search(dataset.get("title") or ""):
                continue
            for resource in dataset.get("resources", []):
                url = resource.get("url") or ""
                kind = (resource.get("format") or "").lower()
                if "zip" not in kind and not url.lower().endswith(".zip"):
                    continue
                stamp = resource.get("last_modified") or resource.get("created") \
                    or dataset.get("metadata_modified") or ""
                start = start_of(url)
                feed = (start, stamp, dataset.get("title"), url, page_base + dataset.get("name", ""))
                (ahead if start > latest else started).append(feed)
        if started or ahead:
            chosen = max(started, key=lambda f: f[:2]) if started else min(ahead, key=lambda f: f[:2])
            return chosen[2:]
        log("%s knows no HVV feed among its %s results, such as %s" %
            (api, result.get("count"), [dataset.get("title") for dataset in result.get("results", [])[:3]]))
    return None


def find_archived():
    """The current HVV feed in the archive as (zip url at HVV's, zip url in the archive), or None."""
    found = []
    for release in patiently(ARCHIVE, lambda: ask(ARCHIVE)):
        assets = {asset["name"]: asset["browser_download_url"] for asset in release.get("assets", [])}
        for name, url in assets.items():
            if name.lower().endswith(".zip") and "" < start_of(name) <= latest_start() and ARCHIVE_INFO in assets:
                found.append((start_of(name), release.get("published_at") or "", url, assets[ARCHIVE_INFO]))
    if not found:
        return None
    _, _, url, info = max(found)
    return patiently(info, lambda: ask(info))[ARCHIVE_SOURCE], url


def is_out(url, have):
    """Whether the timetable that is out was made from this feed or from a newer one."""
    out = have.get("feed")
    if urllib.parse.urlparse(url).path == urllib.parse.urlparse(out or "").path:
        return True
    # One catalogue may lag behind the other.
    return start_of(url) < start_of(out)


def news(have):
    """The feeds to try, one after the other: each with its title, its address, its page and where to download it."""
    url = os.environ.get("TIMETABLE_URL", "").strip()
    if url:
        yield file_of(url), url, "", url
        return
    feed = find_feed()
    if feed is not None:
        if is_out(feed[1], have):
            log("%s or a newer one is out already" % feed[0])
            return
        yield feed + (feed[1],)
    archived = find_archived()
    if archived is None or is_out(archived[0], have):
        log("the archive has no newer feed")
    elif feed is not None and file_of(feed[1]) == file_of(archived[0]):
        yield feed + (archived[1],)
    else:
        yield "hvv Fahrplandaten (GTFS)", archived[0], "", archived[1]


def download(url, path):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=TIMEOUT_S) as response, open(path, "wb") as out:
        while True:
            chunk = response.read(1 << 20)
            if not chunk:
                break
            out.write(chunk)
        size = response.headers.get("Content-Length")
        if size and out.tell() != int(size):
            raise OSError("only %d of %s bytes came" % (out.tell(), size))


# Reading GTFS.

class Feed:
    def __init__(self, path):
        self.zip = zipfile.ZipFile(path)
        # Some feeds keep their files in a folder inside the archive.
        self.names = {os.path.basename(n): n for n in self.zip.namelist() if n.endswith(".txt")}

    def has(self, name):
        return name in self.names

    def rows(self, name):
        """The rows of a file as lists, and the index of each column by its name."""
        raw = self.zip.open(self.names[name])
        reader = csv.reader(io.TextIOWrapper(raw, encoding="utf-8-sig", newline=""))
        header = [h.strip() for h in next(reader)]
        index = {h: i for i, h in enumerate(header)}
        return reader, index


def column(index, name):
    return index.get(name, -1)


def value(row, i):
    if i < 0 or i >= len(row):
        return ""
    return row[i].strip()


def parse_time(text):
    """Seconds after the start of the service day for HH:MM:SS, or None. The hours may go past 24."""
    if not text:
        return None
    parts = text.split(":")
    if len(parts) != 3:
        return None
    return int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2])


def parse_date(text):
    return datetime.date(int(text[0:4]), int(text[4:6]), int(text[6:8]))


def distance_m(lat1, lon1, lat2, lon2):
    k = 111_320.0
    x = (lon2 - lon1) * k * math.cos(math.radians((lat1 + lat2) / 2))
    y = (lat2 - lat1) * k
    return math.hypot(x, y)


def normalize(name):
    return re.sub(r"[^0-9a-zäöüß]+", " ", name.lower()).strip()


def join_through_trips(trips, blocks, cleaned, service_days, names):
    """Makes one trip of two that a vehicle runs as the same line, one after the other and onward.

    HVV splits some lines where nobody has to change, such as the S5 in Neugraben. A vehicle that turns back at the
    end of its line also begins another trip, but that one passes the same stations again and stays apart. The two
    trips are only joined on the days that both run on. The answer is the number of joints.
    """
    def run_on(trip, days):
        if days:
            service = frozenset(days)
            service_days[service] = days
            trips[trip] = (trips[trip][0], service, trips[trip][2])
        else:
            del cleaned[trip]

    joints = 0
    for members in blocks.values():
        waiting = sorted((t for t in members if t in cleaned), key=lambda t: cleaned[t][3][0])
        while waiting:
            first = waiting.pop(0)
            for second in list(waiting):
                if first not in cleaned:
                    break
                stops, flags, arr, dep = cleaned[first]
                stops2, flags2, arr2, dep2 = cleaned[second]
                if stops2[0] != stops[-1] or not 0 <= dep2[0] - arr[-1] <= THROUGH_WAIT_S:
                    continue
                days, days2 = service_days[trips[first][1]], service_days[trips[second][1]]
                shared = days & days2
                if not shared or {names[s] for s in stops} & {names[s] for s in stops2[1:]}:
                    continue
                # At the joint, the first trip says who may get off and the second one who may board.
                flag = (flags[-1] & NO_DROP_OFF) | (flags2[0] & NO_PICKUP)
                whole = first + "+" + second
                cleaned[whole] = (stops + stops2[1:], flags[:-1] + [flag] + flags2[1:], arr + arr2[1:],
                                  dep[:-1] + dep2)
                trips[whole] = trips[second]
                run_on(whole, shared)
                run_on(first, days - shared)
                run_on(second, days2 - shared)
                if second not in cleaned:
                    waiting.remove(second)
                # The vehicle may go on once more.
                waiting.insert(0, whole)
                joints += 1
    return joints


def pack(feed_path, out_path, title, url, page):
    started = time.time()
    feed = Feed(feed_path)

    # Stops, stations and the like.
    raw_stops = {}
    rows, ix = feed.rows("stops.txt")
    c_id, c_name, c_lat, c_lon = (column(ix, n) for n in ("stop_id", "stop_name", "stop_lat", "stop_lon"))
    c_type, c_parent, c_platform = (column(ix, n) for n in ("location_type", "parent_station", "platform_code"))
    for row in rows:
        stop_id = value(row, c_id)
        lat_text, lon_text = value(row, c_lat), value(row, c_lon)
        if not stop_id or not lat_text or not lon_text:
            continue
        raw_stops[stop_id] = (value(row, c_name), float(lat_text), float(lon_text), value(row, c_type) or "0",
                              value(row, c_parent), value(row, c_platform))

    # Lines.
    routes = {}
    rows, ix = feed.rows("routes.txt")
    c_id, c_short, c_long, c_type, c_color = (column(ix, n) for n in
                                              ("route_id", "route_short_name", "route_long_name", "route_type",
                                               "route_color"))
    for row in rows:
        color = value(row, c_color)
        routes[value(row, c_id)] = (value(row, c_short), value(row, c_long), int(value(row, c_type) or 3),
                                    int(color, 16) if re.fullmatch(r"[0-9A-Fa-f]{6}", color) else -1)

    # The days each service runs on.
    service_days = {}
    if feed.has("calendar.txt"):
        rows, ix = feed.rows("calendar.txt")
        days = [column(ix, d) for d in ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday",
                                        "sunday")]
        c_id, c_start, c_end = (column(ix, n) for n in ("service_id", "start_date", "end_date"))
        for row in rows:
            start, end = parse_date(value(row, c_start)), parse_date(value(row, c_end))
            weekdays = [value(row, d) == "1" for d in days]
            active = service_days.setdefault(value(row, c_id), set())
            day = start
            while day <= end:
                if weekdays[day.weekday()]:
                    active.add(day.toordinal())
                day += datetime.timedelta(days=1)
    if feed.has("calendar_dates.txt"):
        rows, ix = feed.rows("calendar_dates.txt")
        c_id, c_date, c_kind = (column(ix, n) for n in ("service_id", "date", "exception_type"))
        for row in rows:
            active = service_days.setdefault(value(row, c_id), set())
            day = parse_date(value(row, c_date)).toordinal()
            if value(row, c_kind) == "1":
                active.add(day)
            else:
                active.discard(day)
    all_days = set()
    for active in service_days.values():
        all_days |= active
    if not all_days:
        raise ValueError("the feed runs on no day")
    first_day, last_day = min(all_days), max(all_days)
    if last_day - first_day + 1 > MAX_DAYS:
        log("the feed spans %d days, only the first %d are kept" % (last_day - first_day + 1, MAX_DAYS))
        last_day = first_day + MAX_DAYS - 1
    day_count = last_day - first_day + 1

    # Trips. The ones of one block are run by the same vehicle, and nobody has to get off in between.
    trips = {}
    blocks = {}
    rows, ix = feed.rows("trips.txt")
    c_route, c_service, c_trip, c_headsign, c_block = (column(ix, n) for n in
                                                       ("route_id", "service_id", "trip_id", "trip_headsign",
                                                        "block_id"))
    for row in rows:
        route, service, trip_id = value(row, c_route), value(row, c_service), value(row, c_trip)
        if route in routes and service_days.get(service):
            trips[trip_id] = (route, service, value(row, c_headsign))
            if value(row, c_block):
                blocks.setdefault((value(row, c_block), route), []).append(trip_id)

    # Stop times, grouped by trip.
    stop_times = {}
    rows, ix = feed.rows("stop_times.txt")
    c_trip, c_arr, c_dep, c_stop, c_seq, c_pick, c_drop = (column(ix, n) for n in
                                                           ("trip_id", "arrival_time", "departure_time", "stop_id",
                                                            "stop_sequence", "pickup_type", "drop_off_type"))
    count = 0
    for row in rows:
        trip_id = value(row, c_trip)
        if trip_id not in trips:
            continue
        stop_id = value(row, c_stop)
        if stop_id not in raw_stops:
            continue
        flags = (NO_PICKUP if value(row, c_pick) == "1" else 0) | (NO_DROP_OFF if value(row, c_drop) == "1" else 0)
        stop_times.setdefault(trip_id, []).append(
            (int(value(row, c_seq)), stop_id, parse_time(value(row, c_arr)), parse_time(value(row, c_dep)), flags))
        count += 1
    log("%d stop times of %d trips read" % (count, len(stop_times)))

    # Trips given by their frequency become trips of their own.
    if feed.has("frequencies.txt"):
        rows, ix = feed.rows("frequencies.txt")
        c_trip, c_start, c_end, c_headway = (column(ix, n) for n in
                                             ("trip_id", "start_time", "end_time", "headway_secs"))
        extra = {}
        for row in rows:
            trip_id = value(row, c_trip)
            if trip_id not in stop_times:
                continue
            start, end, headway = parse_time(value(row, c_start)), parse_time(value(row, c_end)), \
                int(value(row, c_headway) or 0)
            if start is None or end is None or headway <= 0:
                continue
            extra.setdefault(trip_id, []).extend(range(start, end, headway))
        for trip_id, starts in extra.items():
            times = sorted(stop_times.pop(trip_id))
            first = times[0][3] if times[0][3] is not None else times[0][2]
            for n, start in enumerate(starts):
                shift = start - first
                copy = trip_id + "#" + str(n)
                trips[copy] = trips[trip_id]
                stop_times[copy] = [(s, stop, None if a is None else a + shift, None if d is None else d + shift, f)
                                    for s, stop, a, d, f in times]

    # Times along each trip, with gaps filled in between the stops that have them.
    def clean(times):
        times.sort()
        arr = [a if a is not None else d for _, _, a, d, _ in times]
        dep = [d if d is not None else a for _, _, a, d, _ in times]
        known = [i for i, t in enumerate(dep) if t is not None]
        if len(times) < 2 or not known or known[0] != 0 or known[-1] != len(times) - 1:
            return None
        for a, b in zip(known, known[1:]):
            for i in range(a + 1, b):
                t = dep[a] + (dep[b] - dep[a]) * (i - a) // (b - a)
                arr[i] = dep[i] = t
        # Nobody arrives at the first stop, and a timetable never goes back in time along a trip.
        arr[0] = dep[0]
        for i in range(len(times)):
            if i > 0 and arr[i] < dep[i - 1]:
                arr[i] = dep[i - 1]
            if dep[i] < arr[i]:
                dep[i] = arr[i]
        if dep[-1] - dep[0] > MAX_OFFSET_S or arr[-1] - dep[0] > MAX_OFFSET_S:
            return None
        return [stop for _, stop, _, _, _ in times], [f for _, _, _, _, f in times], arr, dep

    cleaned = {}
    for trip_id, times in stop_times.items():
        result = clean(times)
        if result is not None:
            cleaned[trip_id] = result
    stop_times = None
    names = {stop: raw[0] for stop, raw in raw_stops.items()}
    joined = join_through_trips(trips, blocks, cleaned, service_days, names)
    log("%d trips go on as another one" % joined)

    # The stops in use get numbers.
    stop_index = {}
    for stops, _, _, _ in cleaned.values():
        for stop in stops:
            if stop not in stop_index:
                stop_index[stop] = len(stop_index)
    stop_ids = [None] * len(stop_index)
    for stop, i in stop_index.items():
        stop_ids[i] = stop

    # Strings are kept once.
    strings = []
    string_index = {}

    def intern(text):
        if not text:
            return -1
        i = string_index.get(text)
        if i is None:
            i = string_index[text] = len(strings)
            strings.append(text)
        return i

    # Stations: the parent station a stop names, or else the stops of one name close together.
    stations = []
    station_of_parent = {}
    stations_by_name = {}
    stop_station = []
    for stop in stop_ids:
        name, lat, lon, _, parent, _ = raw_stops[stop]
        if parent and parent in raw_stops:
            station = station_of_parent.get(parent)
            if station is None:
                p_name, p_lat, p_lon = raw_stops[parent][0:3]
                station = station_of_parent[parent] = len(stations)
                stations.append([p_name or name, p_lat, p_lon, 0])
        else:
            station = None
            for candidate in stations_by_name.get(normalize(name), []):
                c = stations[candidate]
                if distance_m(lat, lon, c[1] / max(c[3], 1), c[2] / max(c[3], 1)) <= STATION_RADIUS_M:
                    station = candidate
                    break
            if station is None:
                station = len(stations)
                stations.append([name, 0.0, 0.0, 0])
                stations_by_name.setdefault(normalize(name), []).append(station)
            # Stations without a parent sit in the middle of their stops.
            stations[station][1] += lat
            stations[station][2] += lon
            stations[station][3] += 1
        stop_station.append(station)
    for station in stations:
        if station[3] > 0:
            station[1] /= station[3]
            station[2] /= station[3]

    # Lines in use.
    route_index = {}
    route_ids = []
    for route, _, _ in (trips[t] for t in cleaned):
        if route not in route_index:
            route_index[route] = len(route_ids)
            route_ids.append(route)

    # Services in use, as bit sets over the days of the feed.
    service_index = {}
    service_ids = []
    for _, service, _ in (trips[t] for t in cleaned):
        if service not in service_index:
            service_index[service] = len(service_ids)
            service_ids.append(service)
    bytes_per_service = (day_count + 7) // 8
    service_bits = bytearray(bytes_per_service * len(service_ids))
    for service, i in service_index.items():
        for day in service_days[service]:
            d = day - first_day
            if 0 <= d < day_count:
                service_bits[i * bytes_per_service + d // 8] |= 1 << (d % 8)

    # Patterns: trips of one line along the same stops. The planner looks for the first trip of a pattern that leaves
    # after a time, so no trip in a pattern may overtake another. A trip that would overtake goes to a copy.
    groups = {}
    for trip_id, (stops, flags, arr, dep) in cleaned.items():
        route, service, headsign = trips[trip_id]
        key = (route_index[route], tuple(stop_index[s] for s in stops), tuple(flags))
        groups.setdefault(key, []).append((dep[0], arr, dep, service_index[service], intern(headsign)))

    pattern_route, pattern_stops, pattern_flags = [], [], []
    pattern_trips = []
    profile_offsets = []
    for (route, stops, flags), members in sorted(groups.items()):
        members.sort(key=lambda m: (m[0], m[2][-1]))
        copies = []
        for member in members:
            for copy in copies:
                last = copy[-1]
                if all(a >= la for a, la in zip(member[1], last[1])) and \
                        all(d >= ld for d, ld in zip(member[2], last[2])):
                    copy.append(member)
                    break
            else:
                copies.append([member])
        for copy in copies:
            profiles = {}
            trip_list = []
            for start, arr, dep, service, headsign in copy:
                offsets = (tuple(a - start for a in arr), tuple(d - start for d in dep))
                profile = profiles.get(offsets)
                if profile is None:
                    profile = profiles[offsets] = len(profile_offsets)
                    profile_offsets.append(offsets)
                trip_list.append((start, profile, service, headsign))
            pattern_route.append(route)
            pattern_stops.append(stops)
            pattern_flags.append(flags)
            pattern_trips.append(trip_list)

    # Footpaths between stops close together, found cell by cell. A cell is wider than the longest footpath, so the
    # cells around a stop hold every stop it can reach.
    cell_lat = 0.008
    cell_lon = 0.013
    cells = {}
    for i, stop in enumerate(stop_ids):
        _, lat, lon = raw_stops[stop][0:3]
        cells.setdefault((int(lat // cell_lat), int(lon // cell_lon)), []).append(i)
    footpaths = [dict() for _ in stop_ids]
    for (cy, cx), members in cells.items():
        neighbors = []
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                neighbors.extend(cells.get((cy + dy, cx + dx), []))
        for i in members:
            _, lat, lon = raw_stops[stop_ids[i]][0:3]
            for j in neighbors:
                if j == i:
                    continue
                _, lat2, lon2 = raw_stops[stop_ids[j]][0:3]
                d = distance_m(lat, lon, lat2, lon2)
                limit = STATION_FOOTPATH_M if stop_station[i] == stop_station[j] else FOOTPATH_M
                if d <= limit:
                    footpaths[i][j] = FOOTPATH_EXTRA_S + int(round(d * DETOUR / WALK_SPEED))
    if feed.has("transfers.txt"):
        rows, ix = feed.rows("transfers.txt")
        c_from, c_to, c_kind, c_min = (column(ix, n) for n in
                                       ("from_stop_id", "to_stop_id", "transfer_type", "min_transfer_time"))
        # A transfer between two particular trips or lines says nothing about the walk for everyone else.
        c_only = [column(ix, n) for n in ("from_trip_id", "to_trip_id", "from_route_id", "to_route_id")]
        for row in rows:
            a, b = stop_index.get(value(row, c_from)), stop_index.get(value(row, c_to))
            if a is None or b is None or a == b or any(value(row, c) for c in c_only):
                continue
            kind = value(row, c_kind)
            if kind == "3":
                footpaths[a].pop(b, None)
            elif kind == "2" and value(row, c_min):
                footpaths[a][b] = max(30, int(value(row, c_min)))

    # Writing.
    out = io.BytesIO()

    def put_int(v):
        out.write(struct.pack(">i", v))

    def put_ints(values):
        a = array.array("i", values)
        if sys.byteorder == "little":
            a.byteswap()
        out.write(a.tobytes())

    def put_shorts(values):
        a = array.array("H", values)
        if sys.byteorder == "little":
            a.byteswap()
        out.write(a.tobytes())

    def put_text(text):
        data = (text or "").encode("utf-8")
        put_int(len(data))
        out.write(data)

    def micro(degrees):
        return int(round(degrees * 1_000_000))

    # The names go into the string table first. The table is written before them.
    stop_names = [intern(raw_stops[s][0]) for s in stop_ids]
    stop_platforms = [intern(raw_stops[s][5]) for s in stop_ids]
    station_names = [intern(s[0]) for s in stations]
    route_short = [intern(routes[r][0]) for r in route_ids]
    route_long = [intern(routes[r][1]) for r in route_ids]

    out.write(b"HVVT")
    put_int(VERSION)
    put_int(first_day - datetime.date(1970, 1, 1).toordinal())
    put_int(day_count)
    out.write(struct.pack(">q", int(time.time() * 1000)))
    put_text(title)
    put_text(url)
    put_text(page)

    encoded = [s.encode("utf-8") for s in strings]
    offsets = [0]
    for data in encoded:
        offsets.append(offsets[-1] + len(data))
    put_int(len(strings))
    put_ints(offsets)
    put_int(offsets[-1])
    for data in encoded:
        out.write(data)

    put_int(len(stop_ids))
    put_ints([micro(raw_stops[s][1]) for s in stop_ids])
    put_ints([micro(raw_stops[s][2]) for s in stop_ids])
    put_ints(stop_names)
    put_ints(stop_platforms)
    put_ints(stop_station)

    put_int(len(stations))
    put_ints(station_names)
    put_ints([micro(s[1]) for s in stations])
    put_ints([micro(s[2]) for s in stations])

    put_int(len(route_ids))
    put_ints(route_short)
    put_ints(route_long)
    put_ints([routes[r][2] for r in route_ids])
    put_ints([routes[r][3] for r in route_ids])

    put_int(len(service_ids))
    put_int(bytes_per_service)
    out.write(bytes(service_bits))

    stop_start = [0]
    for stops in pattern_stops:
        stop_start.append(stop_start[-1] + len(stops))
    trip_start = [0]
    for trip_list in pattern_trips:
        trip_start.append(trip_start[-1] + len(trip_list))
    put_int(len(pattern_stops))
    put_ints(pattern_route)
    put_ints(stop_start)
    put_int(stop_start[-1])
    put_ints([s for stops in pattern_stops for s in stops])
    out.write(bytes(f for flags in pattern_flags for f in flags))
    put_ints(trip_start)

    offset_start = []
    total = 0
    for arr, _ in profile_offsets:
        offset_start.append(total)
        total += len(arr)
    put_int(len(profile_offsets))
    put_ints(offset_start)
    put_int(total)
    put_shorts([a for arr, _ in profile_offsets for a in arr])
    put_shorts([d for _, dep in profile_offsets for d in dep])

    all_trips = [t for trip_list in pattern_trips for t in trip_list]
    put_int(len(all_trips))
    put_ints([t[0] for t in all_trips])
    put_ints([t[1] for t in all_trips])
    put_ints([t[2] for t in all_trips])
    put_ints([t[3] for t in all_trips])

    foot_start = [0]
    foot_to, foot_secs = [], []
    for paths in footpaths:
        for j, secs in sorted(paths.items()):
            foot_to.append(j)
            foot_secs.append(min(secs, 65535))
        foot_start.append(len(foot_to))
    put_ints(foot_start)
    put_int(len(foot_to))
    put_ints(foot_to)
    put_shorts(foot_secs)
    out.write(b"TVVH")

    data = out.getvalue()
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(data)
    log("%s: %d stops, %d stations, %d lines, %d patterns, %d trips, %d time profiles, %d footpaths, "
        "days %s to %s, %.1f MB, in %.0f s" % (
            os.path.basename(out_path), len(stop_ids), len(stations), len(route_ids), len(pattern_stops),
            len(all_trips), len(profile_offsets), len(foot_to),
            datetime.date.fromordinal(first_day), datetime.date.fromordinal(last_day), len(data) / 1e6,
            time.time() - started))
    return datetime.date.fromordinal(first_day), datetime.date.fromordinal(last_day)


def fetch_and_pack(feed, out_path):
    """Downloads a feed and packs it. The answer is the first and the last day of its timetable."""
    title, url, page, address = feed
    log("feed %s from %s" % (title, address))
    with tempfile.TemporaryDirectory() as folder:
        feed_path = os.path.join(folder, "feed.zip")
        patiently(address, lambda: download(address, feed_path))
        log("downloaded %.1f MB" % (os.path.getsize(feed_path) / 1e6))
        return pack(feed_path, out_path, title, url, page)


# Publishing.

def read_info(path):
    """The description of the timetable that is out, or an empty one."""
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, TypeError, ValueError):
        return {}


def publish(folder, have):
    """Writes the compressed timetable and its description into a folder unless this feed or a newer one is out."""
    os.makedirs(folder, exist_ok=True)
    packed_path = os.path.join(folder, PUBLISHED + ".bin")
    for feed in news(have):
        title, url, page, address = feed
        try:
            first_day, last_day = fetch_and_pack(feed, packed_path)
        except OSError as e:
            warn("%s can't be downloaded from %s: %s" % (file_of(url), urllib.parse.urlparse(address).netloc, e))
            continue
        if last_day < datetime.date.today():
            raise LookupError("%s has run out" % title)
        with open(packed_path, "rb") as f:
            packed = f.read()
        os.remove(packed_path)
        compressed = gzip.compress(packed, 9, mtime=0)
        with open(os.path.join(folder, PUBLISHED + ".bin.gz"), "wb") as f:
            f.write(compressed)
        info = {
            "feed": url,
            "title": title,
            "page": page,
            # The packed file carries the same time in its header.
            "packed_at": struct.unpack(">q", packed[16:24])[0],
            "first_day": first_day.isoformat(),
            "last_day": last_day.isoformat(),
            "size": len(compressed),
            "sha256": hashlib.sha256(compressed).hexdigest(),
        }
        with open(os.path.join(folder, PUBLISHED + ".json"), "w", encoding="utf-8") as f:
            json.dump(info, f, ensure_ascii=False, indent=2)
            f.write("\n")
        with open(os.path.join(folder, "notes.md"), "w", encoding="utf-8") as f:
            f.write(NOTES % (first_day, last_day, title, page or url))
        log("%.1f MB compressed" % (len(compressed) / 1e6))
        return True
    return False


def ends_soon(info):
    last_day = info.get("last_day")
    return not last_day or datetime.date.fromisoformat(last_day) < datetime.date.today() + \
        datetime.timedelta(days=ALARM_DAYS)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--publish", metavar="FOLDER", help="pack the current feed into what the app downloads")
    parser.add_argument("--have", metavar="JSON", help="the description of the timetable that is out already")
    parser.add_argument("paths", nargs="*", help="FEED.zip OUT")
    args = parser.parse_args()
    if args.publish:
        have = read_info(args.have)
        try:
            if publish(args.publish, have):
                return 0
        except Exception as e:  # noqa: BLE001 - another run tries again
            warn("no newer timetable: %r" % e)
        if not ends_soon(have):
            return 0
        log("the timetable that is out ends on %s, and none follows it" % have.get("last_day"))
        return 1
    if len(args.paths) != 2:
        parser.error("give the feed and the output path")
    pack(args.paths[0], args.paths[1], os.path.basename(args.paths[0]), "", "")
    return 0


if __name__ == "__main__":
    sys.exit(main())
