# Adding a city

Geodesic gets public transport from HVV in the Hamburg area and from [Transitous](https://transitous.org) everywhere else. If your city has an API of its own, you can add it with one Java class and one line in a list. You need neither Android Studio nor a phone for that.

## Do you need this?

Look at [Transitous's sources](https://transitous.org/sources/) first. If your city publishes a GTFS timetable that isn't there yet, [add it to Transitous](https://transitous.org/doc/#adding-a-region). It takes no code, and every other app with Transitous has your city then, too.

An API of its own is worth the work if it knows more than that, as HVV's does with its live times.

## 1. Get the code

This gets only the few files that you need:

```sh
git clone --depth 1 --filter=blob:none --sparse --branch hvv https://github.com/ephemer4l/organicmaps.git
cd organicmaps
git sparse-checkout set tools/try_city docs android/app/src/main/java/app/organicmaps/cities
```

## 2. Write the class

Copy [`Berlin.java`](../android/app/src/main/java/app/organicmaps/cities/Berlin.java) in the same folder and change it. It is a complete example with about 150 lines. A city extends [`City`](../android/app/src/main/java/app/organicmaps/cities/City.java):

```java
public final class MyCity extends City
{
  public MyCity()
  {
    super("mycity", "My City's Transport", "https://transport.mycity.example");
  }

  @Override
  public boolean covers(double lat, double lon)
  {
    return isWithin(30, lat, lon, 52.52, 13.405);
  }

  @Override
  public List<Stop> findStops(Api api, double lat, double lon) throws IOException, JSONException
  {
    final List<Stop> stops = new ArrayList<>();
    final String url = Api.url("https://api.mycity.example/stops", "lat", lat, "lon", lon);
    for (JSONObject stop : Json.list(api.getObject(url), "stops"))
      stops.add(new Stop(stop.getString("id"), stop.getString("name"), stop.getDouble("lat"), stop.getDouble("lon")));
    return stops;
  }
}
```

You only have to override what your API has an answer for:

| Method | What the app does with it | Without it |
| --- | --- | --- |
| `findStops`, `findDepartures` | Shows the departures at a stop | Transitous has them |
| `findConnections` | Plans trips | Transitous plans them |
| `findTrip` | Updates a ride that somebody follows, and shows the vehicle on the map | The app calls `findConnections` again |
| `getKeys` | Asks the users for their own API key or login, and stores it encrypted | The API is open |

The app does the rest. It finds the walks to the stops and between them on its own maps, so a connection is only a list of rides. It also draws the rides, counts down, warns about changes that won't work, and plans again after a missed ride. When your API fails or finds nothing, the app asks Transitous.

A few classes help with reading the answers:

- `Api` sends the requests. It has `getObject`, `getArray`, and `getText`, and the same with `post`. `Api.url` puts a URL together.
- `Json` reads texts that can be missing, and lists of objects.
- `Time.parse` reads the planned and the expected time in ISO 8601. `Time.of` takes milliseconds.
- `Shape` reads the line of a ride from GeoJSON or from an encoded polyline.

Many cities use the same few systems, such as HAFAS, EFA, or OpenTripPlanner. If there is a class for yours already, extend that one.

## 3. Put it on the list

Add `new MyCity(),` to the list in [`Cities.java`](../android/app/src/main/java/app/organicmaps/cities/Cities.java).

## 4. Try it

With a JDK (11 or later) and two places in your city:

```sh
tools/try_city/try_city.sh MyCity 52.5219 13.4132 52.5096 13.3759
```

This asks your class everything that the app would ask, prints the answers, and points out common mistakes, such as a wrong time zone or a latitude in place of a longitude. If your city needs keys, it tells you which environment variables to set.

## 5. Open a pull request

Open it against the `hvv` branch. The [HVV Build](https://github.com/ephemer4l/organicmaps/actions/workflows/hvv-build.yaml) workflow then builds the app with your city. You find the APK at the bottom of the workflow's page, and you can install it next to the original Organic Maps.

Please check these before:

- The terms of the API allow an app like this one, and `getCreditName()` names whom they want to be named.
- There is no key or password in the code. If the API needs one, the users enter their own.
- The class asks for nothing by itself. The app decides when to ask, and it doesn't ask for the same thing more than about twice a minute.
