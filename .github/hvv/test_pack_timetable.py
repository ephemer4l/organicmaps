#!/usr/bin/env python3
"""Packs made-up feeds and compares them with the timetables that the app's tests read. It also tries what gets
published when some of the servers don't answer.

    test_pack_timetable.py          checks that the script still packs them the same way
    test_pack_timetable.py --write  writes them again, after the layout of the file has changed
"""

import contextlib
import datetime
import io
import json
import os
import sys
import tempfile
import unittest
import zipfile
from unittest import mock

import pack_timetable

RESOURCES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "android", "app", "src", "test",
                         "resources", "app", "organicmaps", "hvv")
# The time of packing is the only thing that differs.
PACKED_AT = slice(16, 24)

CALENDAR_HEAD = ["service_id", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
                 "start_date", "end_date"]
EVERY_DAY = [CALENDAR_HEAD, ["ALL", 1, 1, 1, 1, 1, 1, 1, "20261201", "20270405"]]


def hms(seconds):
    return "%02d:%02d:%02d" % (seconds // 3600, seconds // 60 % 60, seconds % 60)


def write_feed(path, files):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, rows in files.items():
            text = "".join(",".join(str(value) for value in row) + "\r\n" for row in rows).encode("utf-8")
            # Some feeds have a byte order mark, and some have their files in a folder.
            archive.writestr("feed/" + name, b"\xef\xbb\xbf" + text if name == "stops.txt" else text)


class Lines:
    """The trips of some lines and their times."""

    def __init__(self):
        self.trips = [["route_id", "service_id", "trip_id", "trip_headsign"]]
        self.times = [["trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence"]]

    def add(self, route, start, calls, head="", dwell=0):
        """Adds a trip that calls at some stops, each given with how many seconds after the start that is."""
        trip = "%s_%d" % (route, start)
        self.trips.append([route, "ALL", trip, head])
        for i, (stop, after) in enumerate(calls):
            stays = dwell if 0 < i < len(calls) - 1 else 0
            self.times.append([trip, hms(start + after), hms(start + after + stays), stop, i])

    def feed(self, stops, routes):
        return {"stops.txt": stops, "routes.txt": routes, "calendar.txt": EVERY_DAY, "trips.txt": self.trips,
                "stop_times.txt": self.times}


def small():
    """An underground line on workdays and at the weekend, a bus, and a fast train that overtakes a slow one."""
    stops = [["stop_id", "stop_name", "stop_lat", "stop_lon", "location_type", "parent_station", "platform_code"],
             ["PA", "Alpha", 53.5500, 9.9900, 1, "", ""],
             ["A1", "Alpha", 53.5500, 9.9900, 0, "PA", "1"],
             ["A_BUS", "Alpha", 53.5505, 9.9905, 0, "", ""],
             ["B", "Beta", 53.5550, 10.0000, 0, "", ""],
             ["PC", "Central", 53.5600, 10.0100, 1, "", ""],
             ["C_U", "Central", 53.5600, 10.0100, 0, "PC", "2"],
             ["C_BUS", "Central", 53.5605, 10.0110, 0, "PC", ""],
             ["D", "Delta", 53.5650, 10.0200, 0, "", ""],
             ["E", "Echo", 53.5700, 10.0150, 0, "", ""],
             ["F", "Foxtrot", 53.5750, 10.0200, 0, "", ""],
             ["UNUSED", "Nowhere", 53.6000, 10.1000, 0, "", ""],
             ["A_END", "Delta Ende", 53.5660, 10.0220, 0, "", ""]]
    routes = [["route_id", "agency_id", "route_short_name", "route_long_name", "route_type", "route_color"],
              ["U1", "HHA", "U1", "", 402, "0067B2"],
              ["B25", "VHH", "25", "", 3, ""],
              ["S9", "DB", "S9", "Express", 109, ""]]
    calendar = [CALENDAR_HEAD,
                ["WK", 1, 1, 1, 1, 1, 0, 0, "20261201", "20270405"],
                ["WE", 0, 0, 0, 0, 0, 1, 1, "20261201", "20270405"],
                ["FRI", 0, 0, 0, 0, 1, 0, 0, "20261201", "20270405"],
                ["ALL", 1, 1, 1, 1, 1, 1, 1, "20261201", "20270405"]]
    dates = [["service_id", "date", "exception_type"], ["WK", "20261225", 2], ["WE", "20261225", 1]]
    trips = [["route_id", "service_id", "trip_id", "trip_headsign"]]
    times = [["trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence", "pickup_type", "drop_off_type"]]

    def add_u1(service, trip, start):
        trips.append(["U1", service, trip, "Delta"])
        times.extend([[trip, hms(start), hms(start), "A1", 1, 0, 1],
                      [trip, hms(start + 180), hms(start + 180), "B", 2, 0, 0],
                      [trip, hms(start + 360), hms(start + 390), "C_U", 3, 0, 0],
                      # The time at Delta is missing, and has to be filled in from the ones around it.
                      [trip, "", "", "D", 4, 0, 0],
                      [trip, hms(start + 780), hms(start + 780), "A_END", 5, 1, 0]])

    count = 0
    for start in range(5 * 3600, 24 * 3600, 600):
        add_u1("WK", "u1wk%d" % count, start)
        count += 1
    for start in range(6 * 3600, 24 * 3600, 1200):
        add_u1("WE", "u1we%d" % count, start)
        count += 1
    add_u1("FRI", "u1night", 24 * 3600 + 600)
    for start in range(5 * 3600 + 300, 24 * 3600, 900):
        trip = "b25_%d" % start
        trips.append(["B25", "ALL", trip, "Foxtrot"])
        times.extend([[trip, hms(start), hms(start), "C_BUS", 1, 0, 0],
                      [trip, hms(start + 240), hms(start + 240), "E", 2, 0, 0],
                      [trip, hms(start + 480), hms(start + 480), "F", 3, 0, 0]])
    for trip, start, run in (("s9slow", 8 * 3600, 1800), ("s9fast", 8 * 3600 + 300, 900)):
        trips.append(["S9", "WK", trip, "Delta"])
        times.extend([[trip, hms(start), hms(start), "A1", 1, 0, 0],
                      [trip, hms(start + run), hms(start + run), "D", 2, 0, 0]])
    return {"stops.txt": stops, "routes.txt": routes, "calendar.txt": calendar, "calendar_dates.txt": dates,
            "trips.txt": trips, "stop_times.txt": times}


def ends():
    """Changes at one platform, and walks that go on along a footpath at either end."""
    stops = [["stop_id", "stop_name", "stop_lat", "stop_lon", "platform_code"],
             ["X", "Xray", 53.5000, 10.0, ""],
             ["Y1", "Yankee", 53.5200, 10.0, "1"],
             ["Y2", "Yankee", 53.5205, 10.0, "2"],
             ["Z", "Zulu", 53.5400, 10.0, ""],
             ["W", "Whiskey", 53.5600, 10.0, ""]]
    routes = [["route_id", "route_short_name", "route_type"], ["L1", "1", 3], ["L2", "2", 3], ["L3", "3", 3]]
    lines = Lines()
    for route, begin, end, first in (("L1", "X", "Y1", 0), ("L2", "Y1", "Z", 720), ("L3", "Y2", "W", 780)):
        for start in range(6 * 3600 + first, 22 * 3600, 600):
            lines.add(route, start, [(begin, 0), (end, 600)])
    return lines.feed(stops, routes)


def ride():
    """For planning on from a vehicle: the U9 goes west, bus 5 leaves from its third stop and bus 7 from its fifth."""
    stops = [["stop_id", "stop_name", "stop_lat", "stop_lon", "platform_code"],
             ["A", "Anton", 53.5500, 10.00, "1"],
             ["B", "Berta", 53.5500, 9.98, "1"],
             ["C", "Caesar", 53.5500, 9.96, "1"],
             ["CB", "Caesar", 53.5504, 9.9603, ""],
             ["D", "Dora", 53.5500, 9.94, "1"],
             ["E", "Emil", 53.5500, 9.92, "1"],
             ["EB", "Emil", 53.5503, 9.9203, ""],
             ["F", "Friedrich", 53.5500, 9.90, "1"],
             ["Z", "Zeppelin", 53.6000, 9.94, ""]]
    routes = [["route_id", "route_short_name", "route_type"], ["U9", "U9", 1], ["B5", "5", 3], ["B7", "7", 3]]
    lines = Lines()
    for start in range(6 * 3600, 23 * 3600, 600):
        lines.add("U9", start, [(stop, 120 * i) for i, stop in enumerate("ABCDEF")], "Friedrich", 20)
    for start in range(6 * 3600 + 7 * 60, 23 * 3600, 1200):
        lines.add("B5", start, [("CB", 0), ("Z", 900)], "Zeppelin")
    for start in range(6 * 3600 + 13 * 60, 23 * 3600, 1200):
        lines.add("B7", start, [("EB", 0), ("Z", 480)], "Zeppelin")
    return lines.feed(stops, routes)


def river():
    """Fast lines from across a river, and a slow one from this side."""
    stops = [["stop_id", "stop_name", "stop_lat", "stop_lon", "platform_code"],
             ["N", "Nord", 53.5540, 10.0000, ""],
             ["S", "Sued", 53.5470, 10.0000, ""],
             ["S2", "Suedlich", 53.5466, 10.0045, ""],
             ["G", "Goal", 53.6000, 10.0000, ""],
             ["T", "Tor", 53.6000, 10.0100, ""]]
    routes = [["route_id", "route_short_name", "route_type"], ["R1", "1", 3], ["R2", "2", 3], ["R3", "3", 3]]
    lines = Lines()
    for route, first, every, calls in (("R1", 10, 20, [("N", 0), ("G", 1200), ("T", 1320)]),
                                       ("R2", 5, 10, [("S", 0), ("G", 480)]), ("R3", 6, 10, [("S2", 0), ("G", 480)])):
        for start in range(6 * 3600 + first * 60, 23 * 3600, every * 60):
            lines.add(route, start, calls)
    return lines.feed(stops, routes)


def bike():
    """For riding to the train: an underground line, a slower regional one next to it, a ferry and a bus."""
    stops = [["stop_id", "stop_name", "stop_lat", "stop_lon", "platform_code"],
             ["N", "Nord", 53.6000, 10.0000, "1"],
             ["M", "Mitte", 53.5700, 10.0000, "1"],
             ["H", "Hafen", 53.5450, 10.0000, "1"],
             ["P", "Hafen", 53.5447, 10.0008, ""],
             ["W", "Werft", 53.5350, 9.9300, ""],
             ["B", "Nordweg", 53.6050, 10.0205, ""]]
    routes = [["route_id", "route_short_name", "route_type"],
              ["U2", "U2", 402], ["RB81", "RB81", 2], ["F62", "62", 1200], ["B25", "25", 3]]
    lines = Lines()
    for start in range(5 * 3600, 24 * 3600, 600):
        lines.add("U2", start, [("N", 0), ("M", 360), ("H", 660)], "Hafen")
        lines.add("B25", start + 120, [("B", 0), ("M", 480)], "Mitte")
    for start in range(5 * 3600 + 900, 24 * 3600, 1800):
        lines.add("RB81", start, [("N", 0), ("M", 420), ("H", 780)], "Hafen")
    for start in range(5 * 3600 + 300, 24 * 3600, 900):
        lines.add("F62", start, [("P", 0), ("W", 900)], "Werft")
    return lines.feed(stops, routes)


def walk():
    """A train that stops a walk away from where bus 10 leaves. The U1 and bus 31 get there too, but with one more
    change. The train also goes back."""
    stops = [["stop_id", "stop_name", "stop_lat", "stop_lon", "platform_code"],
             ["A", "Anfang", 53.5500, 9.9600, "1"],
             ["B", "Bahnhof", 53.5500, 10.0000, "1"],
             ["C", "Chaussee", 53.5600, 10.0500, "1"],
             ["CB", "Chaussee", 53.5602, 10.0503, ""],
             ["K", "Kirche", 53.5700, 10.0800, "1"],
             ["M", "Markt", 53.5600, 10.0610, ""],
             ["MU", "Markt", 53.5603, 10.0615, "1"],
             ["G", "Garten", 53.5600, 10.1200, ""]]
    routes = [["route_id", "route_short_name", "route_type"],
              ["S1", "S1", 109], ["U1", "U1", 402], ["B31", "31", 3], ["B10", "10", 3]]
    lines = Lines()
    for start in range(5 * 3600, 23 * 3600, 600):
        lines.add("S1", start, [("A", 0), ("B", 600), ("C", 1080), ("K", 1500)], "Kirche", 30)
        lines.add("S1", start + 180, [("K", 0), ("C", 420), ("B", 900), ("A", 1500)], "Anfang", 30)
        lines.add("U1", start + 240, [("B", 0), ("MU", 720)], "Markt")
        lines.add("B31", start + 60, [("CB", 0), ("M", 240)], "Markt")
        lines.add("B10", start + 240, [("M", 0), ("G", 840)], "Garten")
    return lines.feed(stops, routes)


FEEDS = {"small": small, "ends": ends, "ride": ride, "river": river, "bike": bike, "walk": walk}


def pack(name):
    with tempfile.TemporaryDirectory() as folder:
        path = os.path.join(folder, "feed.zip")
        out = os.path.join(folder, "timetable.bin")
        write_feed(path, FEEDS[name]())
        pack_timetable.pack(path, out, name, "", "")
        with open(out, "rb") as packed:
            return bytearray(packed.read())


class PackTest(unittest.TestCase):
    def test_the_app_reads_what_the_script_packs(self):
        for name in FEEDS:
            with self.subTest(name):
                with open(os.path.join(RESOURCES, name + ".bin"), "rb") as known:
                    expected = bytearray(known.read())
                packed = pack(name)
                packed[PACKED_AT] = expected[PACKED_AT]
                self.assertEqual(expected, packed)


def day(days):
    """The day so many days from now."""
    return datetime.date.today() + datetime.timedelta(days=days)


def name_of(start):
    return "Upload__hvv_Rohdaten_GTFS_Fpl_%s.ZIP" % start.strftime("%Y%m%d")


def at_hamburg(start, scheme="https"):
    return "%s://daten.transparenz.hamburg.de/files/%s/%s" % (scheme, start.toordinal(), name_of(start))


def in_archive(start):
    return "https://github.com/archive/%s/" % start.toordinal()


class PublishTest(unittest.TestCase):
    """The network is made up. An address without an answer is one of a server that turns the machine away."""

    def setUp(self):
        self.answers = {}
        self.downloads = []
        for name, stand_in in (("ask", self.ask), ("download", self.download), ("PAUSE_S", 0)):
            patch = mock.patch.object(pack_timetable, name, stand_in)
            patch.start()
            self.addCleanup(patch.stop)

    def ask(self, address):
        address = address.split("?")[0]
        if address not in self.answers:
            raise TimeoutError("timed out")
        return self.answers[address]

    def download(self, address, path):
        self.downloads.append(address)
        if address not in self.answers:
            raise TimeoutError("timed out")
        feed = small()
        feed["calendar.txt"] = [CALENDAR_HEAD] + [
            [service] + [1] * 7 + [day(-60).strftime("%Y%m%d"), day(300).strftime("%Y%m%d")]
            for service in ("WK", "WE", "FRI", "ALL")]
        write_feed(path, feed)

    def catalogue_names(self, api, *addresses):
        self.answers[api] = {"result": {"count": 1, "results": [
            {"title": "hvv Fahrplandaten (GTFS) " + address, "name": "page",
             "resources": [{"url": address, "format": "ZIP"}]} for address in addresses]}}

    def archive_has(self, *starts):
        self.answers[pack_timetable.ARCHIVE.split("?")[0]] = [
            {"published_at": start.isoformat(), "assets": [
                {"name": name, "browser_download_url": in_archive(start) + name}
                for name in (name_of(start), pack_timetable.ARCHIVE_INFO)]} for start in starts]
        for start in starts:
            self.answers[in_archive(start) + pack_timetable.ARCHIVE_INFO] = {"quelle_url": at_hamburg(start)}
            self.answers[in_archive(start) + name_of(start)] = True

    def run_script(self, out, last_day=300):
        """Runs the script while the timetable from an address is out. The answer is its exit code, and the
        description of what it has written, if anything."""
        with tempfile.TemporaryDirectory() as folder:
            have = os.path.join(folder, "have.json")
            if out:
                with open(have, "w", encoding="utf-8") as f:
                    json.dump({"feed": out, "last_day": day(last_day).isoformat()}, f)
            new = os.path.join(folder, "new")
            # GitHub would take the warnings for real ones.
            said = io.StringIO()
            with mock.patch.object(sys, "argv", ["pack", "--publish", new, "--have", have]), \
                    contextlib.redirect_stdout(said):
                code = pack_timetable.main()
            self.said = said.getvalue()
            try:
                with open(os.path.join(new, pack_timetable.PUBLISHED + ".json"), encoding="utf-8") as f:
                    return code, json.load(f)
            except FileNotFoundError:
                return code, None

    def test_the_timetable_that_is_out_is_not_packed_again(self):
        self.catalogue_names(pack_timetable.SEARCHES[1][0], at_hamburg(day(-30), "http"), at_hamburg(day(-90)))
        self.assertEqual((0, None), self.run_script(at_hamburg(day(-30))))
        self.assertEqual([], self.downloads)

    def test_a_new_feed_comes_from_hamburg(self):
        self.catalogue_names(pack_timetable.SEARCHES[0][0], at_hamburg(day(-30)), at_hamburg(day(1)),
                             at_hamburg(day(20)))
        self.answers[at_hamburg(day(1))] = True
        code, info = self.run_script(at_hamburg(day(-30)))
        self.assertEqual((0, at_hamburg(day(1))), (code, info["feed"]))
        self.assertEqual([at_hamburg(day(1))], self.downloads)

    def test_a_new_feed_comes_from_the_archive_if_hamburg_is_silent(self):
        self.catalogue_names(pack_timetable.SEARCHES[1][0], at_hamburg(day(-1)))
        self.archive_has(day(-90), day(-1), day(-30))
        code, info = self.run_script(at_hamburg(day(-30)))
        self.assertEqual((0, at_hamburg(day(-1))), (code, info["feed"]))
        self.assertEqual("https://www.govdata.de/daten/-/details/page", info["page"])
        self.assertEqual(in_archive(day(-1)) + name_of(day(-1)), self.downloads[-1])

    def test_the_archive_helps_without_a_catalogue(self):
        self.archive_has(day(-30), day(-2), day(30))
        code, info = self.run_script(at_hamburg(day(-30)))
        self.assertEqual((0, at_hamburg(day(-2))), (code, info["feed"]))
        self.assertEqual((0, None), self.run_script(at_hamburg(day(-2))))
        # And without a release, everything is new.
        self.assertEqual(at_hamburg(day(-2)), self.run_script(None)[1]["feed"])

    def test_a_feed_that_nobody_has_is_only_a_failure_in_the_last_week(self):
        self.catalogue_names(pack_timetable.SEARCHES[1][0], at_hamburg(day(-1)))
        self.archive_has(day(-30))
        self.assertEqual((0, None), self.run_script(at_hamburg(day(-30)), 30))
        self.assertIn("::warning title=HVV timetable::" + name_of(day(-1)), self.said)
        self.assertEqual((1, None), self.run_script(at_hamburg(day(-30)), 3))
        self.answers.clear()
        self.assertEqual((0, None), self.run_script(at_hamburg(day(-30)), 30))
        self.assertEqual((1, None), self.run_script(at_hamburg(day(-30)), 3))
        self.assertEqual((1, None), self.run_script(None))


if __name__ == "__main__":
    if sys.argv[1:] == ["--write"]:
        for name in FEEDS:
            with open(os.path.join(RESOURCES, name + ".bin"), "wb") as out:
                out.write(pack(name))
    else:
        unittest.main()
