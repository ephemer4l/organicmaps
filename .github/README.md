<p align="center"><img src="pictures/icon.svg" width="112" height="112" alt="The app's icon: the front of a train on its track"></p>

<h1 align="center">Organic Maps with HVV</h1>

This is my fork of [Organic Maps](https://organicmaps.app) for Android. It adds public transport in Hamburg and the rest of Germany, with live times.

## Motivation

I wanted HVV's live departures and connections on the map that I already use. I also wanted an app that plans the rest of a trip again when a delay breaks a change. Google Maps lets you wait for the next run of the same line, although somebody who knows the city would often go another way.

## What it adds

- A trip in three taps. *Where to?* opens a search, your places, and what leaves near you. A tap on one of them plans the way there and picks the best connection, and *Start* follows it. Whatever most trips don't need, such as another time or a stop on the way, is behind *Change*.
- Live departures at stops. Without internet, the times of the timetable take their place.
- How long it takes on foot, by public transport and by bicycle, in the tabs of route planning. The fastest way is marked. These times come from the maps and the timetable on the phone.
- Connections with live times in the public transport tab. You can choose when to leave or when to arrive, and you can leave out the trains that the Deutschlandticket doesn't cover. The lines of buses follow the streets on the downloaded maps, on the side that the buses drive on.
- Walking instead of changing. I would rather walk a while than change once more, so a connection only gets a change if that saves 12 minutes. Every stop that is no more than 1.5 km away counts, and a long walk is shown next to the lines.
- Walks that people would really take. They begin at the pole of a bus stop or at the best exit of a U-Bahn or S-Bahn station, and they lead to the door of a house if the map knows it. They don't cross a street more often than they have to, and they avoid steep climbs and stairs where the way around is short. Walks without public transport are planned the same way.
- Following a connection. A card over the map says in large letters what to do now and how many minutes are left, and its color tells whether you are in time. A notification shows the same, and the phone sounds and vibrates differently for setting off, getting off, changing, and arriving. On a ride, your position tells how late the vehicle really is. If a ride is canceled, a change won't work, or a ride leaves without you, the rest of the trip is planned again.
- Another way as soon as you leave yours on foot, on the walks of a connection and in walking navigation. The app doesn't send you back into the street that you turned away from. There is also a button for a way that is blocked, and later routes go around it for two weeks, or until you get through there. The settings list these ways.
- Bicycle routes that are easy to ride. They go around hills, stairs and cobblestones as far as that is worth it, and they turn less often. On each street they keep to the proper side, and they use its cycle path if it has one. When you leave the route, you get another one after some seconds, and the times go by how fast you ride.
- The next traffic light on a bicycle route in Hamburg: how long until it turns, and how fast to ride so that you get there on green with the least effort. The city publishes what its lights show. Many of them let buses and long queues change their cycle, so the app looks at what they did in the last hour or two when they were in the same situation.
- Your bicycle on the way to the train. You ride to the station that gets you there first, and you lock the bike there or take it along. The app knows at which hours the trains in the city take no bikes. If you lock it, the app remembers where, and it can plan a later trip past it so that you ride on from there.
- Stops on the way, such as a shop, in route planning and while you follow a connection. You say how long you want to stay, or that you don't know yet. The app gets you there, tells you when to leave, and plans the way on.
- The bus or train that you wait for, moving on the map. HVV doesn't publish where its vehicles are, so the app works it out from the live times at their stops.
- Walks at your own pace. The app learns it while it guides you on foot, and it uses it for walking times, for when to leave, for changes, and for new connections.
- Your places, such as home, work, or the gym, as large buttons and as icons on the map. A tap on a button plans the way there from where you are. Holding the app's icon shows the first four as well. They stay on the phone.
- Regular trips, such as the one to work on weekdays. The app looks at the connection by itself, tells you when you have to leave, and tells you again if you have to leave earlier. You add them under *Edit places*. It does the same once for a connection that only leaves in some hours.
- Where to get on an underground or S-Bahn train, at the front, in the middle or at the back, so that you get off next to your exit.
- The last good connection of the night, before only the night buses are left, and a reminder before it leaves.
- Disruptions on the rides that they affect.
- Planning without internet in the HVV area, with HVV's timetable on the phone. The app uses it on its own when it can't reach the server. The walks follow the streets on the downloaded maps.
- Connections at once. In the HVV area, the timetable on the phone answers within a moment, and the live connections take the place of the planned ones as soon as the server has answered.
- A location arrow that also uses the gyroscope, so it points in the right direction more often.
- A dark version in the colors of [Catppuccin Mocha](https://catppuccin.com/palette), and the map has them too.

The settings for all of this are on one page, which is called Trips. Everything else is Organic Maps. The app is called HVV Organic Maps, it has an icon of its own, and it is installed next to the original.

## Data

In the HVV area, departures and connections come from Hochbahn's Geofox GTI. That needs a login, which Hochbahn gives out on request and which you enter in the app. Without a login, and everywhere else, they come from [Transitous](https://transitous.org), or from the API of a city that somebody has added.

The server that answers learns which stops you open, and which stations are around you when you look at what leaves near you. When you search for a trip, it learns the start, the destination, the time, and about how fast you walk or ride. A trip that you plan offline stays on the phone. If you follow it while there is a network, the app looks up its live times.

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

[Apache License 2.0](../LICENSE), like Organic Maps. This fork isn't affiliated with Organic Maps, HVV, Hochbahn, or Transitous, so please don't report its problems to them. If it causes trouble for a server that you run, you can reach me through [my website](https://ephemer4l.me).
