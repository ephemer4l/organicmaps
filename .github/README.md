<p align="center"><img src="pictures/icon.svg" width="112" height="112" alt="The app's icon: the front of a train on its track"></p>

<h1 align="center">Geodesic</h1>

Geodesic is my fork of [Organic Maps](https://organicmaps.app) for Android. It adds public transport in Hamburg and the rest of Germany, with live times.

<p align="center"><img src="pictures/trip.png" alt="Three screens of the app, half in the dark and half in the light version: the places to go to, the connections to one of them, and the card that says what to do now."></p>

## Motivation

I wanted HVV's live departures and connections on the map that I already use. I also wanted an app that plans the rest of a trip again when a delay breaks a change. Google Maps lets you wait for the next run of the same line, although somebody who knows the city would often go another way.

The name comes from geometry, where a geodesic is a path that is as straight as its space allows. In a city, that often means one line and a walk instead of three lines.

## What it does

A trip takes three taps. *Where to?* opens a search, your places, and what leaves near you. A tap on one of them plans the way there and picks the best connection, and *Start* follows it. Whatever most trips don't need, such as another time or a stop on the way, is behind *Change*. The dark version has the colors of [Catppuccin Mocha](https://catppuccin.com/palette), and so has its map.

The pictures show the app's own screens over a town that I made up.

### Planning

<p align="center">
<img src="pictures/direct.png" width="270" alt="Walk instead of changing: a list of connections, and the first one is a single line with an 18-minute walk.">
<img src="pictures/later.png" width="270" alt="Leave later: connections in the evening, with a button that says Remind me.">
<img src="pictures/night.png" width="270" alt="The last way home: below the connections, it says when the last good one of the night leaves.">
<img src="pictures/aboard.png" width="270" alt="On board already: the connections begin with the U3 that the user is on, and they say when to get off it.">
<img src="pictures/off.png" width="270" alt="Get me off: the card of a ride has a button for getting off at the next stop.">
<img src="pictures/hurry.png" width="270" alt="Only if you hurry: the first connection says that it takes a hurry, and the next one leaves in 9 minutes.">
</p>

- The tabs tell how long it takes on foot, by public transport and by bicycle, and the fastest way is marked. These times come from the maps and the timetable on the phone.
- You can choose when to leave or when to arrive, and you can leave out the trains that the Deutschlandticket doesn't cover.
- I would rather walk a while than change once more, so a connection only gets a change if that saves 12 minutes. Every stop that is no more than 1.5 km away counts, and a long walk is shown next to the lines. You can also walk in the middle of a trip. If the next bus leaves from another station nearby, you stay on your train until you can walk there, and you don't take a second train for two stops.
- If you are on a bus or train already, the trip can begin there. Once you have moved along a line for a while, the app asks whether you are on it. Below the ground, it can't see that, so you can also say it yourself behind *Change*. This works in the HVV area.
- *Get me off* is for a ride that you have had enough of. You get off at the next stop, and the app finds the way on from there without that line. It says how much later you will be there, and until the doors open, you can still stay on.
- The walks go by how fast you walk. If you would only catch a connection in a hurry, it says so, and it is only there if it saves you at least 4 minutes.
- The walks are ones that people would really take. They begin at the pole of a bus stop or at the best exit of a U-Bahn or S-Bahn station, and they lead to the door of a house if the map knows it. They don't cross a street more often than they have to, and they avoid steep climbs and stairs where the way around is short. Walks without public transport are planned the same way.
- The lines of buses follow the streets on the downloaded maps, on the side that the buses drive on.
- In the HVV area, the timetable on the phone answers within a moment. The live connections take the place of the planned ones as soon as the server has answered.
- If a connection only leaves in some hours, the app looks at it again and tells you when you have to go. In the evening, it shows the last good connection before only the night buses are left, and it can remind you before that one leaves.

### On the way

<p align="center">
<img src="pictures/wait.png" width="270" alt="See your train coming: the U3 moves toward the station on the map, and the card says that it leaves in 2 minutes.">
<img src="pictures/guide.png" width="270" alt="Get on in the right place: all steps of a trip, with the part of the train where you should get on.">
<img src="pictures/stay.png" width="270" alt="Stop on the way: the card says when to leave the market, and it has a button to go on now.">
</p>

- A card over the map says in large letters what to do now and how many minutes are left, and its color tells whether you are in time. A notification shows the same, and the phone sounds and vibrates differently for setting off, getting off, changing, and arriving.
- If a ride is canceled, a change won't work, or a ride leaves without you, the rest of the trip is planned again. On a ride, your position tells how late the vehicle really is.
- The bus or train that you wait for moves on the map. HVV doesn't publish where its vehicles are, so the app works it out from the live times at their stops.
- It says where to get on an underground or S-Bahn train, at the front, in the middle or at the back, so that you get off next to your exit.
- You can add stops on the way, such as a shop, before you leave or while you are on your way. You say how long you want to stay, or that you don't know yet. The app gets you there, tells you when to leave, and plans the way on.
- Disruptions are shown on the rides that they affect.

### On foot and by bicycle

<p align="center">
<img src="pictures/foot.png" width="270" alt="Way blocked: walking navigation with a button for a way that is blocked.">
<img src="pictures/bike.png" width="270" alt="Ride into the green: the next traffic light turns green in 21 seconds, and the app says to ride at 16 km/h.">
<img src="pictures/bikeplan.png" width="270" alt="Take the bike to the train: connections that begin with a ride to the station.">
</p>

- If you leave your way on foot, you get another one at once, and it doesn't send you back into the street that you turned away from. There is also a button for a way that is blocked. Later routes go around it for two weeks, or until you get through there, and the settings list these ways.
- The app learns how fast you walk while it guides you, both usually and in a hurry, and you can also set the two paces yourself. It uses them for walking times, for when to leave, for changes, and for new connections.
- Bicycle routes are easy to ride. They go around hills, stairs and cobblestones as far as that is worth it, and they turn less often. On each street they keep to the proper side, and they use its cycle path if it has one. When you leave the route, you get another one after some seconds, and the times go by how fast you ride.
- In Hamburg, a bicycle route shows how long it takes until the next traffic light turns, and how fast to ride so that you get there on green with the least effort. The city publishes what its lights show. Many of them let buses and long queues change their cycle, so the app looks at what they did in the last hour or two when they were in the same situation.
- You can ride to the station that gets you there first, and lock the bike there or take it along. The app knows at which hours the trains in the city take no bikes. If you lock it, the app remembers where, and it can plan a later trip past it so that you ride on from there.
- The location arrow also uses the gyroscope, so it points in the right direction more often.

### Every day

<p align="center">
<img src="pictures/places.png" width="270" alt="Your places: large buttons for home, the university, the gym and others, and a regular trip below them.">
<img src="pictures/stop.png" width="270" alt="What leaves here: the page of a station with its next departures, one of them late and one canceled.">
<img src="pictures/offline.png" width="270" alt="No internet: connections with the planned times.">
</p>

- Your places, such as home, work, or the gym, are large buttons and icons on the map. A tap on a button plans the way there from where you are. Holding the app's icon shows the first four as well. They stay on the phone.
- For a regular trip, such as the one to work on weekdays, the app looks at the connection by itself. It tells you when you have to leave, and it tells you again if you have to leave earlier. You add these trips under *Edit places*.
- Stops show what leaves there, with live times.
- Without internet, HVV's timetable on the phone has the departures and plans the trips in the HVV area. The app uses it on its own when it can't reach the server. The walks follow the streets on the downloaded maps.

The settings for all of this are on one page, which is called Trips. Everything else is Organic Maps. The app has its own name and icon, and it is installed next to the original.

## Data

In the HVV area, departures and connections come from Hochbahn's Geofox GTI. That needs a login, which Hochbahn gives out on request and which you enter in the app. Without a login, and everywhere else, they come from [Transitous](https://transitous.org), or from the API of a city that somebody has added.

The server that answers learns which stops you open, and which stations are around you when you look at what leaves near you. When you search for a trip, it learns the start, the destination, the time, and about how fast you walk or ride. A trip that you plan offline stays on the phone. If you follow it while there is a network, the app looks up its live times. To tell which bus or train you may be on, the app looks at your positions of the last 15 minutes. It only keeps them in its memory, and they never leave the phone.

The traffic lights come from Hamburg's [Traffic Lights Data](https://metaver.de/trefferanzeige?docuuid=AB32CF78-389A-4579-9C5E-867EF31CA225) (Freie und Hansestadt Hamburg, dl-de/by-2-0). While you ride a bicycle route with the map open, that server learns which lights you come to. You can turn that off in the settings under Trips.

The offline timetable is made from the GTFS data that HVV publishes on [Hamburg's transparency portal](https://transparenz.hamburg.de) (Hamburger Verkehrsverbund GmbH, [dl-de/by-2-0](https://www.govdata.de/dl-de/by-2-0)). A workflow packs each new timetable into the [hvv-timetable](https://github.com/ephemer4l/organicmaps/releases/tag/hvv-timetable) release, and the app looks there once a day. Hamburg's server turns away most of GitHub's machines. If it does, the workflow takes HVV's file from the releases of [s1-monitor](https://github.com/finngrz/s1-monitor), where it is kept as it is.

## Other cities

If your city has an API of its own, you can add it with one Java class and one line in a list. [Adding a city](../docs/ADDING_A_CITY.md) shows how, and a script tries your class without a phone. The app finds the walks, draws the rides, and follows them. It asks Transitous for whatever your API doesn't know.

## Building

The [HVV Build](https://github.com/ephemer4l/organicmaps/actions/workflows/hvv-build.yaml) workflow builds an APK for arm64 phones whenever a push changes the code on the `hvv` branch, and for each pull request. The APK is signed with the debug key of this repository, which is public. To sign it with a key of your own, set the secrets `HVV_KEYSTORE` (a PKCS #12 file in base64) and `HVV_KEYSTORE_PASSWORD`. Next to the build, it runs the tests of the fork (`:app:testFdroidDebugUnitTest --tests 'app.organicmaps.hvv.*'`). The APK is there even if one of them fails, but it isn't published then.

The app can keep itself up to date, but that is off at first. If you set the repository variable `HVV_PUBLISH_APP` to `true`, the workflow also puts each build into a public release called `hvv-app`. The app then looks there once a day on Wi-Fi, and it installs a new version while you don't use it. Android asks you once whether the app may do that. Whoever can push to `hvv` can change the app on your phone from then on, so sign it with a key of your own and protect your account.

The dark map has its colors in `data/styles/*/dark`. The workflow makes the map's drawing rules out of them before it builds the app. If you build it yourself, run `tools/unix/generate_drules.sh` first, or the map keeps the colors of Organic Maps.

All my changes are on `hvv`, and most of the code is in folders with that name. When Organic Maps has a new release, I merge its tag. For the release of December 23, 2026, that was:

```sh
git fetch https://github.com/organicmaps/organicmaps.git tag 2026.12.23-1-android
git merge 2026.12.23-1-android
```

GitHub only runs the daily check for a new timetable while `hvv` is the default branch, and it stops the check after 60 days without activity in the repository.

## Non-features

- No releases of the app. It is for my own use.
- No iOS.
- No translations. The texts that I added are only in English.

## License

[Apache License 2.0](../LICENSE), like Organic Maps. Geodesic isn't affiliated with Organic Maps, HVV, Hochbahn, or Transitous, so please don't report its problems to them. If it causes trouble for a server that you run, you can reach me through [my website](https://ephemer4l.me).
